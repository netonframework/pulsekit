package pulse

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import neton.io.net.runReactor
import pulse.core.Identity
import pulse.core.PulseConfig
import pulse.transport.MsgTransEventSink
import kotlin.test.Test

/** Only included by -PliveIngest=true. Use a disposable loopback stack. */
class LiveDisconnectTest {
    @Test
    fun simultaneousClose() {
        val port = requireNotNull(System.getenv("PULSE_TEST_PORT")).toInt()
        require(port in 1024..65535)
        val config = PulseConfig(
            projectId = "pulse_ab25_1", platform = "android", packageName = "com.example.ab1",
            endpoint = "tcp://127.0.0.1:$port", buildNumber = 1, appVersion = "1.0",
        )
        runReactor {
            withTimeout(240_000) {
                val sinks = mutableListOf<MsgTransEventSink>()
                try {
                    repeat(1280) { i ->
                        val id = "close-test-$i"
                        sinks.add(MsgTransEventSink.connect(this, config, Identity(config.projectId, id, id)))
                    }
                    sinks.first().heartbeat()
                    sinks.last().heartbeat()
                } finally {
                    coroutineScope { sinks.forEach { sink -> launch { sink.close() } } }
                }
            }
        }
    }
}
