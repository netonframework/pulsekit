package pulse

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import neton.io.net.runReactor
import pulse.core.Identity
import pulse.core.PulseConfig
import pulse.transport.MsgTransEventSink
import kotlin.test.Test

/** Alternate replicas after storage recovery, with unique device IDs per connection. */
class LiveRegistrationWavesTest {
    @Test
    fun sustainedRegistrationsAfterRecovery() {
        val configs = listOf("PULSE_TEST_PORT", "PULSE_SECOND_PORT").map {
            val port = requireNotNull(System.getenv(it)).toInt()
            require(port in 1024..65535)
            PulseConfig(
                projectId = "pulse_ab25_1", platform = "android", packageName = "com.example.ab1",
                endpoint = "tcp://127.0.0.1:$port", buildNumber = 1, appVersion = "1.0",
            )
        }
        require(configs[0].endpoint != configs[1].endpoint)
        runReactor {
            val owner = this
            withTimeout(300_000) {
                repeat(20) { round ->
                    List(32) { index ->
                        async {
                            val id = "pulse-waves-$round-$index"
                            val config = configs[index % 2]
                            val sink = MsgTransEventSink.connect(owner, config, Identity(config.projectId, id, id))
                            try {
                                sink.heartbeat()
                            } finally {
                                sink.close()
                            }
                        }
                    }.awaitAll()
                    println("completed wave $round")
                }
            }
        }
    }
}
