package dev.avisnet.next.protocol

/**
 * Thrown by [HttpPort] implementations for a network failure or timeout ([httpStatus] `null`)
 * and for a non-2xx HTTP response ([httpStatus] set).
 *
 * [message] must be a fixed, human-readable description built from the host and the path only
 * (e.g. `"HTTP 503 from example.test/avis/Server/..."`): never a query string, a header, the request
 * body or the response text, which can hold personal data or the salted password.
 *
 * Implementations must not wrap a `CancellationException` in this class (see [HttpPort]).
 */
class TransportException(val httpStatus: Int?, message: String, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * Minimal HTTP transport the protocol client needs. Implementations (OkHttp, ...) live outside
 * this module and return the response body of a 2xx response as text.
 *
 * Contract for implementations:
 * - Bodies passed to [post] hold personal data: do not log them.
 * - Let `CancellationException` propagate untouched: never catch it, and never wrap it in a
 *   [TransportException], or cancelling a coroutine would surface as a network failure.
 * - Send `Accept: application/json`, and set explicit connect and read timeouts (the legacy client
 *   has none, so a stalled server would hang the call forever).
 *
 * @throws TransportException from both methods, for network/timeout failures (`httpStatus` null)
 *   and for HTTP status other than 2xx (`httpStatus` set).
 */
interface HttpPort {
    suspend fun get(url: String): String

    /** POSTs [jsonBody] with `Content-Type: application/json; charset=utf-8`. */
    suspend fun post(url: String, jsonBody: String): String
}

/**
 * URL composition of a province server (docs/api/00-overview.md, sec. 1.2) from the tracker's
 * `provinceWebServiceRoot`. The legacy client concatenates strings and needs the trailing slash
 * to be already there; here it is normalized.
 *
 * @throws IllegalArgumentException if [webServiceRoot] is blank.
 */
class ProvinceServer(webServiceRoot: String) {
    private val root: String

    init {
        val trimmed = webServiceRoot.trim()
        require(trimmed.isNotEmpty()) { "webServiceRoot must not be blank" }
        root = if (trimmed.endsWith('/')) trimmed else "$trimmed/"
    }

    /** `<root>Server/`: base of the ASMX web services. */
    val serverRoot: String = root + "Server/"

    /** `<root>Client/`: base of the file downloads. */
    val clientRoot: String = root + "Client/"

    /** `<serverRoot>WebServices/<service>.asmx/<method>`; [service] is given without extension. */
    fun serviceUrl(service: String, method: String): String = "${serverRoot}WebServices/$service.asmx/$method"

    /** URL of an entity CRUD operation: the web service is `<entity>WS` (sec. 1.2). */
    fun entityUrl(entity: String, operation: String): String = serviceUrl("${entity}WS", operation)
}
