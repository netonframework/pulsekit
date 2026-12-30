package pulse.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonElement

/**
 * The core pipeline shared by every capability: build events with the current session/identity,
 * buffer them (bounded), and flush batches to the [EventSink] on size/interval triggers. A crash
 * handler can force a synchronous flush before the process dies.
 *
 * Single-dispatcher ownership: emit/flush/session state run on [scope]'s dispatcher, so there is no
 * locking. This mirrors the transport's reactor-bound discipline.
 */
class PulseClient(
    val config: PulseConfig,
    val identity: Identity,
    private val scope: CoroutineScope,
    private var sink: EventSink? = null,
    private val codec: EventCodec = JsonEventCodec,
    private val outbox: EventOutbox = InMemoryEventOutbox(),
) {
    private val buffer = EventBuffer(config.bufferCapacity)
    private val flushMutex = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var session: Session = newSession()
    private var closed = false

    /** Events that could not fit in an otherwise empty batch and therefore can never be uploaded. */
    var oversizedEventsDropped: Long = 0L
        private set

    private val updateJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val currentSession: Session get() = session

    fun start() {
        if (loop != null) return
        loop = scope.launch { flushLoop() }
        // Recover rows left by an earlier process before waiting for a new event or timer tick.
        wake.trySend(Unit)
    }

    /** Attach the real transport sink (e.g. msgtrans) after construction. */
    fun attachSink(newSink: EventSink) {
        sink = newSink
        wake.trySend(Unit)
    }

    /**
     * Event kinds the server accepts from this app; empty means all of them.
     *
     * Enforced here rather than at the sink because the point of turning a kind off is to stop
     * paying for it: dropped before the buffer, a disabled kind costs the device no memory, no
     * battery spent encoding, and no bytes on a metered connection.
     */
    private var collectKinds: Set<EventKind> = emptySet()

    /** Apply a server-supplied collection policy. Unknown names are ignored, not fatal: a newer
     * server may name kinds this SDK has never heard of. */
    fun applyCollectionPolicy(kinds: List<String>) {
        collectKinds = kinds.mapNotNull { name ->
            EventKind.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        }.toSet()
    }

    fun newSession(): Session = Session(newId(), nowMillis()).also { session = it }

    /** Enqueue an event; triggers a flush when the batch threshold is reached. */
    fun emit(kind: EventKind, name: String, attributes: Map<String, JsonElement> = emptyMap(), source: EventSource = EventSource()) {
        if (closed) return
        val allowed = collectKinds
        if (allowed.isNotEmpty() && kind !in allowed) return
        buffer.add(Event(newId(), nowMillis(), session.id, kind, name, source, attributes))
        if (buffer.size >= config.batchMaxEvents) wake.trySend(Unit)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun flushLoop() {
        while (scope.isActive && !closed) {
            select<Unit> {
                wake.onReceive { }
                onTimeout(config.flushIntervalMs) { }
            }
            flushOnce()
        }
    }

    /**
     * Commit newly collected events to the durable outbox, then attempt its oldest due batch.
     * A msgtrans response is the only operation allowed to delete a row.
     */
    suspend fun flushOnce() = flushMutex.withLock {
        val now = nowMillis()
        persistBufferedEvents(now)
        // 尚未连接时仅落盘，不能用成功的空实现误删离线批次。
        val activeSink = sink ?: return@withLock
        val pending = outbox.oldestDue(now)
        if (pending == null) {
            // A failed oldest row may be sleeping until its retry deadline. Keep moving newer
            // memory-buffer events into durable rows without violating the outbox's FIFO send.
            if (buffer.size > 0) wake.trySend(Unit)
            return@withLock
        }
        try {
            activeSink.send(pending.payload, pending.compression)
            outbox.acknowledge(pending.sequence)
            // Drain recovered backlog without waiting another flush interval. Conflation keeps
            // this at one wake-up even when producers are also active.
            retryBacklog = outbox.hasPending()
            if (retryBacklog || buffer.size > 0) wake.trySend(Unit)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            retryBacklog = true
            val delayMs = uploadRetryDelay(retryDelay(pending.attemptCount), t)
            outbox.markRetry(pending.sequence, nowMillis() + delayMs)
            // Move the rest of the memory buffer into durable storage even while the oldest row
            // is waiting for its retry deadline. FIFO delivery remains owned by the outbox.
            if (buffer.size > 0) wake.trySend(Unit)
        }
    }

    // Accessed under flushMutex. The SQL predicate remains authoritative.
    private var retryBacklog = false

    private fun persistBufferedEvents(now: Long) {
        outbox.prune(now)
        while (true) {
            val batch = drainEncodedBatch() ?: break
            val compression = if (batch.payload.size >= config.compressionMinBytes) {
                config.uploadCompression.wireCode
            } else {
                UploadCompression.None.wireCode
            }
            if (retryBacklog && outbox is SqlDelightEventOutbox && codec === JsonEventCodec &&
                outbox.appendBehindHead(batch.payload, batch.eventCount, now, config)
            ) continue
            outbox.enqueue(batch.id, batch.payload, compression, eventCount = batch.eventCount, nowMs = now)
        }
    }

    private data class EncodedBatch(val id: String, val payload: ByteArray, val eventCount: Int)

    /**
     * Drain the largest FIFO prefix whose complete wire envelope fits [PulseConfig.batchMaxBytes].
     * The cap includes identity and batch-id overhead, not just event bodies. Encoding is outside
     * the hook/emit hot path and uses a binary search, so a full 64-event batch needs at most seven
     * encodes rather than encoding every event as it is observed.
     */
    private fun drainEncodedBatch(): EncodedBatch? {
        while (buffer.size > 0) {
            val candidates = buffer.drain(config.batchMaxEvents)
            if (candidates.isEmpty()) return null
            val batchId = newId()
            var low = 1
            var high = candidates.size
            var acceptedCount = 0
            var acceptedPayload: ByteArray? = null

            while (low <= high) {
                val count = (low + high) ushr 1
                val encoded = codec.encode(
                    EventBatch(identity.toWire(config), candidates.subList(0, count), batchId),
                )
                if (encoded.size <= config.batchMaxBytes) {
                    acceptedCount = count
                    acceptedPayload = encoded
                    low = count + 1
                } else {
                    high = count - 1
                }
            }

            if (acceptedCount == 0) {
                // One malformed or unexpectedly large observation must not block every later event.
                oversizedEventsDropped++
                buffer.requeueFront(candidates.drop(1))
                continue
            }

            if (acceptedCount < candidates.size) {
                buffer.requeueFront(candidates.subList(acceptedCount, candidates.size))
            }
            return EncodedBatch(batchId, acceptedPayload!!, acceptedCount)
        }
        return null
    }

    private fun retryDelay(attemptCount: Int): Long {
        var delay = config.retryBaseDelayMs.coerceAtLeast(0)
        repeat(attemptCount.coerceIn(0, 16)) {
            delay = (delay * 2).coerceAtMost(config.retryMaxDelayMs)
        }
        return delay.coerceAtMost(config.retryMaxDelayMs)
    }

    /**
     * Ask the server whether this build should update. Returns [UpdateInfo] with
     * [UpdateAction.None] whenever there is no answer to be had — no platform configured, no
     * transport, a timeout, or a reply we cannot parse.
     *
     * Failing open is deliberate and load-bearing: this runs during app start, and a telemetry SDK
     * that can stop an app from starting is a worse problem than a missed update prompt.
     */
    suspend fun checkForUpdate(): UpdateInfo {
        val platform = config.platform ?: return UpdateInfo()
        val request = UpdateCheckRequest(
            platform = platform,
            appKey = config.projectId,
            packageName = config.packageName,
            buildNumber = config.buildNumber,
        )
        return try {
            val encoded = updateJson.encodeToString(UpdateCheckRequest.serializer(), request)
            val reply = sink?.request(PulseBizType.CLIENT_APP_UPDATE_CHECK, encoded.encodeToByteArray()) ?: return UpdateInfo()
            if (reply.isEmpty()) return UpdateInfo()
            val response = updateJson.decodeFromString(
                PulseResponse.serializer(UpdateCheckWireResult.serializer()),
                reply.decodeToString(),
            )
            if (!response.isSuccess) return UpdateInfo()
            response.data?.toInfo() ?: UpdateInfo()
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            UpdateInfo()
        }
    }

    suspend fun close() {
        if (closed) return
        closed = true
        loop?.cancelAndJoin()
        try {
            // 退出先完整落盘，网络收尾必须有界；未确认的批次留待下次启动。
            withTimeoutOrNull(1_000) { flushOnce() }
        } finally {
            sink?.close()
            outbox.close()
        }
    }

}

// An explicit service-unavailable reply proves the transport is reachable.
// Keep normal exponential backoff for offline devices and rate limiting.
internal fun uploadRetryDelay(baseMs: Long, failure: Throwable): Long {
    if (failure !is PulseResponseException || failure.code != 503 || baseMs < 8_000) return baseMs
    return kotlin.random.Random.nextLong(6_000, 8_001)
}

// Keep exponential backoff on overload. Spread reconnects across the last
// quarter of each window, bounding transient storage outages separately.
internal fun registrationRetryDelay(baseMs: Long, failure: Throwable): Long {
    val ceiling = when ((failure as? PulseResponseException)?.code) {
        503 -> baseMs.coerceAtMost(8_000)
        429 -> baseMs
        else -> return baseMs
    }
    return ceiling - kotlin.random.Random.nextLong(ceiling / 4 + 1)
}
