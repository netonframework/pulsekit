package pulse

import neton.io.net.runReactor
import pulse.core.Identity
import pulse.core.PulseConfig
import pulse.core.PulseResponseException
import pulse.transport.MsgTransEventSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LiveHeartbeatTest {
    @Test
    fun replacedSocketCannotRefresh() {
        val port = requireNotNull(System.getenv("PULSE_TEST_PORT")).toInt()
        val second = System.getenv("PULSE_SECOND_PORT")?.toInt() ?: port
        fun config(p: Int) = PulseConfig(
            projectId = "pulse_ab25_1", platform = "android", packageName = "com.example.ab1",
            endpoint = "tcp://127.0.0.1:$p", buildNumber = 1, appVersion = "1.0",
        )
        val identity = Identity("pulse_ab25_1", "heartbeat-test", "heartbeat-test")
        runReactor {
            val old = MsgTransEventSink.connect(this, config(port), identity)
            try {
                old.heartbeat()
                val current = MsgTransEventSink.connect(this, config(second), identity)
                try {
                    repeat(3) {
                        assertEquals(403, assertFailsWith<PulseResponseException> { old.heartbeat() }.code)
                        current.heartbeat()
                    }
                } finally {
                    current.close()
                }
            } finally {
                old.close()
            }
        }
    }
}
