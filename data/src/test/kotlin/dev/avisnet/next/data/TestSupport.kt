package dev.avisnet.next.data

import dev.avisnet.next.protocol.AvisClient
import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.ProvinceServer
import dev.avisnet.next.protocol.ServerClock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// Test support of :data, restricted: it holds only the envelopes the tests of the data layer need and it
// grows task after task. It is a deliberate COPY of the support of :core:protocol (ApiTestEnv, FakeHttp),
// with one essential difference: the FakeHttp of the core answers without ever suspending, so under
// `runTest` every caller finishes before the next one starts and a concurrency test would pass even
// without a Mutex. Here a response can stay suspended until the test opens its [Gate]. The duplication
// is a known follow-up ("shared test fixtures" in :core:protocol); :core:protocol is not touched.
// Every value is synthetic: no real donor, no real host.

/** The server time that every [DataTestEnv] clock is calibrated to (17 digits, `yyyyMMddHHmmssSSS`). */
internal const val SERVER_TIMESTAMP = "20261218101530123"

/** A synthetic salted password (never a real one). */
internal const val TEST_SALTED = "ApenuLwaz67Lh7iC4U6XMZ8QrSvMNtG4z6Jy2BcdIO1n92fpeNFB3tz52QJmxNdxyWlXN/vwvYVn3hrxLxqv+A=="

/** A response held back until [open] is called. */
internal class Gate {
    private val opened = CompletableDeferred<Unit>()

    fun open() {
        opened.complete(Unit)
    }

    suspend fun await() {
        opened.await()
    }
}

/**
 * Records every request and answers each URL from its own FIFO queue. No real network.
 *
 * `get` and `post` are `suspend` and RECORD the request BEFORE awaiting the responder: a test can
 * see a request that is still in flight (`calls` has it, the caller has not returned).
 */
internal class FakeHttp : HttpPort {
    class Call(val method: String, val url: String, val body: String)

    private val recorded = mutableListOf<Call>()
    private val queues = mutableMapOf<String, ArrayDeque<suspend () -> String>>()

    /** Every request, in order (also the ones still waiting for their response): a snapshot. */
    val calls: List<Call> get() = recorded.toList()

    /** Answer for a URL with nothing queued; receives the URL. Without it such a URL is an error. */
    var fallback: ((String) -> String)? = null

    fun enqueue(url: String, body: String) {
        enqueue(url) { body }
    }

    /** The response is computed (and may suspend) when the request arrives. */
    fun enqueue(url: String, responder: suspend () -> String) {
        queues.getOrPut(url) { ArrayDeque() }.addLast(responder)
    }

    /** The response is [body], but it stays suspended until the returned [Gate] is opened. */
    fun enqueueGated(url: String, body: String): Gate {
        val gate = Gate()
        enqueue(url) {
            gate.await()
            body
        }
        return gate
    }

    fun enqueueFailure(url: String, error: Throwable) {
        enqueue(url) { throw error }
    }

    fun callsTo(url: String): List<Call> = recorded.filter { it.url == url }

    override suspend fun get(url: String): String = respond(Call("GET", url, ""))

    override suspend fun post(url: String, jsonBody: String): String = respond(Call("POST", url, jsonBody))

    private suspend fun respond(call: Call): String {
        recorded += call
        val responder = queues[call.url]?.removeFirstOrNull()
        if (responder != null) return responder()
        val answer = fallback ?: error("Unexpected request")
        return answer(call.url)
    }
}

/**
 * A real [AvisClient] over a [FakeHttp], with a fixed [ServerClock] (device and server both at
 * 2026-12-18T10:15:30.123 UTC), calibrated unless [calibrated] is `false` (then the first signed
 * call asks for `GetTimestamp`).
 */
internal class DataTestEnv(calibrated: Boolean = true) {
    val http = FakeHttp()
    val server = ProvinceServer("https://example.test/avis")
    val clock = ServerClock(now = { Instant.parse("2026-12-18T10:15:30.123Z") }, zone = ZoneOffset.UTC)
    val client = AvisClient(server, http, clock) { DataDefaults.LOCALE }
    val credentials = Credentials(DonorIdentity("12", "3456"), TEST_SALTED)

    init {
        if (calibrated) clock.calibrate(SERVER_TIMESTAMP)
    }

    fun serviceUrl(service: String, method: String): String = server.serviceUrl(service, method)

    /** `LoginWS.asmx/GetTimestamp`. */
    val timestampUrl: String get() = serviceUrl("LoginWS", "GetTimestamp")
}

// ---- response envelopes (the raw body the server sends: `{"d": ...}`) ----

/**
 * `LoginWS/GetTimestamp` in its two forms: the bare string (`{"d":"20261218101530123"}`) and the
 * real one seen in the field (A1 of the real verification): the value with literal quotes inside
 * the string (`{"d":"\"20261218101530123\""}`, 19 characters).
 */
internal fun timestampReply(quotedLiteral: Boolean = false): String {
    val value = if (quotedLiteral) "\"$SERVER_TIMESTAMP\"" else SERVER_TIMESTAMP
    return buildJsonObject { put("d", value) }.toString()
}

/** Dialect C success; the members of [extra] (a JSON object) are merged into the reply. */
internal fun customOk(extra: String = "{}"): String = dString(
    buildJsonObject {
        put("BaseOR", operationOk())
        put("LoginOR", operationOk())
        put("MethodOR", operationOk())
        for ((key, value) in Json.parseToJsonElement(extra).jsonObject) put(key, value)
    },
)

/** Dialect C: `LoginOR` failed, i.e. the credentials (or the timestamp) were rejected. */
internal fun customLoginRejected(error: String? = "rejected"): String = dString(
    buildJsonObject {
        put("BaseOR", operationOk())
        put("LoginOR", operationFailed(error))
    },
)

/** Dialect C: `MethodOR` failed, i.e. an application error. */
internal fun customMethodError(error: String? = "application error"): String = dString(
    buildJsonObject {
        put("BaseOR", operationOk())
        put("LoginOR", operationOk())
        put("MethodOR", operationFailed(error))
    },
)

private fun operationOk() = buildJsonObject {
    put("OperationOK", true)
    put("Error", JsonNull)
}

private fun operationFailed(error: String?) = buildJsonObject {
    put("OperationOK", false)
    put("Error", error)
}

/** `d` holding the reply as a JSON string, the usual ASMX shape. */
private fun dString(reply: JsonObject): String = buildJsonObject { put("d", reply.toString()) }.toString()

// ---- tracker and handshake (Task 5) ----

/** A device clock the test moves by hand: it never changes by itself (UTC, so no DST surprises). */
internal class MutableClock(start: Instant = Instant.parse("2026-12-19T09:00:00Z")) : Clock() {
    private var now = start

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = error("a MutableClock has a fixed zone")

    override fun instant(): Instant = now

    fun advance(by: Duration) {
        now = now.plus(by)
    }
}

/**
 * One element of `avisNetMobile.provinces` as the tracker serves it. [extra] are keys the client does not
 * read (the real tracker has some: A2 of the real verification). A null [license] leaves the key out.
 */
internal fun trackerProvince(
    id: String? = "12",
    root: String? = "https://example.test/avis",
    license: Int? = 1,
    name: String = "Avis Test",
    extra: Map<String, JsonElement> = emptyMap(),
): JsonObject = buildJsonObject {
    if (id != null) put("provinceId", id)
    put("provinceName", name)
    if (root != null) put("provinceWebServiceRoot", root)
    if (license != null) put("provinceLicenseStatus", license)
    for ((key, value) in extra) put(key, value)
}

/**
 * The tracker document (a plain JSON file, not an ASMX envelope). A null status/version leaves the key out
 * (the parser then reads status 0 and no version); [rootExtra] holds keys of the root the client ignores.
 */
internal fun trackerJson(
    trackerStatus: Int? = 1,
    trackerMessage: String? = null,
    appStatus: Int? = 1,
    appMessage: String? = null,
    minimumVersion: Int? = null,
    suggestedVersion: Int? = null,
    provinces: List<JsonObject> = listOf(trackerProvince()),
    rootExtra: Map<String, JsonElement> = emptyMap(),
): String = buildJsonObject {
    if (trackerStatus != null) put("trackerStatus", trackerStatus)
    if (trackerMessage != null) put("trackerMessage", trackerMessage)
    for ((key, value) in rootExtra) put(key, value)
    put(
        "avisNetMobile",
        buildJsonObject {
            if (appStatus != null) put("appStatus", appStatus)
            if (appMessage != null) put("appMessage", appMessage)
            if (minimumVersion != null) put("appMinimumVersion", minimumVersion)
            if (suggestedVersion != null) put("appSuggestedVersion", suggestedVersion)
            put("provinces", buildJsonArray { provinces.forEach { add(it) } })
        },
    )
}.toString()

/**
 * `HandshakeWS/Handshake`: the payload is a flat map of STRING flags (B1 of the real verification: 98 of them,
 * some thousands of characters long), `d` holds the reply as a JSON string, the usual ASMX shape.
 * [provinceStatus] null leaves the flag out.
 */
internal fun handshakeReply(provinceStatus: String? = "1", flags: Map<String, String> = emptyMap()): String {
    val payload = buildJsonObject {
        if (provinceStatus != null) put("provinceStatus", provinceStatus)
        for ((key, value) in flags) put(key, value)
    }
    return dString(
        buildJsonObject {
            put("BaseOperationReply", operationOk())
            put("OperationReply", buildJsonObject { put("GenericPayload", payload) })
        },
    )
}

/** `HandshakeWS/Handshake` whose `BaseOperationReply` failed with [error]. */
internal fun handshakeBaseError(error: String?): String = dString(
    buildJsonObject {
        put("BaseOperationReply", operationFailed(error))
        put("OperationReply", JsonNull)
    },
)

// ---- login and PIN request, dialect B (Task 6) ----

/**
 * A dialect B reply (`LoginWS`): `d` holds `{"OperationOK", "Error", "Warning"}` as a JSON string. A null [error] or
 * [warning] is sent as JSON null.
 */
internal fun simpleReply(ok: Boolean, error: String? = null, warning: String? = null): String = dString(
    buildJsonObject {
        put("OperationOK", ok)
        put("Error", error)
        put("Warning", warning)
    },
)

/** A successful login: `Warning` = `IDSezione|Numero|saltedPassword|nome|cognome|dataNascita` (synthetic). */
internal fun loginReply(warning: String = "12|3456|$TEST_SALTED|Mario|Rossi|19800131"): String = simpleReply(ok = true, warning = warning)

/**
 * The object a dialect B request carries in `jsonString`, itself a JSON STRING (double serialization): what the
 * server really receives, PIN included. The tests read it to prove that the PIN does travel (so the "it is nowhere
 * else" assertions are not vacuous).
 */
internal fun sentFields(call: FakeHttp.Call): JsonObject {
    val wrapper = Json.parseToJsonElement(call.body).jsonObject
    val inner = wrapper.getValue("jsonString").jsonPrimitive
    check(inner.isString) { "jsonString must be a JSON string" }
    return Json.parseToJsonElement(inner.content).jsonObject
}

// ---- dialect D (entities) and the rows of the read repositories (Task 7) ----

/**
 * Dialect D success (`DonatoreWS`, `DonatoreAppuntamentoWS`, ...). [resultJson] is the JSON of `Result`: `null` leaves
 * the `Result` key out (what the server does for "nothing"), the text `"null"` makes it a JSON null, `"[]"` is the
 * empty list (the real form, I5 of the real verification).
 */
internal fun entityOk(resultJson: String? = null): String = dString(
    buildJsonObject {
        put("BaseOperationReply", operationOk())
        put("LoginOperationReply", operationOk())
        put(
            "OperationReply",
            buildJsonObject {
                put("OperationReply", operationOk())
                if (resultJson != null) put("Result", Json.parseToJsonElement(resultJson))
            },
        )
    },
)

/** Dialect D: `LoginOperationReply` failed, i.e. the credentials (or the timestamp) were rejected. */
internal fun entityLoginRejected(error: String? = "rejected"): String = dString(
    buildJsonObject {
        put("BaseOperationReply", operationOk())
        put("LoginOperationReply", operationFailed(error))
    },
)

/** Dialect D: the inner `OperationReply` failed, i.e. an application error with the text of the server. */
internal fun entityApplicationError(error: String? = "application error"): String = dString(
    buildJsonObject {
        put("BaseOperationReply", operationOk())
        put("LoginOperationReply", operationOk())
        put("OperationReply", buildJsonObject { put("OperationReply", operationFailed(error)) })
    },
)

/** Dialect D: `BaseOperationReply` failed (a server error). */
internal fun entityServerError(error: String? = "server error"): String = dString(
    buildJsonObject {
        put("BaseOperationReply", operationFailed(error))
    },
)

/** The JSON array text of [rows] (a `Result`). */
internal fun resultOf(vararg rows: JsonObject): String = buildJsonArray { rows.forEach { add(it) } }.toString()

/** The inner object of a dialect D request (`LoginRequest`, `Argument`, `Locale`): what the server receives. */
internal fun sentEntity(call: FakeHttp.Call): JsonObject {
    val wrapper = Json.parseToJsonElement(call.body).jsonObject
    val inner = wrapper.getValue("requestStr").jsonPrimitive
    check(inner.isString) { "requestStr must be a JSON string" }
    return Json.parseToJsonElement(inner.content).jsonObject
}

/** The `Argument` of a dialect D request. */
internal fun sentArgument(call: FakeHttp.Call): JsonObject = sentEntity(call).getValue("Argument").jsonObject

/** One `DonatoreAppuntamento`: date `yyyyMMdd` and time `hh:mm` as the server writes them (null leaves the key out). */
internal fun appointmentRow(
    date: String? = "20261225",
    time: String? = "08:30",
    number: Int = 77,
    type: Int = 1,
    past: Boolean = false,
    place: String? = "Centro Trasfusionale",
    activity: String? = "Donazione",
): JsonObject = buildJsonObject {
    put("IDSezione", 12)
    put("Numero", number)
    put("Tipo", type)
    put("Passato", past)
    if (date != null) put("DataXCG", date)
    if (time != null) put("OraXCG", time)
    if (place != null) put("Dove", place)
    if (activity != null) put("Cosa", activity)
    put("Mobile", false)
    put("ConEsame", false)
    put("ConDonazione", false)
}

/** One `Donazione` (`DataOraXCG` has 14 digits on the real server, C10). */
internal fun donationRow(
    moment: String? = "20261001093000",
    number: Int = 902,
    point: String? = "Centro Trasfusionale",
    type: String? = "Sangue intero",
): JsonObject = buildJsonObject {
    put("IDSezione", 12)
    put("Numero", number)
    if (moment != null) put("DataOraXCG", moment)
    if (point != null) put("DisplayPuntoPrelievo", point)
    if (type != null) put("DisplayTipoDonazione", type)
}

/** One `MobileNotifica`. */
internal fun notificationRow(
    sent: String? = "20261218101530",
    title: String? = "Titolo",
    message: String? = "Messaggio",
    type: Int = 0,
): JsonObject = buildJsonObject {
    if (sent != null) put("DataOraInvioXCG", sent)
    if (title != null) put("Titolo", title)
    if (message != null) put("Messaggio", message)
    put("Tipo", type)
}

/**
 * One `Donatore`, with the few keys a Tesserino needs. [section] is `Sezione` (the description of the section that
 * issued the card; null leaves it out, which is what makes the Tesserino ask `SezioneWS`), [cardSectionId] is
 * `IDSezioneTessera` (null leaves it out). [extra] are more keys, for tests that need them.
 */
internal fun donorRow(
    section: String? = "Sezione di Prova",
    cardSectionId: Int? = 12,
    extra: Map<String, JsonElement> = emptyMap(),
): JsonObject = buildJsonObject {
    put("IDSezione", 12)
    put("Numero", 3456)
    if (cardSectionId != null) put("IDSezioneTessera", cardSectionId)
    put("CodiceSezioneTessera", "AB")
    put("NumeroTessera", "000123")
    put("StatoAssociativo", "Socio donatore")
    if (section != null) put("Sezione", section)
    put("Nome", "Mario")
    put("Cognome", "Rossi")
    put("DataNascitaXCG", "19800131")
    put("CodiceFiscale", "RSSMRA80A31H501Z")
    for ((key, value) in extra) put(key, value)
}
