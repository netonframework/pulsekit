package pulse

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import neton.io.net.runReactor
import pulse.core.Identity
import pulse.core.PulseConfig
import pulse.core.PulseResponseException
import pulse.transport.MsgTransEventSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LiveReplicaRaceTest {
    private fun replicas(): List<PulseConfig> {
        val ports = listOf("PULSE_TEST_PORT", "PULSE_SECOND_PORT").map {
            requireNotNull(System.getenv(it)).toInt()
        }
        require(ports.distinct().size == 2 && ports.all { it in 1024..65535 })
        return ports.map { port ->
            PulseConfig(
                projectId = "pulse_ab25_1", platform = "android", packageName = "com.example.ab1",
                endpoint = "tcp://127.0.0.1:$port", buildNumber = 1, appVersion = "1.0",
            )
        }
    }

    @Test
    fun simultaneousRegistrationsLeaveOneOwner() {
        val configs = replicas()
        val identity = Identity("pulse_ab25_1", "replica-race", "replica-race")
        runReactor {
            val owner = this
            withTimeout(180_000) {
                repeat(40) {
                    val attempts = configs.map { config ->
                        async {
                            try {
                                MsgTransEventSink.connect(owner, config, identity)
                            } catch (e: PulseResponseException) {
                                // The other registration may win before cache publication.
                                assertEquals(503, e.code)
                                null
                            }
                        }
                    }
                    val sockets = attempts.mapNotNull { it.await() }
                    try {
                        var accepted = 0
                        for (socket in sockets) {
                            try {
                                socket.heartbeat()
                                accepted++
                            } catch (e: PulseResponseException) {
                                assertEquals(403, e.code)
                            }
                        }
                        assertEquals(1, accepted)
                        delay(350)
                    } finally {
                        sockets.forEach { it.close() }
                    }
                }
            }
        }
    }

    @Test
    fun heartbeatDuringReplacement() {
        val configs = replicas()
        val identity = Identity("pulse_ab25_1", "replica-race", "replica-race")
        runReactor {
            val owner = this
            withTimeout(180_000) {
                repeat(40) { round ->
                    val old = MsgTransEventSink.connect(owner, configs[round % 2], identity)
                    try {
                        val replacement = async {
                            MsgTransEventSink.connect(owner, configs[1 - round % 2], identity)
                        }
                        val pending = async {
                            try {
                                old.heartbeat()
                                true
                            } catch (e: PulseResponseException) {
                                assertEquals(403, e.code)
                                false
                            }
                        }
                        val current = replacement.await()
                        try {
                            println("round=$round overlappingHeartbeatAccepted=${pending.await()}")
                            assertEquals(403, assertFailsWith<PulseResponseException> { old.heartbeat() }.code)
                            current.heartbeat()
                            delay(350)
                        } finally {
                            current.close()
                        }
                    } finally {
                        old.close()
                    }
                }
            }
        }
    }
}
