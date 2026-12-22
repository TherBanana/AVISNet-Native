package dev.avisnet.next.protocol

import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// runCurrent() (experimental API) lets the started coroutines run up to their suspension points.
@OptIn(ExperimentalCoroutinesApi::class)
class AvisClientTest {
    /** Records `(method, url, body)` and answers each URL from its own FIFO queue. No real network. */
    private class FakeHttp : HttpPort {
        data class Call(val method: String, val url: String, val body: String?)

        val calls = mutableListOf<Call>()
        private val queues = mutableMapOf<String, ArrayDeque<suspend () -> String>>()

        fun enqueue(url: String, responder: suspend () -> String) {
            queues.getOrPut(url) { ArrayDeque() }.addLast(responder)
        }

        fun enqueue(url: String, body: String) = enqueue(url) { body }

        fun enqueueFailure(url: String, error: Throwable) = enqueue(url) { throw error }

        fun callsTo(url: String): List<Call> = calls.filter { it.url == url }

        override suspend fun get(url: String): String = respond(Call("GET", url, null))

        override suspend fun post(url: String, jsonBody: String): String = respond(Call("POST", url, jsonBody))

        private suspend fun respond(call: Call): String {
            calls += call
            val responder = queues[call.url]?.removeFirstOrNull()
                ?: error("Unexpected request: ${call.method} ${call.url}")
            return responder()
        }
    }

    private val salted =
        "ApenuLwaz67Lh7iC4U6XMZ8QrSvMNtG4z6Jy2BcdIO1n92fpeNFB3tz52QJmxNdxyWlXN/vwvYVn3hrxLxqv+A=="
    private val credentials = Credentials(DonorIdentity("12", "3456"), salted)

    // Device clock fixed at 10:15:30.123 UTC; a server timestamp equal to it means delta 0.
    private val clock = ServerClock(now = { Instant.parse("2026-12-18T10:15:30.123Z") }, zone = ZoneOffset.UTC)
    private val signer = RequestSigner(clock)
    private val http = FakeHttp()
    private val server = ProvinceServer("https://example.test/avis")
    private var locale = "it-IT"
    private val client = AvisClient(server, http, clock) { locale }

    private val timestampUrl = server.serviceUrl("LoginWS", "GetTimestamp")
    private val methodUrl = server.serviceUrl("DonatoreWS", "GetData")
    private val entityUrl = server.entityUrl("Donatore", "GetEntities")

    private val serverNow = "20261218101530123"

    private fun timestampReply(timestamp: String = serverNow) = """{"d":"$timestamp"}"""

    private fun ok(): JsonObject = buildJsonObject {
        put("OperationOK", true)
        put("Error", JsonNull)
    }

    private fun fail(error: String): JsonObject = buildJsonObject {
        put("OperationOK", false)
        put("Error", error)
    }

    /** `d` holding the reply as a JSON string, the usual ASMX shape for dialects B and C. */
    private fun dString(reply: JsonElement): String = buildJsonObject { put("d", reply.toString()) }.toString()

    private fun customReply(
        base: JsonObject = ok(),
        login: JsonObject = ok(),
        method: JsonObject = ok(),
    ): String = dString(
        buildJsonObject {
            put("BaseOR", base)
            put("LoginOR", login)
            put("MethodOR", method)
            put("Value", 42)
        },
    )

    private fun entityReply(
        base: JsonObject = ok(),
        login: JsonObject = ok(),
        operation: JsonObject = ok(),
        asString: Boolean = true,
    ): String {
        val reply = buildJsonObject {
            put("BaseOperationReply", base)
            put("LoginOperationReply", login)
            put(
                "OperationReply",
                buildJsonObject {
                    put("OperationReply", operation)
                    put("Result", JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))))
                },
            )
        }
        return if (asString) dString(reply) else buildJsonObject { put("d", reply) }.toString()
    }

    private fun inner(body: String?, field: String = "jsonString"): JsonObject {
        val value = Json.parseToJsonElement(checkNotNull(body)).jsonObject.getValue(field).jsonPrimitive
        assertTrue(value.isString, "$field must be a JSON string")
        return Json.parseToJsonElement(value.content).jsonObject
    }

    private suspend fun callCustom(args: JsonObject = JsonObject(emptyMap())) =
        client.custom(credentials, "DonatoreWS", "GetData", args)

    @Test
    fun first_authenticated_call_calibrates_clock_once() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply())
        http.enqueue(methodUrl, customReply())

        assertFalse(clock.isCalibrated)
        callCustom()

        assertEquals(listOf(timestampUrl, methodUrl), http.calls.map { it.url })
        assertTrue(clock.isCalibrated)

        callCustom()

        assertEquals(listOf(timestampUrl, methodUrl, methodUrl), http.calls.map { it.url })
    }

    @Test
    fun custom_returns_object_on_success() = runTest {
        val args = buildJsonObject { put("Anno", 2026) }
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply())

        val result = callCustom(args)

        assertEquals(42, result.getValue("Value").jsonPrimitive.int)
        val call = http.callsTo(methodUrl).single()
        assertEquals("POST", call.method)
        assertEquals(signer.custom(credentials, "it-IT", args), call.body)
    }

    @Test
    fun entity_returns_result() = runTest {
        val argument = buildJsonObject { put("MaxRows", 10) }
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(entityUrl, entityReply())

        val result = client.entity(credentials, "Donatore", "GetEntities", argument)

        assertEquals(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))), result)
        assertEquals(listOf(timestampUrl, entityUrl), http.calls.map { it.url })
        val call = http.callsTo(entityUrl).single()
        assertEquals("POST", call.method)
        assertEquals(signer.entity(credentials, "it-IT", argument), call.body)
    }

    @Test
    fun credentials_rejected_retries_once_after_recalibration() = runTest {
        http.enqueue(timestampUrl, timestampReply("20261218101530123"))
        http.enqueue(methodUrl, customReply(login = fail("Timestamp scaduta")))
        http.enqueue(timestampUrl, timestampReply("20261218101535123")) // server is 5 s ahead now
        http.enqueue(methodUrl, customReply())

        val result = callCustom()

        assertEquals(42, result.getValue("Value").jsonPrimitive.int)
        assertEquals(listOf(timestampUrl, methodUrl, timestampUrl, methodUrl), http.calls.map { it.url })
        val first = inner(http.calls[1].body)
        val second = inner(http.calls[3].body)
        assertEquals(first.keys.toList(), second.keys.toList()) // same signed format
        assertEquals("20261218101530123", first.getValue("Timestamp").jsonPrimitive.content)
        assertEquals("20261218101535123", second.getValue("Timestamp").jsonPrimitive.content)
        assertEquals(
            PinSigner.sign(salted, "20261218101535123"),
            second.getValue("PIN").jsonPrimitive.content,
        )
        assertTrue(clock.isCalibrated)
    }

    @Test
    fun entity_credentials_rejected_retries_once_after_recalibration() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(entityUrl, entityReply(login = fail("Password o username errati"), asString = false))
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(entityUrl, entityReply())

        val result = client.entity(credentials, "Donatore", "GetEntities")

        assertEquals(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))), result)
        assertEquals(listOf(timestampUrl, entityUrl, timestampUrl, entityUrl), http.calls.map { it.url })
    }

    @Test
    fun credentials_rejected_twice_throws_without_third_attempt() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply(login = fail("Timestamp scaduta")))
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply(login = fail("Password o username errati")))

        val error = assertFailsWith<ProtocolException> { callCustom() }

        assertEquals(ProtocolError.CredentialsRejected("Password o username errati"), error.error)
        assertEquals(2, http.callsTo(methodUrl).size)
        assertEquals(2, http.callsTo(timestampUrl).size)
        assertEquals(4, http.calls.size)
    }

    @Test
    fun server_and_application_errors_are_not_retried() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply(base = fail("server down")))
        http.enqueue(methodUrl, customReply(method = fail("no slot")))
        http.enqueue(methodUrl, dString(buildJsonObject { put("Value", 1) })) // no BaseOR/LoginOR/MethodOR
        http.enqueue(entityUrl, entityReply(operation = fail("denied")))

        val server = assertFailsWith<ProtocolException> { callCustom() }
        val application = assertFailsWith<ProtocolException> { callCustom() }
        val malformed = assertFailsWith<ProtocolException> { callCustom() }
        val entityApplication = assertFailsWith<ProtocolException> {
            client.entity(credentials, "Donatore", "GetEntities")
        }

        assertEquals(ProtocolError.Server("server down"), server.error)
        assertEquals(ProtocolError.Application("no slot"), application.error)
        assertTrue(malformed.error is ProtocolError.Malformed)
        assertEquals(ProtocolError.Application("denied"), entityApplication.error)
        assertEquals(3, http.callsTo(methodUrl).size)
        assertEquals(1, http.callsTo(entityUrl).size)
        assertEquals(1, http.callsTo(timestampUrl).size) // never recalibrated
    }

    @Test
    fun malformed_response_is_not_retried() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, "<html>gateway error</html>")

        assertFailsWith<MalformedResponseException> { callCustom() }

        assertEquals(1, http.callsTo(methodUrl).size)
        assertEquals(1, http.callsTo(timestampUrl).size)
    }

    @Test
    fun transport_error_propagates_untouched() = runTest {
        val failure = TransportException(503, "HTTP 503")
        http.enqueue(timestampUrl, timestampReply())
        http.enqueueFailure(methodUrl, failure)

        val thrown = assertFailsWith<TransportException> { callCustom() }

        assertSame(failure, thrown)
        assertEquals(1, http.callsTo(methodUrl).size)
        assertEquals(1, http.callsTo(timestampUrl).size)
    }

    @Test
    fun transport_error_during_calibration_propagates_and_next_call_calibrates_again() = runTest {
        val failure = TransportException(null, "timeout")
        http.enqueueFailure(timestampUrl, failure)
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply())

        assertSame(failure, assertFailsWith<TransportException> { callCustom() })
        assertFalse(clock.isCalibrated)
        assertTrue(http.callsTo(methodUrl).isEmpty())

        callCustom()

        assertEquals(2, http.callsTo(timestampUrl).size)
    }

    @Test
    fun anonymous_returns_SimpleReply_and_does_not_calibrate() = runTest {
        val args = buildJsonObject { put("Mail", "donor@example.test") }
        val anonymousUrl = server.serviceUrl("LoginWS", "CreaUtente")
        http.enqueue(
            anonymousUrl,
            dString(
                buildJsonObject {
                    put("OperationOK", true)
                    put("Error", JsonNull)
                    put("Warning", "w")
                },
            ),
        )

        val reply = client.anonymous("LoginWS", "CreaUtente", args)

        assertEquals(SimpleReply(ok = true, error = null, warning = "w"), reply)
        assertFalse(clock.isCalibrated)
        val call = http.calls.single()
        assertEquals(anonymousUrl, call.url)
        assertEquals("POST", call.method)
        assertEquals(signer.anonymous("it-IT", args), call.body)
    }

    @Test
    fun calibrate_accepts_bare_string_timestamp() = runTest {
        http.enqueue(timestampUrl, timestampReply("20261218101535123")) // server is 5 s ahead

        client.calibrateClock()

        val call = http.calls.single()
        assertEquals("POST", call.method)
        assertEquals("https://example.test/avis/Server/WebServices/LoginWS.asmx/GetTimestamp", call.url)
        assertEquals("{}", call.body)
        assertTrue(clock.isCalibrated)
        assertEquals("20261218101535123", clock.timestamp())
    }

    @Test
    fun calibrate_accepts_numeric_timestamp() = runTest {
        http.enqueue(timestampUrl, """{"d":20261218101535123}""") // server is 5 s ahead

        client.calibrateClock()

        assertEquals("20261218101535123", clock.timestamp())
    }

    @Test
    fun calibrate_accepts_json_quoted_string_timestamp() = runTest {
        // Some servers return the timestamp as a JSON-quoted string inside `d`.
        http.enqueue(timestampUrl, """{"d":"\"20261218101535123\""}""") // server is 5 s ahead

        client.calibrateClock()

        assertTrue(clock.isCalibrated)
        assertEquals("20261218101535123", clock.timestamp())
    }

    @Test
    fun unbalanced_or_doubled_quotes_in_timestamp_are_still_invalid() = runTest {
        val replies = listOf(
            """{"d":"\"x"}""",
            """{"d":"\"20261218101535123"}""",
            """{"d":"\"\"20261218101535123\"\""}""",
        )
        for (reply in replies) {
            http.enqueue(timestampUrl, reply)

            assertFailsWith<InvalidServerTimestampException>(reply) { client.calibrateClock() }

            assertFalse(clock.isCalibrated, reply)
        }
    }

    @Test
    fun malformed_timestamp_response_throws() = runTest {
        http.enqueue(timestampUrl, timestampReply("not-a-timestamp"))

        assertFailsWith<InvalidServerTimestampException> { callCustom() }

        assertEquals(1, http.calls.size) // no retry, and the method is never called
        assertFalse(clock.isCalibrated)
    }

    @Test
    fun invalid_timestamp_during_retry_calibration_propagates_without_third_attempt() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply(login = fail("Timestamp scaduta")))
        http.enqueue(timestampUrl, timestampReply("20261399999999999"))

        assertFailsWith<InvalidServerTimestampException> { callCustom() }

        assertEquals(listOf(timestampUrl, methodUrl, timestampUrl), http.calls.map { it.url })
        // The failed recalibration left the clock reset: the next call must fetch the time again.
        assertFalse(clock.isCalibrated)

        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply())
        callCustom()

        assertEquals(3, http.callsTo(timestampUrl).size)
        assertEquals(2, http.callsTo(methodUrl).size)
        assertTrue(clock.isCalibrated)
    }

    @Test
    fun concurrent_first_calls_calibrate_once() = runTest {
        val gate = CompletableDeferred<Unit>()
        http.enqueue(timestampUrl) {
            gate.await()
            timestampReply()
        }
        http.enqueue(methodUrl, customReply())
        http.enqueue(methodUrl, customReply())

        val first = async { callCustom() }
        val second = async { callCustom() }
        runCurrent()

        // Both callers are in flight while GetTimestamp is held open: without the mutex the second
        // one would already have issued its own GetTimestamp.
        assertTrue(first.isActive && second.isActive)
        assertEquals(1, http.callsTo(timestampUrl).size)
        assertTrue(http.callsTo(methodUrl).isEmpty())

        gate.complete(Unit)
        awaitAll(first, second)

        assertEquals(1, http.callsTo(timestampUrl).size)
        assertEquals(2, http.callsTo(methodUrl).size)
    }

    @Test
    fun concurrent_rejections_recalibrate_once() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        client.calibrateClock()

        val gate = CompletableDeferred<Unit>()
        repeat(2) {
            http.enqueue(methodUrl) {
                gate.await()
                customReply(login = fail("Timestamp scaduta"))
            }
        }
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply())
        http.enqueue(methodUrl, customReply())

        val first = async { callCustom() }
        val second = async { callCustom() }
        runCurrent()
        assertEquals(2, http.callsTo(methodUrl).size) // both sent their first attempt

        gate.complete(Unit)
        awaitAll(first, second)

        // The second caller finds the clock already recalibrated by the first and just retries.
        assertEquals(2, http.callsTo(timestampUrl).size)
        assertEquals(4, http.callsTo(methodUrl).size)
    }

    @Test
    fun rejection_arriving_during_recalibration_does_not_refetch_the_timestamp() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        client.calibrateClock()

        val rejectionGate = CompletableDeferred<Unit>()
        repeat(2) {
            http.enqueue(methodUrl) {
                rejectionGate.await()
                customReply(login = fail("Timestamp scaduta"))
            }
        }
        // The recalibration GetTimestamp is held open, so the second caller's rejection arrives
        // while the first caller is still refetching.
        val refetchGate = CompletableDeferred<Unit>()
        http.enqueue(timestampUrl) {
            refetchGate.await()
            timestampReply()
        }
        http.enqueue(timestampUrl, timestampReply()) // spare: only used if recalibration is not serialized
        http.enqueue(methodUrl, customReply())
        http.enqueue(methodUrl, customReply())

        val first = async { callCustom() }
        val second = async { callCustom() }
        runCurrent()
        assertEquals(2, http.callsTo(methodUrl).size) // both sent their first attempt

        rejectionGate.complete(Unit)
        runCurrent()

        // Both were rejected; one is refetching the time (clock reset) and the other must wait for it.
        assertEquals(2, http.callsTo(timestampUrl).size, "second caller must not start its own GetTimestamp")
        assertEquals(2, http.callsTo(methodUrl).size)
        assertFalse(clock.isCalibrated)
        assertTrue(first.isActive && second.isActive)

        refetchGate.complete(Unit)
        awaitAll(first, second)

        assertEquals(2, http.callsTo(timestampUrl).size)
        assertEquals(4, http.callsTo(methodUrl).size)
        assertTrue(clock.isCalibrated)
    }

    @Test
    fun uses_current_locale_per_request() = runTest {
        http.enqueue(timestampUrl, timestampReply())
        http.enqueue(methodUrl, customReply())
        http.enqueue(methodUrl, customReply())

        locale = "it-IT"
        callCustom()
        locale = "de-DE"
        callCustom()

        val locales = http.callsTo(methodUrl).map { inner(it.body).getValue("Locale").jsonPrimitive.content }
        assertEquals(listOf("it-IT", "de-DE"), locales)
    }

    // --- tracker and handshake ---

    private fun handshakeReply(payload: String = """{"provinceStatus":"1","provinceAllowsSMS":"0"}""") = dString(
        Json.parseToJsonElement(
            """{"BaseOperationReply":{"OperationOK":true,"Error":null},"OperationReply":{"GenericPayload":$payload}}""",
        ),
    )

    @Test
    fun fetchTracker_uses_GET() = runTest {
        val trackerUrl = "https://example.test/tracker/Mobile.json"
        http.enqueue(
            trackerUrl,
            """{"trackerStatus":1,"avisNetMobile":{"appStatus":1,"provinces":[{"provinceId":"XX","provinceWebServiceRoot":"https://example.test/avis/"}]}}""",
        )

        val info = client.fetchTracker(trackerUrl)

        assertEquals(listOf(FakeHttp.Call("GET", trackerUrl, null)), http.calls)
        assertEquals("XX", info.provinces.single().id)
        assertTrue(info.isRoutingAvailable && info.isAppEnabled)
    }

    @Test
    fun handshake_without_language_posts_empty_object_to_Handshake() = runTest {
        val url = server.serviceUrl("HandshakeWS", "Handshake")
        http.enqueue(url, handshakeReply())

        val config = client.handshake()

        assertEquals(listOf(FakeHttp.Call("POST", url, "{}")), http.calls) // no calibration, no signature
        assertTrue(config.isEnabled)
        assertEquals("0", config.flag("provinceAllowsSMS"))
    }

    @Test
    fun handshake_with_language_posts_Language_to_HandshakeLocalized() = runTest {
        val url = server.serviceUrl("HandshakeWS", "HandshakeLocalized")
        http.enqueue(url, handshakeReply())

        client.handshake("de-DE")

        val call = http.calls.single()
        assertEquals(url, call.url)
        assertEquals("""{"Language":"de-DE"}""", call.body)
    }

    @Test
    fun handshake_failure_is_not_retried() = runTest {
        val url = server.serviceUrl("HandshakeWS", "Handshake")
        http.enqueue(
            url,
            dString(Json.parseToJsonElement("""{"BaseOperationReply":{"OperationOK":false,"Error":"down"}}""")),
        )

        val e = assertFailsWith<ProtocolException> { client.handshake() }

        assertEquals(ProtocolError.Server("down"), e.error)
        assertEquals(1, http.calls.size)
    }
}
