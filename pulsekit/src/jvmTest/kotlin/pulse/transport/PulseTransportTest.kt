package pulse.transport

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.withTimeout
import neton.io.core.IoException
import neton.io.net.runReactor
import pulse.core.PulseEndpoint

class PulseTransportTest {
    @Test
    fun verifiedHandshakeWhenEndpointProvided() {
        val address = System.getenv("PULSE_TLS_SMOKE_ENDPOINT") ?: return
        val endpoint = PulseEndpoint.parse(address)
        assertEquals("tls", endpoint.scheme)
        runReactor {
            withTimeout(15000) { endpoint.clientTransport().open().close() }
        }
    }

    @Test
    fun plaintextPeerCannotReceiveRegistrationOrTriggerDowngrade() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 5000
            val handshake = FutureTask {
                listener.accept().use { socket ->
                    socket.soTimeout = 5000
                    val firstByte = socket.getInputStream().read()
                    socket.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                    firstByte
                }
            }
            thread(isDaemon = true) { handshake.run() }
            val endpoint = PulseEndpoint.parse("tls://127.0.0.1:${listener.localPort}")
            runReactor {
                withTimeout(10000) {
                    assertFailsWith<IoException> { endpoint.clientTransport().open() }
                }
            }
            assertEquals(0x16, handshake.get(), "Expected a TLS handshake record")
        }
    }
}
