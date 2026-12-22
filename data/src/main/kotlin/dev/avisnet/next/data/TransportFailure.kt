package dev.avisnet.next.data

/** Why a transport call failed. Carried by [TransportFailure], the only cause [OkHttpHttpPort] attaches. */
enum class TransportFailureKind {
    /** The URL is not HTTPS (or, for the loopback test door, not loopback). Nothing was sent. */
    INSECURE_URL,

    /** The URL cannot be parsed, has no host, or carries user information. Nothing was sent. */
    INVALID_URL,

    /** Any of the timeouts, the overall one included. */
    TIMEOUT,

    /** DNS, refused or dropped connection, truncated body, anything else at the network level. */
    NETWORK,

    /** The certificate of the server was not accepted (invalid, expired, wrong host). */
    TLS,

    /** The body is bigger than the cap, before or after decompression. */
    RESPONSE_TOO_LARGE,

    /** The server answered with a status other than 2xx (redirects included: they are not followed). */
    HTTP_STATUS,

    /** A failure that is none of the above (a bug, an `Error` in a callback). */
    UNEXPECTED,
}

/**
 * The cause of every `TransportException` produced by this module. Privacy: its message is only the
 * name of [kind], it has no cause, and [exceptionType] is the simple class name of the original
 * exception (a type name, never its text; with code shrinking in a release build the name may be
 * obfuscated, so it is a debugging aid, not something to show or match on). The original exception of OkHttp or the JDK is dropped
 * on purpose: its message can hold a URL with a query string or a socket address.
 */
class TransportFailure(val kind: TransportFailureKind, val exceptionType: String? = null) : Exception(kind.name)
