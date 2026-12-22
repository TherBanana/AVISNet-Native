package dev.avisnet.next.data

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.Test
import kotlin.test.assertEquals
import okhttp3.HttpUrl.Companion.toHttpUrl

/** `classifyIoFailure` is a pure function over the type of the exception: its text is never read. */
class OkHttpHttpPortClassificationTest {
    private fun kind(e: IOException) = classifyIoFailure(e)

    /** A chain whose first cause is level 1 and whose [leaf] sits at level [depth]. */
    private fun sslChain(depth: Int, leaf: Throwable): SSLException {
        var current: Throwable = leaf
        repeat(depth - 1) { current = RuntimeException(current) }
        val top = SSLHandshakeException("handshake")
        top.initCause(current)
        return top
    }

    @Test
    fun timeouts_are_TIMEOUT() {
        assertEquals(TransportFailureKind.TIMEOUT, kind(SocketTimeoutException()))
        assertEquals(TransportFailureKind.TIMEOUT, kind(SocketTimeoutException("Read timed out")))
        assertEquals(TransportFailureKind.TIMEOUT, kind(InterruptedIOException("timeout")))
    }

    @Test
    fun certificate_problems_are_TLS() {
        assertEquals(TransportFailureKind.TLS, kind(SSLPeerUnverifiedException("x")))
        val untrusted = SSLHandshakeException("PKIX path building failed")
        untrusted.initCause(CertificateException("expired"))
        assertEquals(TransportFailureKind.TLS, kind(untrusted))
    }

    // F13: a reset during the handshake is a network drop, not a security failure.
    @Test
    fun other_ssl_failures_are_NETWORK() {
        assertEquals(TransportFailureKind.NETWORK, kind(SSLHandshakeException("Connection closed by peer")))
        assertEquals(TransportFailureKind.NETWORK, kind(SSLException("generic")))
        assertEquals(TransportFailureKind.NETWORK, kind(SSLException("generic", IOException("reset"))))
    }

    // The cause does not change the class of the first level, except to look for a certificate problem.
    @Test
    fun an_inner_timeout_does_not_make_an_ssl_failure_a_timeout() {
        assertEquals(TransportFailureKind.NETWORK, kind(SSLException("x", SocketTimeoutException())))
        val handshake = SSLHandshakeException("x")
        handshake.initCause(SocketTimeoutException())
        assertEquals(TransportFailureKind.NETWORK, kind(handshake))
    }

    @Test
    fun everything_else_is_NETWORK() {
        val others = listOf(
            UnknownHostException("h"),
            ConnectException("refused"),
            NoRouteToHostException("no route"),
            IOException("Canceled"),
            UnknownServiceException("CLEARTEXT communication not permitted"),
            ProtocolException("unexpected end of stream"),
            IOException(),
        )
        for (other in others) {
            assertEquals(TransportFailureKind.NETWORK, kind(other), other::class.java.simpleName)
        }
    }

    @Test
    fun the_cause_chain_is_searched_up_to_five_levels_and_never_loops() {
        assertEquals(TransportFailureKind.TLS, kind(sslChain(1, CertificateException())))
        assertEquals(TransportFailureKind.TLS, kind(sslChain(5, CertificateException())))
        assertEquals(TransportFailureKind.NETWORK, kind(sslChain(6, CertificateException())))
        assertEquals(TransportFailureKind.NETWORK, kind(sslChain(50, CertificateException())))

        // A cycle: the chain never ends, the search does.
        val a = SSLHandshakeException("a")
        val b = IOException("b")
        a.initCause(b)
        b.initCause(a)
        assertEquals(TransportFailureKind.NETWORK, kind(a))
    }

    @Test
    fun a_failure_is_classified_by_type_not_by_text() {
        // A timeout whose text talks about certificates is still a timeout; a certificate error whose
        // text says "timeout" is still a TLS error.
        assertEquals(TransportFailureKind.TIMEOUT, kind(SocketTimeoutException("CertificateException")))
        assertEquals(TransportFailureKind.TLS, kind(SSLPeerUnverifiedException("timeout")))
        assertEquals(TransportFailureKind.NETWORK, kind(IOException("timeout")))
    }

    @Test
    fun hostAndPath_drops_port_query_and_userinfo() {
        val full = "https://" + "user:pw@example.test:8443/a/b?q=1&PIN=2#frag"
        assertEquals("example.test/a/b", hostAndPath(full.toHttpUrl()))
        assertEquals("example.test/", hostAndPath("https://example.test".toHttpUrl()))
        assertEquals("127.0.0.1/x", hostAndPath("http://127.0.0.1:8080/x?y=1".toHttpUrl()))
        assertEquals("::1/x", hostAndPath("http://[::1]:8080/x".toHttpUrl()))
    }

    @Test
    fun TransportFailure_carries_only_the_kind_and_the_type_name() {
        val failure = TransportFailure(TransportFailureKind.NETWORK, "ConnectException")
        assertEquals("NETWORK", failure.message)
        assertEquals("NETWORK", failure.localizedMessage)
        assertEquals(null, failure.cause)
        assertEquals("ConnectException", failure.exceptionType)
        assertEquals(null, TransportFailure(TransportFailureKind.HTTP_STATUS).exceptionType)
        assertEquals(
            listOf(
                "INSECURE_URL", "INVALID_URL", "TIMEOUT", "NETWORK", "TLS", "RESPONSE_TOO_LARGE", "HTTP_STATUS", "UNEXPECTED",
            ),
            TransportFailureKind.entries.map { it.name },
        )
    }
}
