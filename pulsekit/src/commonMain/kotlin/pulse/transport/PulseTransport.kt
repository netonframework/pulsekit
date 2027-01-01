package pulse.transport

import msgtrans.transport.ClientTransport
import msgtrans.transport.TcpClientTransport
import neton.io.core.IoStream
import neton.openssl.TlsContext
import neton.tls.peerIdentityOf
import neton.tls.systemTrustRootsPem
import neton.tls.tlsConnect
import pulse.core.PulseEndpoint

internal fun PulseEndpoint.clientTransport(): ClientTransport = when (scheme) {
    "tcp" -> TcpClientTransport(host, port)
    "tls" -> SecurePulseTransport(this)
    else -> error("Unsupported Pulse transport: $scheme")
}

// The TLS handshake must finish before msgtrans can send even its registration frame.
private class SecurePulseTransport(private val endpoint: PulseEndpoint) : ClientTransport {
    override suspend fun open(): IoStream {
        val identity = peerIdentityOf(endpoint.host)
        val context = TlsContext(server = false, trustRootsPem = roots)
        try {
            val stream = TcpClientTransport(endpoint.host, endpoint.port).open()
            return tlsConnect(stream, context, identity, handshakeTimeoutMillis = 10_000)
        } finally {
            context.close()
        }
    }
}

private val roots by lazy {
    try {
        systemTrustRootsPem()
    } catch (_: UnsupportedOperationException) {
        // iOS cannot enumerate system anchors. Only trust the public ISRG roots used by Weey.
        ISRG_ROOTS.encodeToByteArray()
    }
}
