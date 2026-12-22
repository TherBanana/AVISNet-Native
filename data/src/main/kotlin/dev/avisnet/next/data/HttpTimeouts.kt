package dev.avisnet.next.data

import java.time.Duration

/**
 * The four time limits of [OkHttpHttpPort]. OkHttp reads `0` as "no timeout" and refuses a value that
 * rounds to 0 milliseconds or exceeds `Int.MAX_VALUE` milliseconds, so every limit must be at least
 * one millisecond and at most `Int.MAX_VALUE` milliseconds (about 24 days): a stalled server can never
 * hang a call forever, and the failure shows up here, at construction, not deep inside the client.
 *
 * - [connect]: opening the connection (TCP and TLS handshake).
 * - [read]: silence while reading, per read of the socket (not the whole body).
 * - [write]: silence while writing the request.
 * - [call]: the whole call, from the request to the last byte of the body. It is the only limit that
 *   covers a server that keeps the body trickling in, so it must not be shorter than [read].
 */
class HttpTimeouts(
    val connect: Duration = Duration.ofSeconds(10),
    val read: Duration = Duration.ofSeconds(30),
    val write: Duration = Duration.ofSeconds(30),
    val call: Duration = Duration.ofSeconds(60),
) {
    init {
        require(isUsable(connect)) { "connect timeout must be between 1 ms and ${Int.MAX_VALUE} ms" }
        require(isUsable(read)) { "read timeout must be between 1 ms and ${Int.MAX_VALUE} ms" }
        require(isUsable(write)) { "write timeout must be between 1 ms and ${Int.MAX_VALUE} ms" }
        require(isUsable(call)) { "call timeout must be between 1 ms and ${Int.MAX_VALUE} ms" }
        require(call >= read) { "call timeout must not be shorter than the read timeout" }
    }

    private companion object {
        fun isUsable(duration: Duration): Boolean =
            !duration.isNegative && duration.toMillis() in 1L..Int.MAX_VALUE.toLong()
    }
}
