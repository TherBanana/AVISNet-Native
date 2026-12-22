package dev.avisnet.next.protocol

import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// Shared test support for the API tests. Deliberately duplicates the private FakeHttp and
// assertHidesSecrets of the older tests (those are left untouched); migrating them is a follow-up.

/** Records every request and answers each URL from its own FIFO queue. No real network. */
internal class FakeHttp : HttpPort {
    class Call(val method: String, val url: String, val body: String)

    private val recorded = mutableListOf<Call>()
    private val queues = mutableMapOf<String, ArrayDeque<() -> String>>()

    /** Every request, in order. */
    val calls: List<Call> get() = recorded

    /** Answer for a URL with nothing queued; receives the URL. Without it such a URL is an error. */
    var fallback: ((String) -> String)? = null

    fun enqueue(url: String, body: String) {
        queues.getOrPut(url) { ArrayDeque() }.addLast { body }
    }

    fun enqueueFailure(url: String, error: Throwable) {
        queues.getOrPut(url) { ArrayDeque() }.addLast { throw error }
    }

    fun callsTo(url: String): List<Call> = recorded.filter { it.url == url }

    override suspend fun get(url: String): String = respond(Call("GET", url, ""))

    override suspend fun post(url: String, jsonBody: String): String = respond(Call("POST", url, jsonBody))

    private fun respond(call: Call): String {
        recorded += call
        queues[call.url]?.removeFirstOrNull()?.let { return it() }
        val answer = fallback ?: error("Unexpected request")
        return answer(call.url)
    }
}

/**
 * A real [AvisClient] over a [FakeHttp], with a fixed [ServerClock] (device and server both at
 * 2026-12-18T10:15:30.123 UTC) that is already calibrated unless [calibrated] is `false`, so the
 * first signed call does not ask for `GetTimestamp`.
 */
internal class ApiTestEnv(locale: String = "it-IT", calibrated: Boolean = true) {
    val http = FakeHttp()
    val server = ProvinceServer("https://example.test/avis")
    val clock = ServerClock(now = { Instant.parse("2026-12-18T10:15:30.123Z") }, zone = ZoneOffset.UTC)
    var locale: String = locale
    val client = AvisClient(server, http, clock) { this.locale }
    val credentials = Credentials(DonorIdentity("12", "3456"), SALTED)

    init {
        if (calibrated) clock.calibrate(SERVER_TIMESTAMP)
    }

    // ---- queued replies ----

    /** Dialect C success; the members of [extra] (a JSON object) are merged into the reply. */
    fun enqueueCustom(service: String, method: String, extra: String = "{}") {
        val reply = buildJsonObject {
            put("BaseOR", ok())
            put("LoginOR", ok())
            put("MethodOR", ok())
            for ((key, value) in Json.parseToJsonElement(extra).jsonObject) put(key, value)
        }
        http.enqueue(server.serviceUrl(service, method), dString(reply))
    }

    /** Dialect C: `MethodOR.OperationOK` is false. */
    fun enqueueCustomMethodError(service: String, method: String, error: String?) {
        val reply = buildJsonObject {
            put("BaseOR", ok())
            put("LoginOR", ok())
            put("MethodOR", failed(error))
        }
        http.enqueue(server.serviceUrl(service, method), dString(reply))
    }

    /** Dialect C: the credentials were rejected (`LoginOR` failed). */
    fun enqueueCustomLoginRejected(service: String, method: String) {
        val reply = buildJsonObject {
            put("BaseOR", ok())
            put("LoginOR", failed("rejected"))
        }
        http.enqueue(server.serviceUrl(service, method), dString(reply))
    }

    /**
     * Dialect D success. [resultJson] is the JSON of `Result`: `null` leaves the `Result` key
     * absent, the text `"null"` makes it a JSON `null`.
     */
    fun enqueueEntity(entity: String, operation: String, resultJson: String?) {
        val reply = entityReply(
            buildJsonObject {
                put("OperationReply", ok())
                if (resultJson != null) put("Result", Json.parseToJsonElement(resultJson))
            },
        )
        http.enqueue(server.entityUrl(entity, operation), dString(reply))
    }

    /** Dialect D: the inner `OperationReply` has `OperationOK` false. */
    fun enqueueEntityError(entity: String, operation: String, error: String?) {
        val reply = entityReply(buildJsonObject { put("OperationReply", failed(error)) })
        http.enqueue(server.entityUrl(entity, operation), dString(reply))
    }

    /** Dialect B reply. */
    fun enqueueAnonymous(
        service: String,
        method: String,
        ok: Boolean = true,
        error: String? = null,
        warning: String? = null,
    ) {
        val reply = buildJsonObject {
            put("OperationOK", ok)
            put("Error", error)
            put("Warning", warning)
        }
        http.enqueue(server.serviceUrl(service, method), dString(reply))
    }

    /** `LoginWS/GetTimestamp` answering the fixed server time, for the retry sequences. */
    fun enqueueTimestamp() {
        http.enqueue(server.serviceUrl("LoginWS", "GetTimestamp"), buildJsonObject { put("d", SERVER_TIMESTAMP) }.toString())
    }

    // ---- sent requests ----

    /** Inner object of the dialect C request to `service/method`; [index] null requires exactly one. */
    fun sentCustom(service: String, method: String, index: Int? = null): JsonObject =
        Json.parseToJsonElement(sentCustomText(service, method, index)).jsonObject

    /** Raw inner JSON of the dialect C request (to count the occurrences of a key). */
    fun sentCustomText(service: String, method: String, index: Int? = null): String =
        innerText(pick(server.serviceUrl(service, method), index), "jsonString")

    /** Inner object of the dialect D request (`LoginRequest`, `Argument`, `Locale`). */
    fun sentEntity(entity: String, operation: String, index: Int? = null): JsonObject =
        Json.parseToJsonElement(innerText(pick(server.entityUrl(entity, operation), index), "requestStr")).jsonObject

    /** Inner object of the dialect B request. */
    fun sentAnonymous(service: String, method: String, index: Int? = null): JsonObject =
        Json.parseToJsonElement(innerText(pick(server.serviceUrl(service, method), index), "jsonString")).jsonObject

    private fun pick(url: String, index: Int?): FakeHttp.Call {
        val calls = http.callsTo(url)
        if (index == null) {
            assertEquals(1, calls.size, "expected exactly one request to $url")
            return calls.single()
        }
        assertTrue(index in calls.indices, "no request #$index to $url (${calls.size} sent)")
        return calls[index]
    }

    private fun innerText(call: FakeHttp.Call, field: String): String {
        val value = Json.parseToJsonElement(call.body).jsonObject.getValue(field).jsonPrimitive
        assertTrue(value.isString, "$field must be a JSON string")
        return value.content
    }

    private fun ok() = buildJsonObject {
        put("OperationOK", true)
        put("Error", JsonNull)
    }

    private fun failed(error: String?) = buildJsonObject {
        put("OperationOK", false)
        put("Error", error)
    }

    private fun entityReply(operation: JsonObject) = buildJsonObject {
        put("BaseOperationReply", ok())
        put("LoginOperationReply", ok())
        put("OperationReply", operation)
    }

    /** `d` holding the reply as a JSON string, the usual ASMX shape. */
    private fun dString(reply: JsonObject): String = buildJsonObject { put("d", reply.toString()) }.toString()

    private companion object {
        const val SERVER_TIMESTAMP = "20261218101530123"
        const val SALTED = "ApenuLwaz67Lh7iC4U6XMZ8QrSvMNtG4z6Jy2BcdIO1n92fpeNFB3tz52QJmxNdxyWlXN/vwvYVn3hrxLxqv+A=="
    }
}

/** Asserts that none of [secrets] appears in the `message` or `toString()` of [error] and its causes. */
internal fun assertNoLeak(error: Throwable, secrets: List<String>) {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth++ < 10) {
        val texts = listOf(current.message.orEmpty(), current.toString())
        for (secret in secrets) {
            for (text in texts) {
                assertFalse(secret in text, "'$secret' leaked in ${current::class.simpleName}: $text")
            }
        }
        current = current.cause
    }
}
