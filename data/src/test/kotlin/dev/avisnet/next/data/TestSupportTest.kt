package dev.avisnet.next.data

import dev.avisnet.next.protocol.Asmx
import dev.avisnet.next.protocol.HandshakeParser
import dev.avisnet.next.protocol.ProtocolError
import dev.avisnet.next.protocol.ProtocolException
import dev.avisnet.next.protocol.Replies
import dev.avisnet.next.protocol.TrackerParser
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The test support must fail when it must: a `FakeHttp` that does not really suspend would make
 * every concurrency test of the data layer pass without a lock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestSupportTest {
    private val url = "https://example.test/avis/x"

    // ---- envelopes pass the protocol parsers ----

    @Test
    fun every_envelope_passes_the_parsers_of_the_protocol() {
        val ok = Replies.custom(Asmx.unwrap(customOk("""{"Result":[1]}""")))
        assertEquals("[1]", ok.getValue("Result").toString())
        assertTrue(Replies.custom(Asmx.unwrap(customOk())).isNotEmpty())

        val rejected = assertFailsWith<ProtocolException> { Replies.custom(Asmx.unwrap(customLoginRejected("Account bloccato"))) }
        assertEquals(ProtocolError.CredentialsRejected("Account bloccato"), rejected.error)

        val application = assertFailsWith<ProtocolException> { Replies.custom(Asmx.unwrap(customMethodError("PIN errato"))) }
        assertEquals(ProtocolError.Application("PIN errato"), application.error)

        assertEquals(SERVER_TIMESTAMP, Asmx.unwrapString(timestampReply()))
        assertEquals("\"$SERVER_TIMESTAMP\"", Asmx.unwrapString(timestampReply(quotedLiteral = true)))
    }

    @Test
    fun envelopes_are_json_objects_with_a_d_member() {
        for (body in listOf(customOk(), customLoginRejected(), customMethodError(), timestampReply(), timestampReply(true))) {
            assertTrue("d" in Json.parseToJsonElement(body).jsonObject, "no `d` in an envelope")
        }
        assertEquals(19, timestampReply(true).let { Json.parseToJsonElement(it).jsonObject.getValue("d").jsonPrimitive.content.length })
    }

    // ---- tracker, handshake and the movable clock ----

    @Test
    fun the_tracker_and_handshake_envelopes_pass_the_parsers_of_the_protocol() {
        val tracker = TrackerParser.parse(
            trackerJson(
                trackerStatus = 1,
                trackerMessage = "msg",
                appStatus = 1,
                appMessage = "app",
                minimumVersion = 1000,
                suggestedVersion = 1100,
                provinces = listOf(trackerProvince(id = "12", license = 2), trackerProvince(id = "13", root = "https://example.test/b")),
            ),
        )
        assertEquals(1, tracker.trackerStatus)
        assertEquals("msg", tracker.trackerMessage)
        assertEquals("app", tracker.appMessage)
        assertEquals(1000, tracker.appMinimumVersion)
        assertEquals(1100, tracker.appSuggestedVersion)
        assertEquals(listOf("12", "13"), tracker.provinces.map { it.id })
        assertEquals(2, tracker.provinces[0].licenseStatus)
        assertEquals("https://example.test/b", tracker.provinces[1].webServiceRoot)

        // A null leaves the key out: the parser reads its defaults.
        val bare = TrackerParser.parse(trackerJson(trackerStatus = null, appStatus = null, provinces = emptyList()))
        assertEquals(0, bare.trackerStatus)
        assertEquals(0, bare.appStatus)
        assertNull(bare.appMinimumVersion)

        val config = HandshakeParser.parse(Asmx.unwrap(handshakeReply(flags = mapOf("name" to "Avis Test"))))
        assertTrue(config.isEnabled)
        assertEquals("Avis Test", config.flag("name"))
        assertFalse(HandshakeParser.parse(Asmx.unwrap(handshakeReply(provinceStatus = null))).isEnabled)
        assertFalse(HandshakeParser.parse(Asmx.unwrap(handshakeReply(provinceStatus = "0"))).isEnabled)

        val failure = assertFailsWith<ProtocolException> { HandshakeParser.parse(Asmx.unwrap(handshakeBaseError("guasto"))) }
        assertEquals(ProtocolError.Server("guasto"), failure.error)
    }

    @Test
    fun the_login_envelopes_pass_the_dialect_B_parser_of_the_protocol() {
        val ok = Replies.simple(Asmx.unwrap(loginReply()))
        assertTrue(ok.ok)
        assertEquals("12|3456|$TEST_SALTED|Mario|Rossi|19800131", ok.warning)
        assertNull(ok.error)

        val refused = Replies.simple(Asmx.unwrap(simpleReply(ok = false, error = "PIN errato")))
        assertFalse(refused.ok)
        assertEquals("PIN errato", refused.error)
        assertNull(refused.warning)
    }

    @Test
    fun sentFields_reads_the_double_serialized_object_of_a_dialect_B_request() = runTest {
        val env = DataTestEnv()
        val method = env.serviceUrl("LoginWS", "CreaUtente")
        env.http.enqueue(method, simpleReply(ok = true))
        env.client.anonymous("LoginWS", "CreaUtente", buildJsonObject { put("Nome", "Mario") })

        val fields = sentFields(env.http.calls.single())

        assertEquals("Mario", fields.getValue("Nome").jsonPrimitive.content)
        assertEquals("it-IT", fields.getValue("Locale").jsonPrimitive.content)
        // A body that is not the wrapper with a string `jsonString` is an error, not an empty object.
        assertFailsWith<NoSuchElementException> { sentFields(FakeHttp.Call("POST", method, "{}")) }
    }

    @Test
    fun the_movable_clock_only_moves_when_told() {
        val clock = MutableClock()
        val start = clock.instant()
        assertEquals(start, clock.instant())
        clock.advance(Duration.ofMinutes(61))
        assertEquals(start.plus(Duration.ofMinutes(61)), clock.instant())
        assertEquals(clock.instant().toEpochMilli(), clock.millis())
        clock.advance(Duration.ofHours(-2))
        assertEquals(start.minus(Duration.ofMinutes(59)), clock.instant())
        assertFailsWith<IllegalStateException> { clock.withZone(java.time.ZoneId.of("Europe/Rome")) }
    }

    // ---- timestamp in both forms ----

    @Test
    fun timestamp_in_both_forms() = runTest {
        for (quoted in listOf(false, true)) {
            val env = DataTestEnv(calibrated = false)
            env.http.enqueue(env.timestampUrl, timestampReply(quotedLiteral = quoted))
            assertFalse(env.clock.isCalibrated)

            env.client.calibrateClock()

            assertTrue(env.clock.isCalibrated, "quoted=$quoted")
            // Device and server share the same instant, so the signed timestamp is the server one.
            assertEquals(SERVER_TIMESTAMP, env.clock.timestamp(), "quoted=$quoted")
            assertEquals(1, env.http.callsTo(env.timestampUrl).size)
        }
    }

    @Test
    fun a_signed_call_on_an_uncalibrated_env_asks_for_the_timestamp_first() = runTest {
        val env = DataTestEnv(calibrated = false)
        val method = env.serviceUrl("DonatoreWS", "GetX")
        env.http.enqueue(env.timestampUrl, timestampReply())
        env.http.enqueue(method, customOk())

        env.client.custom(env.credentials, "DonatoreWS", "GetX")

        assertEquals(listOf(env.timestampUrl, method), env.http.calls.map { it.url })
    }

    // ---- FakeHttp ----

    @Test
    fun answers_each_url_from_its_own_fifo_queue_and_records_the_calls() = runTest {
        val http = FakeHttp()
        http.enqueue("$url/a", "a1")
        http.enqueue("$url/a", "a2")
        http.enqueue("$url/b", "b1")

        assertEquals("a1", http.post("$url/a", "{1}"))
        assertEquals("b1", http.get("$url/b"))
        assertEquals("a2", http.post("$url/a", "{2}"))

        assertEquals(listOf("POST", "GET", "POST"), http.calls.map { it.method })
        assertEquals(listOf("{1}", "{2}"), http.callsTo("$url/a").map { it.body })
        assertEquals("", http.callsTo("$url/b").single().body)
    }

    @Test
    fun an_unexpected_request_is_an_error_unless_there_is_a_fallback() = runTest {
        val http = FakeHttp()
        assertFailsWith<IllegalStateException> { http.get(url) }
        assertEquals(1, http.calls.size, "the request is recorded even when nothing answers it")

        http.fallback = { "fallback for $it" }
        assertEquals("fallback for $url", http.get(url))
        http.enqueue(url, "queued")
        assertEquals("queued", http.get(url), "the queue wins over the fallback")
    }

    @Test
    fun enqueueFailure_throws_the_same_instance() = runTest {
        val http = FakeHttp()
        val failure = IllegalStateException("boom")
        http.enqueueFailure(url, failure)
        val thrown = assertFailsWith<IllegalStateException> { http.post(url, "{}") }
        assertTrue(failure === thrown)
    }

    @Test
    fun a_responder_can_suspend_and_is_computed_when_the_request_arrives() = runTest {
        val http = FakeHttp()
        val release = CompletableDeferred<String>()
        var computed = 0
        http.enqueue(url) {
            computed++
            release.await()
        }
        assertEquals(0, computed)
        var answer: String? = null
        val caller = launch { answer = http.get(url) }
        runCurrent()
        assertEquals(1, computed)
        assertNull(answer)
        release.complete("late")
        advanceUntilIdle()
        assertEquals("late", answer)
        assertTrue(caller.isCompleted)
    }

    @Test
    fun calls_is_a_snapshot() = runTest {
        val http = FakeHttp()
        http.fallback = { "ok" }
        http.get(url)
        val snapshot = http.calls
        http.get(url)
        assertEquals(1, snapshot.size, "a list taken earlier must not grow with later calls")
        assertEquals(2, http.calls.size)
    }

    @Test
    fun gated_response_stays_suspended_until_opened() = runTest {
        val http = FakeHttp()
        val gate = http.enqueueGated(url, "answer")
        var answer: String? = null
        val caller = launch { answer = http.post(url, "{}") }

        runCurrent()

        // The request is recorded and still in flight: this is what shows a race.
        assertEquals(1, http.calls.size)
        assertFalse(caller.isCompleted)
        assertNull(answer)

        gate.open()
        advanceUntilIdle()

        assertTrue(caller.isCompleted)
        assertEquals("answer", answer)
        assertEquals(1, http.calls.size)
    }

    @Test
    fun two_callers_on_two_gates_are_both_in_flight_together() = runTest {
        val http = FakeHttp()
        val first = http.enqueueGated(url, "one")
        val second = http.enqueueGated(url, "two")
        val answers = mutableListOf<String>()
        val a = launch { answers += http.get(url) }
        val b = launch { answers += http.get(url) }

        runCurrent()
        assertEquals(2, http.calls.size, "both requests are in flight: the fake does not serialize callers")
        assertTrue(answers.isEmpty())

        second.open()
        runCurrent()
        assertEquals(listOf("two"), answers)
        assertFalse(a.isCompleted)
        first.open()
        advanceUntilIdle()
        assertEquals(listOf("two", "one"), answers)
        assertTrue(a.isCompleted && b.isCompleted)
    }

    @Test
    fun the_gate_can_be_opened_before_the_request_arrives() = runTest {
        val http = FakeHttp()
        val gate = http.enqueueGated(url, "answer")
        gate.open()
        assertEquals("answer", http.get(url))
        assertNotEquals(0, http.calls.size)
    }

    // ---- dialect D envelopes and rows (Task 7) ----

    @Test
    fun entity_envelopes_pass_the_protocol_parser() {
        assertEquals("[1]", Replies.entity(Asmx.unwrap(entityOk("[1]"))).toString())
        assertEquals("[]", Replies.entity(Asmx.unwrap(entityOk("[]"))).toString())
        assertEquals("null", Replies.entity(Asmx.unwrap(entityOk(null))).toString(), "an absent Result reads as null")
        assertEquals("null", Replies.entity(Asmx.unwrap(entityOk("null"))).toString())

        val rejected = assertFailsWith<ProtocolException> { Replies.entity(Asmx.unwrap(entityLoginRejected("Sessione scaduta"))) }
        assertEquals(ProtocolError.CredentialsRejected("Sessione scaduta"), rejected.error)
        val application = assertFailsWith<ProtocolException> { Replies.entity(Asmx.unwrap(entityApplicationError("Non trovato"))) }
        assertEquals(ProtocolError.Application("Non trovato"), application.error)
        val server = assertFailsWith<ProtocolException> { Replies.entity(Asmx.unwrap(entityServerError("Guasto"))) }
        assertEquals(ProtocolError.Server("Guasto"), server.error)
    }

    @Test
    fun sentEntity_reads_what_the_server_receives_and_fails_on_another_body() {
        val call = FakeHttp.Call("POST", "https://example.test/avis/x", """{"requestStr":"{\"Argument\":{\"MaxRows\":10},\"Locale\":\"it-IT\"}"}""")

        assertEquals(10, sentArgument(call).getValue("MaxRows").jsonPrimitive.content.toInt())
        assertEquals("it-IT", sentEntity(call).getValue("Locale").jsonPrimitive.content)
        assertFailsWith<NoSuchElementException> { sentEntity(FakeHttp.Call("POST", "u", "{}")) }
        assertFailsWith<IllegalStateException> { sentEntity(FakeHttp.Call("POST", "u", """{"requestStr":5}""")) }
    }

    @Test
    fun rows_have_the_shape_the_parsers_expect_and_a_null_leaves_the_key_out() {
        assertTrue("DataXCG" in appointmentRow(date = "20261225"))
        assertFalse("DataXCG" in appointmentRow(date = null))
        assertFalse("OraXCG" in appointmentRow(time = null))
        assertEquals("", appointmentRow(time = "").getValue("OraXCG").jsonPrimitive.content)
        assertFalse("Sezione" in donorRow(section = null))
        assertFalse("IDSezioneTessera" in donorRow(cardSectionId = null))
        assertFalse("DataOraXCG" in donationRow(moment = null))
        assertFalse("DataOraInvioXCG" in notificationRow(sent = null))
        assertEquals(2, Json.parseToJsonElement(resultOf(donationRow(), donationRow())).jsonArray.size)
    }
}
