package dev.avisnet.next.protocol

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Client of one province server: signs requests ([RequestSigner]), sends them through [http] and
 * decodes the replies ([Asmx], [Replies]). It keeps no session: every call carries credentials.
 *
 * Signed calls ([custom], [entity]) calibrate [clock] on first use. When the server rejects the
 * credentials (`CredentialsRejected`, typically a stale timestamp delta) the call is retried
 * exactly once after recalibrating; a second rejection is thrown to the caller (who should then
 * ask for the PIN). Every other failure is thrown as is, never retried: [ProtocolException]
 * (`Server`, `Application`, `Malformed`), [TransportException], [MalformedResponseException] and
 * [InvalidServerTimestampException].
 *
 * Calibration is serialized by an internal [Mutex], so concurrent callers produce a single
 * GetTimestamp. Use one client per [clock] and province server. Only `suspend` functions, no
 * dispatcher assumptions. This class does not log: requests hold personal data and secrets.
 *
 * @param locale read at the moment each request is built.
 */
class AvisClient(
    private val server: ProvinceServer,
    private val http: HttpPort,
    private val clock: ServerClock,
    private val locale: () -> String,
) {
    private val signer = RequestSigner(clock)
    private val calibration = Mutex()

    // Number of completed calibrations. Written only while holding [calibration]; read lock-free
    // to tell whether another coroutine recalibrated since a request was sent.
    @Volatile
    private var calibrations = 0L

    /** Asks the server for its time (`LoginWS.asmx/GetTimestamp`) and calibrates [clock] with it. */
    suspend fun calibrateClock() {
        calibration.withLock { fetchAndCalibrate() }
    }

    /**
     * Dialect C call to `<service>.asmx/<method>`; [service] is the web service name without
     * extension (e.g. `"DonatoreWS"`). [args] are merged into the signed request.
     *
     * @return the reply object, after `BaseOR`, `LoginOR` and `MethodOR` were checked. It holds the
     * donor's personal data: callers must not log it.
     */
    suspend fun custom(
        credentials: Credentials,
        service: String,
        method: String,
        args: JsonObject = JsonObject(emptyMap()),
        resend: Boolean = true,
    ): JsonObject {
        val url = server.serviceUrl(service, method)
        return authenticated(resend) {
            Replies.custom(Asmx.unwrap(http.post(url, signer.custom(credentials, locale(), args))))
        }
    }

    /**
     * Dialect D call to `<entity>WS.asmx/<operation>`.
     *
     * @return `OperationReply.Result` (`JsonNull` if absent). It holds the donor's personal data:
     * callers must not log it.
     */
    suspend fun entity(
        credentials: Credentials,
        entity: String,
        operation: String,
        argument: JsonElement? = null,
    ): JsonElement {
        val url = server.entityUrl(entity, operation)
        return authenticated {
            Replies.entity(Asmx.unwrap(http.post(url, signer.entity(credentials, locale(), argument))))
        }
    }

    /**
     * Dialect B call (login, registration, ...): unsigned, no calibration and no retry. A reply
     * with `OperationOK = false` is returned, not thrown: the caller decides.
     */
    suspend fun anonymous(service: String, method: String, args: JsonObject): SimpleReply {
        val url = server.serviceUrl(service, method)
        return Replies.simple(Asmx.unwrap(http.post(url, signer.anonymous(locale(), args))))
    }

    /**
     * Downloads and parses the tracker at [trackerUrl] (`GET`, unauthenticated; the caller may
     * append a cache-buster). The tracker is global: it does not depend on [server]. No retry.
     *
     * @throws MalformedResponseException if the tracker body is not valid.
     */
    suspend fun fetchTracker(trackerUrl: String): TrackerInfo = TrackerParser.parse(http.get(trackerUrl))

    /**
     * Province handshake (`HandshakeWS.asmx`): unsigned, no calibration and no retry. Uses
     * `HandshakeLocalized` with `{"Language": language}` when [language] is given (only valid
     * after a plain handshake reported `AllowUserLanguageSelection == "1"`), `Handshake` otherwise.
     * The result may be disabled ([ProvinceConfig.isEnabled]): callers must check it.
     */
    suspend fun handshake(language: String? = null): ProvinceConfig {
        val (method, body) = if (language == null) {
            "Handshake" to "{}"
        } else {
            "HandshakeLocalized" to buildJsonObject { put("Language", language) }.toString()
        }
        return HandshakeParser.parse(Asmx.unwrap(http.post(server.serviceUrl("HandshakeWS", method), body)))
    }

    /** With [resend] off a rejection of the credentials is thrown at once: a write must never go out twice. */
    private suspend fun <T> authenticated(resend: Boolean = true, request: suspend () -> T): T {
        ensureCalibrated()
        val seen = calibrations
        try {
            return request()
        } catch (e: ProtocolException) {
            if (!resend || e.error !is ProtocolError.CredentialsRejected) throw e
        }
        recalibrate(seen)
        return request()
    }

    private suspend fun ensureCalibrated() {
        if (clock.isCalibrated) return
        calibration.withLock { if (!clock.isCalibrated) fetchAndCalibrate() }
    }

    /** Forgets the delta and calibrates again, unless another coroutine did it after [seen]. */
    private suspend fun recalibrate(seen: Long) {
        calibration.withLock {
            if (calibrations == seen || !clock.isCalibrated) {
                clock.reset()
                fetchAndCalibrate()
            }
        }
    }

    // Callers hold [calibration].
    private suspend fun fetchAndCalibrate() {
        val body = http.post(server.serviceUrl("LoginWS", "GetTimestamp"), "{}")
        clock.calibrate(unquote(Asmx.unwrapString(body)))
        calibrations++
    }

    /**
     * `d` of GetTimestamp may be a bare string, a number or a JSON-quoted string
     * (`{"d":"\"20261218101530123\""}`): strips exactly one pair of surrounding `"`. Anything else
     * is left to [ServerClock.calibrate], which rejects it.
     */
    private fun unquote(text: String): String {
        val quoted = text.length >= 2 && text.first() == '"' && text.last() == '"'
        return if (quoted) text.substring(1, text.length - 1) else text
    }
}
