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
        runReactor {
            val results = List(count) { index ->
                async {
                    val id = "overload-$index"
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
            println(results.groupingBy { it }.eachCount())
            assertEquals(count - 257, results.count { it == "code-429" })
            assertEquals(257, results.count { it == "timeout" })
        }
    }
}
