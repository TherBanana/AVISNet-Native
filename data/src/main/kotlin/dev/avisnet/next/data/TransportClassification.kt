package dev.avisnet.next.data

import java.io.IOException
import java.io.InterruptedIOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.HttpUrl

/** How many causes below the exception are searched for a certificate problem. */
private const val MAX_CAUSE_DEPTH = 5

/**
 * Classifies an `IOException` of the network layer by its TYPE (never by its text, which may hold
 * URLs and addresses). This is the only file of the module that walks the cause chain.
 *
 * - A timeout (`SocketTimeoutException`, any `InterruptedIOException`: the overall timeout of OkHttp
 *   is one, and so is a thread interruption, which is classified the same way) is [TransportFailureKind.TIMEOUT], checked first because a timeout during the TLS
 *   handshake is still a timeout.
 * - A certificate problem (`SSLPeerUnverifiedException`, or an `SSLException` with a
 *   `CertificateException` among its first five causes) is [TransportFailureKind.TLS]: the user can do
 *   nothing about it and it could be an attack.
 * - Every other `SSLException` (typically a connection reset during the handshake) is a dropped
 *   network, and saying "secure connection failed" would mislead: [TransportFailureKind.NETWORK].
 *   Known cost: a handshake refused for an unsupported TLS version also reads as "network".
 * - Everything else is [TransportFailureKind.NETWORK].
 */
internal fun classifyIoFailure(e: IOException): TransportFailureKind = when {
    e is InterruptedIOException -> TransportFailureKind.TIMEOUT
    e is SSLPeerUnverifiedException -> TransportFailureKind.TLS
    e is SSLException && hasCertificateCause(e) -> TransportFailureKind.TLS
    else -> TransportFailureKind.NETWORK
}

private fun hasCertificateCause(e: Throwable): Boolean {
    // `take` bounds the walk, so a cyclic chain cannot loop.
    return generateSequence(e.cause) { it.cause }.take(MAX_CAUSE_DEPTH).any { it is CertificateException }
}

/** Host and path only: no port, no query, no user information. The base of every message of the port. */
internal fun hostAndPath(url: HttpUrl): String = url.host + url.encodedPath
