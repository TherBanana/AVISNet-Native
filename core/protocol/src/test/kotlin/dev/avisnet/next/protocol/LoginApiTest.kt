package dev.avisnet.next.protocol

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class LoginApiTest {
    /** Records `(url, body)` and answers each URL from its own FIFO queue. No real network. */
    private class FakeHttp : HttpPort {
        data class Call(val url: String, val body: String?)

        val calls = mutableListOf<Call>()
        private val queues = mutableMapOf<String, ArrayDeque<() -> String>>()

        fun enqueue(url: String, body: String) {
            queues.getOrPut(url) { ArrayDeque() }.addLast { body }
        }

        fun enqueueFailure(url: String, error: Throwable) {
            queues.getOrPut(url) { ArrayDeque() }.addLast { throw error }
        }

        override suspend fun get(url: String): String = respond(Call(url, null))

        override suspend fun post(url: String, jsonBody: String): String = respond(Call(url, jsonBody))

        private fun respond(call: Call): String {
            calls += call
            val responder = queues[call.url]?.removeFirstOrNull() ?: error("Unexpected request: ${call.url}")
            return responder()
        }
    }

    // Distinctive fake secrets: none of them may appear in a toString() or in a thrown exception.
    private val pin = "FAKE-PIN-0000"
    private val salted = "FAKE-SALTED-XYZ"
    private val firstName = "FakeNome"
    private val lastName = "FakeCognome"
    private val phoneNumber = "3331234567"
    private val emailAddress = "m@x.it"
    private val birthDate = LocalDate.of(1980, 1, 31)
    private val secrets = listOf(pin, salted, firstName, lastName, phoneNumber, emailAddress, "19800131", "12|3456")

    private val clock = ServerClock(now = { Instant.parse("2026-12-18T10:15:30.123Z") }, zone = ZoneOffset.UTC)
    private val http = FakeHttp()
    private val server = ProvinceServer("https://example.test/avis")
    private val api = LoginApi(AvisClient(server, http, clock) { "it-IT" })

    private val person = PersonalData(firstName, lastName, birthDate)
    private val phone = Contact.Phone(phoneNumber)
    private val email = Contact.Email(emailAddress)

    private val createUrl = server.serviceUrl("LoginWS", "CreaUtente")
    private val loginUrl = server.serviceUrl("LoginWS", "AvisNetMobileLogin")
    private val shortLoginUrl = server.serviceUrl("LoginWS", "AvisNetMobileShortLogin")
    private val timestampUrl = server.serviceUrl("LoginWS", "GetTimestamp")

    /** `d` holding the reply as a JSON string, the usual ASMX shape of dialect B. */
    private fun reply(ok: Boolean, error: String? = null, warning: String? = null): String {
        val inner = buildJsonObject {
            put("OperationOK", ok)
            put("Error", error)
            put("Warning", warning)
        }
        return buildJsonObject { put("d", inner.toString()) }.toString()
    }

    private fun okReply(warning: String?) = reply(ok = true, warning = warning)

    /** The inner object of a dialect B body, whose `jsonString` must be a JSON string (double serialization). */
    private fun inner(body: String?): JsonObject {
        val value = Json.parseToJsonElement(checkNotNull(body)).jsonObject.getValue("jsonString").jsonPrimitive
        assertTrue(value.isString, "jsonString must be a JSON string")
        return Json.parseToJsonElement(value.content).jsonObject
    }

    /** The inner object of the single request sent to [url]. */
    private fun sent(url: String): JsonObject {
        val calls = http.calls.filter { it.url == url }
        assertEquals(1, calls.size, "expected exactly one request to $url")
        return inner(calls.single().body)
    }

    private fun expected(build: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(build)

    /** Asserts that no fake secret appears in the message or `toString()` of [error] and its causes. */
    private fun assertHidesSecrets(error: Throwable) {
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

    private suspend fun shortLoginFailure(): Throwable =
        assertFailsWith<Exception> { api.shortLogin(phone, pin) }

    // ---- requestPin (CreaUtente) ----

    @Test
    fun requestPin_sends_empty_string_for_unused_contact() = runTest {
        http.enqueue(createUrl, okReply("12|3456"))
        http.enqueue(createUrl, okReply("12|3456"))

        api.requestPin(person, phone)
        api.requestPin(person, email)

        val (byPhone, byEmail) = http.calls.map { inner(it.body) }
        assertEquals(
            expected {
                put("Nome", firstName)
                put("Cognome", lastName)
                put("DataNascita", "19800131")
                put("Cellulare", phoneNumber)
                put("Mail", "")
                put("Locale", "it-IT")
            },
            byPhone,
        )
        assertEquals(
            expected {
                put("Nome", firstName)
                put("Cognome", lastName)
                put("DataNascita", "19800131")
                put("Cellulare", "")
                put("Mail", emailAddress)
                put("Locale", "it-IT")
            },
            byEmail,
        )
    }

    @Test
    fun requestPin_ok_returns_unit_and_ignores_warning() = runTest {
        http.enqueue(createUrl, okReply("12|3456"))

        val result: Unit = api.requestPin(person, phone)

        assertEquals(Unit, result)
        assertEquals(listOf(createUrl), http.calls.map { it.url })
    }

    @Test
    fun requestPin_failure_throws_Application_with_error() = runTest {
        http.enqueue(createUrl, reply(ok = false, error = "Dati non corrispondenti"))

        val e = assertFailsWith<ProtocolException> { api.requestPin(person, phone) }

        assertEquals(ProtocolError.Application("Dati non corrispondenti"), e.error)
        assertEquals("Dati non corrispondenti", e.message)
        assertHidesSecrets(e)
    }

    @Test
    fun requestPin_failure_without_error_uses_the_warning_text() = runTest {
        // On a failed CreaUtente the legacy client shows Warning as an alert (docs 10-v1 sec. 3.1).
        http.enqueue(createUrl, reply(ok = false, warning = "Troppe richieste, riprova piu' tardi"))

        val e = assertFailsWith<ProtocolException> { api.requestPin(person, phone) }

        assertEquals(ProtocolError.Application("Troppe richieste, riprova piu' tardi"), e.error)
    }

    @Test
    fun requestPin_failure_without_any_text_still_throws_Application() = runTest {
        http.enqueue(createUrl, reply(ok = false))

        val e = assertFailsWith<ProtocolException> { api.requestPin(person, phone) }

        assertIs<ProtocolError.Application>(e.error)
        assertNull(e.error.message)
        assertNotNull(e.message) // fixed fallback, never empty
        assertHidesSecrets(e)
    }

    // ---- login requests ----

    @Test
    fun shortLogin_request_shape() = runTest {
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted"))
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted"))

        api.shortLogin(phone, pin)
        api.shortLogin(email, pin)

        val (byPhone, byEmail) = http.calls.map { inner(it.body) }
        assertEquals(
            expected {
                put("Cellulare", phoneNumber)
                put("Mail", JsonNull)
                put("ReturnSalted", true)
                put("ParamSalted", false)
                put("PIN", pin)
                put("Timestamp", "00000000")
                put("Locale", "it-IT")
            },
            byPhone,
        )
        assertEquals(
            expected {
                put("Cellulare", JsonNull)
                put("Mail", emailAddress)
                put("ReturnSalted", true)
                put("ParamSalted", false)
                put("PIN", pin)
                put("Timestamp", "00000000")
                put("Locale", "it-IT")
            },
            byEmail,
        )
    }

    @Test
    fun login_request_includes_personal_data_and_date_as_yyyyMMdd() = runTest {
        http.enqueue(loginUrl, okReply("12|3456|$salted"))

        api.login(person, phone, pin)

        assertEquals(
            expected {
                put("Nome", firstName)
                put("Cognome", lastName)
                put("Cellulare", phoneNumber)
                put("Mail", JsonNull)
                put("DataNascita", "19800131")
                put("ReturnSalted", true)
                put("ParamSalted", false)
                put("PIN", pin)
                put("Timestamp", "00000000")
                put("Locale", "it-IT")
            },
            sent(loginUrl),
        )
    }

    @Test
    fun login_with_email_sends_null_cellulare() = runTest {
        http.enqueue(loginUrl, okReply("12|3456|$salted"))

        api.login(person, email, pin)

        val request = sent(loginUrl)
        assertEquals(JsonNull, request["Cellulare"])
        assertEquals(emailAddress, request.getValue("Mail").jsonPrimitive.content)
    }

    @Test
    fun login_does_not_calibrate_clock() = runTest {
        http.enqueue(loginUrl, okReply("12|3456|$salted"))
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted"))
        http.enqueue(createUrl, okReply("12|3456"))

        api.requestPin(person, phone)
        api.login(person, phone, pin)
        api.shortLogin(phone, pin)

        assertTrue(http.calls.none { it.url == timestampUrl })
        assertEquals(3, http.calls.size)
        assertFalse(clock.isCalibrated)
    }

    // ---- login replies ----

    @Test
    fun shortLogin_parses_identity_salted_and_profile() = runTest {
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted|$firstName|$lastName|19800131"))

        val result = api.shortLogin(phone, pin)

        assertEquals(DonorIdentity("12", "3456"), result.credentials.identity)
        assertEquals("12|3456", result.credentials.identity.userName)
        assertEquals(salted, result.credentials.saltedPassword)
        assertEquals(firstName, result.firstName)
        assertEquals(lastName, result.lastName)
        assertEquals(birthDate, result.birthDate)
    }

    @Test
    fun login_parses_three_field_warning_without_profile() = runTest {
        http.enqueue(loginUrl, okReply("12|3456|$salted"))
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted"))

        val full = api.login(person, phone, pin)
        val short = api.shortLogin(phone, pin)

        for (result in listOf(full, short)) {
            assertEquals(DonorIdentity("12", "3456"), result.credentials.identity)
            assertEquals(salted, result.credentials.saltedPassword)
            assertNull(result.firstName)
            assertNull(result.lastName)
            assertNull(result.birthDate)
        }
    }

    @Test
    fun login_ignores_profile_fields_that_the_caller_already_knows() = runTest {
        http.enqueue(loginUrl, okReply("12|3456|$salted|Other|Name|19700101"))

        val result = api.login(person, phone, pin)

        assertNull(result.firstName)
        assertNull(result.lastName)
        assertNull(result.birthDate)
    }

    @Test
    fun invalid_birthdate_in_profile_gives_null() = runTest {
        val invalidDates = listOf(
            "", "notadate", "19801301", "19800230", "00000000", "1980-01-31", "198001311", "19800131+0100",
        )
        for (date in invalidDates) {
            http.enqueue(shortLoginUrl, okReply("12|3456|$salted|$firstName|$lastName|$date"))
        }

        repeat(invalidDates.size) {
            val result = api.shortLogin(phone, pin)

            assertNull(result.birthDate)
            assertEquals(firstName, result.firstName)
            assertEquals(lastName, result.lastName)
        }
    }

    @Test
    fun shortLogin_with_four_field_warning_has_first_name_only() = runTest {
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted|$firstName"))

        val result = api.shortLogin(phone, pin)

        assertEquals(salted, result.credentials.saltedPassword)
        assertEquals(firstName, result.firstName)
        assertNull(result.lastName)
        assertNull(result.birthDate)
    }

    @Test
    fun shortLogin_with_five_field_warning_has_names_without_birth_date() = runTest {
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted|$firstName|$lastName"))

        val result = api.shortLogin(phone, pin)

        assertEquals(firstName, result.firstName)
        assertEquals(lastName, result.lastName)
        assertNull(result.birthDate)
    }

    @Test
    fun shortLogin_blank_profile_fields_become_null() = runTest {
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted||  |"))
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted|$firstName||19800131"))
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted||$lastName|19800131"))

        val allBlank = api.shortLogin(phone, pin)
        val noLastName = api.shortLogin(phone, pin)
        val noFirstName = api.shortLogin(phone, pin)

        assertNull(allBlank.firstName)
        assertNull(allBlank.lastName)
        assertNull(allBlank.birthDate)
        assertEquals(firstName, noLastName.firstName)
        assertNull(noLastName.lastName)
        assertEquals(birthDate, noLastName.birthDate)
        assertNull(noFirstName.firstName)
        assertEquals(lastName, noFirstName.lastName)
        assertEquals(birthDate, noFirstName.birthDate)
    }

    @Test
    fun warning_with_two_fields_is_Malformed_and_message_hides_content() = runTest {
        http.enqueue(loginUrl, okReply("12|$salted"))
        http.enqueue(shortLoginUrl, okReply("12|$salted"))

        val failures = listOf(
            assertFailsWith<ProtocolException> { api.login(person, phone, pin) },
            assertFailsWith<ProtocolException> { api.shortLogin(phone, pin) },
        )

        for (e in failures) {
            assertIs<ProtocolError.Malformed>(e.error)
            assertNotNull(e.message)
            assertHidesSecrets(e)
            assertNull(e.cause)
        }
    }

    @Test
    fun empty_or_null_warning_is_Malformed() = runTest {
        val bodies = listOf(
            reply(ok = true, warning = ""),
            reply(ok = true, warning = null),
            buildJsonObject {
                put("d", buildJsonObject { put("OperationOK", true) }.toString())
            }.toString(),
        )
        bodies.forEach { http.enqueue(loginUrl, it) }

        repeat(bodies.size) {
            val e = assertFailsWith<ProtocolException> { api.login(person, phone, pin) }

            assertIs<ProtocolError.Malformed>(e.error)
            assertHidesSecrets(e)
        }
    }

    @Test
    fun blank_required_warning_field_is_Malformed() = runTest {
        for (warning in listOf("|3456|$salted", "12||$salted", "12|3456|", " |3456|$salted")) {
            http.enqueue(shortLoginUrl, okReply(warning))
        }

        repeat(4) {
            val e = assertFailsWith<ProtocolException> { api.shortLogin(phone, pin) }

            assertIs<ProtocolError.Malformed>(e.error)
            assertHidesSecrets(e)
        }
    }

    @Test
    fun not_ok_without_error_message_still_throws_Application() = runTest {
        http.enqueue(loginUrl, reply(ok = false))
        http.enqueue(shortLoginUrl, reply(ok = false, error = ""))

        val failures = listOf(
            assertFailsWith<ProtocolException> { api.login(person, phone, pin) },
            assertFailsWith<ProtocolException> { api.shortLogin(phone, pin) },
        )

        for (e in failures) {
            assertIs<ProtocolError.Application>(e.error)
            assertNull(e.error.message)
            assertNotNull(e.message)
        }
    }

    @Test
    fun login_failure_throws_Application_with_the_server_error() = runTest {
        http.enqueue(loginUrl, reply(ok = false, error = "PIN non valido"))
        http.enqueue(shortLoginUrl, reply(ok = false, error = "PIN scaduto"))

        val full = assertFailsWith<ProtocolException> { api.login(person, phone, pin) }
        val short = assertFailsWith<ProtocolException> { api.shortLogin(phone, pin) }

        assertEquals(ProtocolError.Application("PIN non valido"), full.error)
        assertEquals(ProtocolError.Application("PIN scaduto"), short.error)
        assertEquals("PIN scaduto", short.message)
        // A failed login is not retried and does not touch the clock.
        assertEquals(listOf(loginUrl, shortLoginUrl), http.calls.map { it.url })
    }

    // ---- privacy ----

    @Test
    fun failed_login_never_exposes_the_warning() = runTest {
        // A failed reply may still carry a Warning: it must stay out of the exception.
        val warning = "12|3456|$salted|$firstName|$lastName|19800131"
        http.enqueue(shortLoginUrl, reply(ok = false, error = null, warning = warning))
        http.enqueue(shortLoginUrl, reply(ok = false, error = "PIN non valido", warning = warning))

        val withoutError = shortLoginFailure()
        val withError = shortLoginFailure()

        assertHidesSecrets(withoutError)
        assertHidesSecrets(withError)
        assertEquals("PIN non valido", withError.message)
    }

    @Test
    fun truncated_login_reply_does_not_leak_body_in_exception() = runTest {
        // The bodies below start with (or are made of) the Warning, i.e. the salted password: Asmx must
        // not put any part of an invalid body in the exception message, and must not attach a cause.
        http.enqueue(shortLoginUrl, """{"d":"{\"Warning\":\"12|3456|$salted|$firstName""")
        http.enqueue(shortLoginUrl, """{"Warning":"12|3456|$salted"}""")
        http.enqueue(loginUrl, """not json at all $salted""")

        val failures = listOf(
            shortLoginFailure(),
            shortLoginFailure(),
            assertFailsWith<Exception> { api.login(person, phone, pin) },
        )

        for (e in failures) {
            assertIs<MalformedResponseException>(e)
            assertHidesSecrets(e)
            assertNull(e.cause)
        }
    }

    @Test
    fun reply_that_is_not_an_object_is_Malformed_without_content() = runTest {
        http.enqueue(shortLoginUrl, """{"d":"$salted"}""")

        val e = assertFailsWith<ProtocolException> { api.shortLogin(phone, pin) }

        assertIs<ProtocolError.Malformed>(e.error)
        assertHidesSecrets(e)
    }

    @Test
    fun transport_failure_propagates_unchanged() = runTest {
        val failure = TransportException(null, "timeout")
        http.enqueueFailure(shortLoginUrl, failure)

        val e = assertFailsWith<TransportException> { api.shortLogin(phone, pin) }

        assertSame(failure, e)
        assertHidesSecrets(e)
    }

    @Test
    fun toString_of_results_hides_secrets() = runTest {
        http.enqueue(shortLoginUrl, okReply("12|3456|$salted|$firstName|$lastName|19800131"))

        val result = api.shortLogin(phone, pin)

        for (text in listOf(result.toString(), result.credentials.toString())) {
            for (secret in secrets) assertFalse(secret in text, "'$secret' leaked in: $text")
            assertFalse("1980" in text)
        }
    }

    @Test
    fun toString_of_contact_and_personal_data_hides_personal_data() {
        val texts = listOf(phone.toString(), email.toString(), person.toString())

        for (text in texts) {
            for (secret in secrets) assertFalse(secret in text, "'$secret' leaked in: $text")
            assertFalse("1980" in text)
        }
        // Still usable as values.
        assertEquals(Contact.Phone(phoneNumber), phone)
        assertEquals(PersonalData(firstName, lastName, birthDate), person)
    }
}
