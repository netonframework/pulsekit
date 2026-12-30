package pulse

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import neton.io.net.runReactor
import pulse.core.Identity
import pulse.core.PulseConfig
import pulse.core.PulseResponseException
import pulse.transport.MsgTransEventSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Opt-in only. Hold the isolated app's registration lookup blocked throughout the burst. */
class LiveRegistrationPressureTest {
    @Test
    fun blockedRegistrationIsBounded() {
        val count = requireNotNull(System.getenv("PULSE_BLOCKED_CONNECTS")).toInt()
        require(count in 258..512)
        val port = requireNotNull(System.getenv("PULSE_TEST_PORT")).toInt()
        val config = PulseConfig(
            projectId = "pulse_ab25_1", platform = "android", packageName = "com.example.ab1",
            endpoint = "tcp://127.0.0.1:$port", buildNumber = 1, appVersion = "1.0",
        )
        val rounds = System.getenv("PULSE_BLOCKED_ROUNDS")?.toInt() ?: 1
        require(rounds in 1..10)
        runReactor {
            repeat(rounds) { round ->
                val results = List(count) { index ->
                    async {
                        val id = "overload-$round-$index"
                        withTimeoutOrNull(15_000) {
                            try {
                                MsgTransEventSink.connect(this, config, Identity(config.projectId, id, id)).close()
                                "accepted"
                            } catch (e: PulseResponseException) {
                                "code-${e.code}"
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (e: Exception) {
                                e::class.simpleName ?: "error"
                            }
                        } ?: "timeout"
                    }
                }.awaitAll()
                println("round=$round ${results.groupingBy { it }.eachCount()}")
                // The lock deadline must release the handler before the SDK times out.
                // A slow burst may refill slots after the first 503.
                val busy = results.count { it == "code-429" }
                val unavailable = results.count { it == "code-503" }
                assertEquals(count, busy + unavailable)
                assertTrue(unavailable >= 257, "expected one handler and 256 queued registrations")
                assertTrue(busy > 0, "burst did not saturate registration")
                if (round + 1 < rounds) kotlinx.coroutines.delay(1_000)
            }
        }
    }
}
