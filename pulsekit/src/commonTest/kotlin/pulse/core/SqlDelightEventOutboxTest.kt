package pulse.core

import pulse.deleteTestDirectory
import pulse.installTestSqlite
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqlDelightEventOutboxTest {
    init { installTestSqlite() }

    @Test
    fun survivesCloseAndOnlyAckDeletes() {
        val dir = "${pulse.testTempRoot()}/pulse-outbox-${newId()}"
        val now = nowMillis()
        try {
            SqlDelightEventOutbox(dir).use { first ->
                first.enqueue("one", byteArrayOf(1, 2), 0, 2, now)
                first.enqueue("two", byteArrayOf(3), 0, 1, now + 1)
                assertEquals("one", first.oldestDue(now + 1)?.batchId)
            }

            SqlDelightEventOutbox(dir).use { reopened ->
                val one = reopened.oldestDue(now + 1)!!
                assertEquals(listOf<Byte>(1, 2), one.payload.toList())
                reopened.markRetry(one.sequence, now + 500)
                assertTrue(reopened.hasPending())
                assertEquals("one", reopened.oldestDue(now + 500)?.batchId)
                reopened.acknowledge(one.sequence)
                val two = reopened.oldestDue(now + 500)!!
                assertEquals("two", two.batchId)
                reopened.acknowledge(two.sequence)
                assertFalse(reopened.hasPending())
            }
        } finally {
            deleteTestDirectory(dir)
        }
    }

    @Test
    fun compactionPreservesFifoIdentityAndRetryBytesAcrossRestart() {
        val dir = "${pulse.testTempRoot()}/pulse-outbox-${newId()}"
        val now = nowMillis()
        val config = PulseConfig("p", "tcp://localhost:6000", batchMaxEvents = 2)
        fun payload(id: String, user: String = "u") = JsonEventCodec.encode(EventBatch(
            WireIdentity("p", "i", "d", user),
            listOf(Event(id, now, "s", EventKind.Analytics, id)), id,
        ))
        try {
            SqlDelightEventOutbox(dir).use { box ->
                box.enqueue("a", payload("a"), 0, 1, now)
                assertFalse(box.appendBehindHead(payload("b"), 1, now, config))
                box.enqueue("b", payload("b"), 0, 1, now)
                assertFalse(box.appendBehindHead(payload("c", "other"), 1, now, config))
                assertFalse(box.appendBehindHead(payload("c"), 1, now + 16_000, config))
                assertFalse(box.appendBehindHead(payload("c"), 1, now, config.copy(batchMaxBytes = payload("c").size + 1)))
                assertTrue(box.appendBehindHead(payload("c"), 1, now, config))
                assertFalse(box.appendBehindHead(payload("d"), 1, now, config))
            }
            SqlDelightEventOutbox(dir).use { box ->
                val head = checkNotNull(box.oldestDue(now))
                assertTrue(head.payload.contentEquals(payload("a")))
                box.acknowledge(head.sequence)
                val tail = checkNotNull(box.oldestDue(now))
                assertEquals("b", tail.batchId)
                assertEquals(2, tail.eventCount)
                assertEquals(listOf("b", "c"), JsonEventCodec.decode(tail.payload).events.map { it.id })
            }
        } finally {
            deleteTestDirectory(dir)
        }
    }

    private inline fun <T : EventOutbox, R> T.use(block: (T) -> R): R =
        try { block(this) } finally { close() }
}
