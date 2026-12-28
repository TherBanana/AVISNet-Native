package dev.avisnet.next.data

import dev.avisnet.next.protocol.FilePort
import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.TransportException
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink

/**
 * [HttpPort] on OkHttp. One instance per app: it owns the only `OkHttpClient` (connection pool and
 * dispatcher are shared by all the provinces). Build it with [create]; nothing OkHttp appears in the
 * public API.
 *
 * Contract (the one of [HttpPort], made measurable by `OkHttpHttpPort*Test`):
 * - **HTTPS only.** Any other scheme, a host that is missing, or user information in the URL is refused
 *   before a connection is opened. The credentials travel in the body of the POSTs, so there are
 *   no redirects (a 3xx is an error with its status), no cookies, no cache, no authenticator, no
 *   interceptor, no pinning (34 provinces on different hosts: the defence is HTTPS, the system trust
 *   store and the HTTPS-only network configuration of the app). Accepted risk: the host that receives
 *   the PIN (over TLS) is the one the tracker names, a third-party host.
 * - **No silent retry.** `retryOnConnectionFailure` is off: OkHttp would otherwise send a POST again
 *   when a pooled connection dies, and a doubled booking is not acceptable. A failure after the request
 *   was sent is ambiguous and goes up to the caller. That setting does not cover everything: OkHttp also
 *   repeats a request by itself after `503` with `Retry-After: 0` (and `408`, `421` when the setting is
 *   on). Every POST therefore carries a one-shot body, which makes OkHttp send it exactly once, whatever
 *   the server answers. A GET has no body to mark: OkHttp repeats it once after `503` with
 *   `Retry-After: 0`. That is accepted: a GET (the tracker, a form, the latest release on GitHub) only reads, and the repetition
 *   is pinned by a test so that a change of OkHttp is noticed.
 * - **Timeouts** are explicit (see [HttpTimeouts]); the overall one also bounds the reading of the body.
 * - **Body**: only for a 2xx (the body of an error is never read), at most `maxResponseBytes` AFTER the
 *   decompression of gzip (a compression bomb is capped too), decoded as UTF-8 with an initial BOM
 *   removed; the charset declared by the server is ignored (JSON is UTF-8). An empty body is the empty
 *   string: the caller decides. If the server declares a `Content-Length` SMALLER than the body it
 *   sends, OkHttp stops at the declared length without an error and the caller gets a truncated text,
 *   which its parser rejects as malformed; there is no further defence, the truncation is a fault of
 *   the server. A declared length larger than what arrives is a network failure.
 * - **Errors** are always a `TransportException` (`httpStatus` null for network failures and timeouts)
 *   with a fixed message made of host and path only, and a [TransportFailure] as the only cause. No
 *   query string, header, request or response body, address or original exception text ever reaches a
 *   message or a cause.
 * - **Cancellation**: cancelling the coroutine cancels the OkHttp call. A `CancellationException` is
 *   never caught nor wrapped.
 *
 * What the port does not do: no retry or backoff, no cache, no streamed
 * content ([getBytes] keeps the whole file in memory, under its own cap), no mapping to user-facing errors.
 *
 * Internal loggers of OkHttp (contract with the app): OkHttp writes by itself to platform loggers
 * (`okhttp3.OkHttpClient`, `okhttp3.internal.http2.Http2`, via `java.util.logging`), for instance
 * "Callback failure for call to ..." with the URL when an `Error` escapes a callback. This module logs
 * nothing, but the app must not raise the level of those loggers in release builds.
 */
class OkHttpHttpPort private constructor(
    timeouts: HttpTimeouts,
    private val maxResponseBytes: Int,
    private val allowLoopbackCleartext: Boolean,
    private val maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
) : HttpPort, FilePort {
    init {
        require(maxResponseBytes > 0) { "maxResponseBytes must be positive" }
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(timeouts.connect)
        .readTimeout(timeouts.read)
        .writeTimeout(timeouts.write)
        .callTimeout(timeouts.call)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .connectionSpecs(
            if (allowLoopbackCleartext) {
                listOf(ConnectionSpec.CLEARTEXT, ConnectionSpec.MODERN_TLS)
            } else {
                listOf(ConnectionSpec.MODERN_TLS)
            },
        )
        .build()

    /** For the tests of the settings only. */
    internal val clientForTests: OkHttpClient get() = client

    /** Calls in flight, for the cancellation tests. */
    internal fun runningCalls(): Int = client.dispatcher.runningCallsCount()

    override suspend fun get(url: String): String = exchange(url, JSON, null, ::readResponse)

    override suspend fun post(url: String, jsonBody: String): String = exchange(url, JSON, jsonBody.toRequestBody(JSON_UTF8), ::readResponse)

    override suspend fun getBytes(url: String): ByteArray = exchange(url, "*/*", null) { response, target, isActive ->
        response.use { if (isActive()) readBuffer(it, target, maxFileBytes).readByteArray() else ByteArray(0) }
    }

    private suspend fun <T> exchange(
        rawUrl: String,
        accept: String,
        body: RequestBody?,
        read: (Response, String, () -> Boolean) -> T,
    ): T {
        val url = checkedUrl(rawUrl)
        val target = hostAndPath(url)
        val builder = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", DEFAULT_USER_AGENT)
        val request = if (body == null) builder.get().build() else builder.post(OneShotBody(body)).build()

        return suspendCancellableCoroutine { continuation ->
            val newCall = client.newCall(request)
            continuation.invokeOnCancellation { newCall.cancel() }
            newCall.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        val kind = classifyIoFailure(e)
                        continuation.resumeWithException(
                            transportException(kind, target, null, e::class.java.simpleName),
                        )
                    }

                    override fun onResponse(call: Call, response: Response) {
                        continuation.resumeOnce(target) { read(response, target) { continuation.isActive } }
                    }
                },
            )
        }
    }

    /**
     * The text of [response], which is ALWAYS closed here (a response left open keeps its socket):
     * a call whose coroutine is no longer [isActive] is closed unread, the body of a non-2xx is closed
     * unread, a body over the cap is closed after at most `maxResponseBytes + 1` bytes.
     */
    internal fun readResponse(response: Response, target: String, isActive: () -> Boolean): String =
        response.use { if (isActive()) readBody(it, target) else "" }

    /** Refuses anything but HTTPS (and, for the test door, loopback cleartext) before any connection. */
    private fun checkedUrl(rawUrl: String): HttpUrl {
        val url = rawUrl.toHttpUrlOrNull() ?: throw transportException(TransportFailureKind.INVALID_URL, "", null, null)
        // OkHttp is lenient: it reads a URL with extra slashes after the scheme as if they were not there
        // (three slashes then "x" is the host "x"). A province root like that is a mistake, not a host.
        if (!hasCanonicalAuthority(rawUrl)) throw transportException(TransportFailureKind.INVALID_URL, "", null, null)
        val secure = url.scheme == "https"
        val loopbackCleartext = allowLoopbackCleartext && url.scheme == "http" && url.host in LOOPBACK_HOSTS
        if (!secure && !loopbackCleartext) throw transportException(TransportFailureKind.INSECURE_URL, "", null, null)
        if (url.host.isEmpty() || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw transportException(TransportFailureKind.INVALID_URL, "", null, null)
        }
        return url
    }

    /**
     * `scheme://host...` read from the text itself: right after the scheme comes `://` and then something
     * that is not a slash or a backslash. The `://` is looked for at the end of the scheme, never later
     * (a query such as `?a=://b` must not satisfy it). Whitespace around the URL is ignored like OkHttp does.
     */
    private fun hasCanonicalAuthority(rawUrl: String): Boolean {
        val text = rawUrl.trim(' ', '\t', '\n', '\r', '\u000C')
        val schemeEnd = text.indexOf(':')
        if (schemeEnd < 1 || !text.startsWith("//", schemeEnd + 1)) return false
        val first = text.getOrNull(schemeEnd + 3)
        return first != null && first != '/' && first != '\\'
    }

    /** The text of a 2xx response, or a `TransportException` (status, cap). An `IOException` goes up as it is. */
    private fun readBody(response: Response, target: String): String {
        val text = readBuffer(response, target, maxResponseBytes).readString(Charsets.UTF_8)
        return if (text.startsWith(BOM)) text.substring(1) else text
    }

    /** The whole body of a 2xx, at most [cap] bytes. */
    private fun readBuffer(response: Response, target: String, cap: Int): Buffer {
        val status = response.code
        if (!response.isSuccessful) {
            // The body of an error is not read: it is closed unread by the caller's `use`.
            throw transportException(TransportFailureKind.HTTP_STATUS, target, status, null)
        }
        val body = response.body
        val declared = body.contentLength()
        if (declared > cap) {
            throw transportException(TransportFailureKind.RESPONSE_TOO_LARGE, target, null, null)
        }
        val source = body.source()
        // One byte more than the cap: enough to know that the body does not fit, without reading it all.
        source.request(cap.toLong() + 1)
        if (source.buffer.size > cap) {
            throw transportException(TransportFailureKind.RESPONSE_TOO_LARGE, target, null, null)
        }
        return source.buffer
    }

    companion object {
        /** Cap on the body, measured after the decompression: the responses of the protocol are small JSON. */
        const val DEFAULT_MAX_RESPONSE_BYTES: Int = 4 * 1024 * 1024

        /** Cap of [getBytes]: a scanned form is bigger than a JSON answer. */
        const val DEFAULT_MAX_FILE_BYTES: Int = 20 * 1024 * 1024

        const val DEFAULT_USER_AGENT: String = "AVISNet-Next"

        private const val JSON = "application/json"
        private const val BOM = "\uFEFF"
        private val JSON_UTF8 = "application/json; charset=utf-8".toMediaType()
        private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "::1")

        /** The port of production: HTTPS only. There is no parameter that changes that policy. */
        fun create(
            timeouts: HttpTimeouts = HttpTimeouts(),
            maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
        ): OkHttpHttpPort = OkHttpHttpPort(timeouts, maxResponseBytes, allowLoopbackCleartext = false)

        /**
         * The only door to cleartext: HTTP to `127.0.0.1`, `localhost` and `::1`, for the tests of the
         * port against a local server. `internal` (invisible to the app); a source guard in the tests
         * keeps the name out of every other file. Limit: `internal` is a rule of the Kotlin compiler,
         * not of the bytecode, where the member is public with a mangled name.
         */
        internal fun createForLoopbackTests(
            timeouts: HttpTimeouts = HttpTimeouts(),
            maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
            maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
        ): OkHttpHttpPort = OkHttpHttpPort(timeouts, maxResponseBytes, allowLoopbackCleartext = true, maxFileBytes)
    }
}

private fun transportException(
    kind: TransportFailureKind,
    target: String,
    status: Int?,
    exceptionType: String?,
): TransportException {
    val message = when (kind) {
        TransportFailureKind.TIMEOUT -> "Timeout from $target"
        TransportFailureKind.NETWORK -> "Network failure with $target"
        TransportFailureKind.TLS -> "TLS failure with $target"
        TransportFailureKind.RESPONSE_TOO_LARGE -> "Response too large from $target"
        TransportFailureKind.HTTP_STATUS -> "HTTP $status from $target"
        TransportFailureKind.UNEXPECTED -> "Unexpected failure with $target"
        TransportFailureKind.INSECURE_URL -> "Refused URL (HTTPS required)"
        TransportFailureKind.INVALID_URL -> "Refused URL (invalid)"
    }
    return TransportException(status, message, TransportFailure(kind, exceptionType))
}

/**
 * Resumes this coroutine exactly once with the outcome of [compute], whatever happens (F14a). It runs
 * inside an OkHttp callback, where nothing can suspend, so no `CancellationException` is born in it:
 * - a value resumes with it;
 * - a `TransportException` is delivered as it is, an `IOException` is classified by its type, any
 *   other `RuntimeException` becomes `UNEXPECTED` (only the class name is kept, never the text);
 * - an `Error` (an out of memory while reading 4 MiB) is not caught: the `finally` resumes the
 *   coroutine with a fixed `UNEXPECTED` failure so the caller is never left suspended, and the `Error`
 *   goes on to OkHttp, which writes it to its own logger (see the contract in [OkHttpHttpPort]).
 * A cancelled coroutine ignores the resume, so the late answer of a cancelled call is dropped.
 */
internal fun <T> CancellableContinuation<T>.resumeOnce(target: String, compute: () -> T) {
    var delivered = false
    try {
        val text = compute()
        resume(text)
        delivered = true
    } catch (failure: TransportException) {
        resumeWithException(failure)
        delivered = true
    } catch (io: IOException) {
        resumeWithException(transportException(classifyIoFailure(io), target, null, io::class.java.simpleName))
        delivered = true
    } catch (unexpected: RuntimeException) {
        resumeWithException(transportException(TransportFailureKind.UNEXPECTED, target, null, unexpected::class.java.simpleName))
        delivered = true
    } finally {
        if (!delivered) {
            resumeWithException(transportException(TransportFailureKind.UNEXPECTED, target, null, null))
        }
    }
}

/**
 * A request body that says it can be sent only once (`isOneShot`). OkHttp then never sends the request
 * again by itself: not after a `503` with `Retry-After: 0` (a follow-up that no client setting turns off:
 * measured on 5.5.1, `followRedirects` and `retryOnConnectionFailure` do not cover it), not after a
 * `408` or `421`, and not on a connection that fails. A POST can be a booking: sending it twice is a
 * double booking, so the decision to try again is always the caller's.
 */
private class OneShotBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)

    override fun isOneShot(): Boolean = true
}
