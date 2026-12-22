package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

// The writes `PrenotaOrario` and `CancellaPrenotazione`, only against the fake HttpPort.
@OptIn(ServerStateChange::class)
class BookingWriteTest {
    private val service = "CalendarioDonatoreWS"
    private val bookMethod = "PrenotaOrario"
    private val cancelMethod = "CancellaPrenotazione"
    private val day = LocalDate.of(2026, 12, 18)
    private val existingError = "ESISTEPRENOTAZIONEMOBILE|Hai già una prenotazione|20270115|12|77|3"

    // Place 7 is a number id, type "1" a string id: both keep their JSON type.
    private val choice = BookingChoice(place = BookingId.of("7", isNumber = true), type = BookingId.of("1"))
    // The slot values differ from each other and from the choice, the donor (12/3456) and the target
    // (12/77), so swapping two fields in the request is seen by the assertions.
    private val slot = TimeSlot(
        time = LocalTime.of(10, 15),
        timeText = "10:15",
        calendarType = "4",
        calendarSectionId = "21",
        calendarNumber = "345",
        ppfodId = "678",
        machineNumber = "9",
    )
    private val target = BookingTarget(BookingKey("12", "77"), isProposal = true)

    private fun secrets(env: ApiTestEnv): List<String> = listOf(env.credentials.saltedPassword, "3456")

    private fun BookingOutcome<BookingConfirmation>.confirmation(): BookingConfirmation = when (this) {
        is BookingOutcome.Done -> value
        is BookingOutcome.AlreadyExists -> fail("unexpected AlreadyExists")
    }

    private suspend fun bookWith(reply: String): BookingConfirmation {
        val env = ApiTestEnv()
        env.enqueueCustom(service, bookMethod, reply)
        return BookingApi(env.client).book(env.credentials, choice, day, slot).confirmation()
    }

    // ---- book: request ----

    @Test
    fun book_sends_every_PrenotaOrario_field_as_documented() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, bookMethod)

        BookingApi(env.client).book(env.credentials, choice, day, slot)

        assertEquals(
            "https://example.test/avis/Server/WebServices/CalendarioDonatoreWS.asmx/PrenotaOrario",
            env.http.calls.single().url,
        )
        val sent = env.sentCustom(service, bookMethod)
        // Place and type keep their original JSON type.
        assertEquals(JsonPrimitive(7), sent["SedeDonatore"])
        assertFalse((sent.getValue("SedeDonatore") as JsonPrimitive).isString)
        assertEquals(JsonPrimitive("1"), sent["TipoDonazione"])
        assertTrue((sent.getValue("TipoDonazione") as JsonPrimitive).isString)
        assertEquals(JsonPrimitive("20261218"), sent["GiornoDonazione"])
        // Every slot field travels as a string.
        for ((key, value) in mapOf(
            "IDPPFOD" to "678",
            "FasciaOraria" to "10:15",
            "TipoCalendario" to "4",
            "IDSezioneCalendario" to "21",
            "NumeroCalendario" to "345",
            "NumeroMacchina" to "9",
        )) {
            val primitive = sent.getValue(key) as JsonPrimitive
            assertTrue(primitive.isString, "$key must be a JSON string")
            assertEquals(value, primitive.content, key)
        }
        assertEquals(JsonNull, sent["IDSezione"])
        assertEquals(JsonNull, sent["Numero"])
        assertEquals(JsonPrimitive(false), sent["Proposta"])
        assertEquals(JsonPrimitive(false), sent["SostituisciPrenotazioneEsistente"])
        // Only the base fields and the documented ones are sent.
        assertEquals(
            setOf(
                "IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale",
                "SedeDonatore", "TipoDonazione", "GiornoDonazione", "IDPPFOD", "FasciaOraria", "TipoCalendario",
                "IDSezioneCalendario", "NumeroCalendario", "NumeroMacchina", "IDSezione", "Numero", "Proposta",
                "SostituisciPrenotazioneEsistente",
            ),
            sent.keys,
        )
    }

    @Test
    fun book_resends_the_raw_time_text() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, bookMethod)

        BookingApi(env.client).book(env.credentials, choice, day, slot.copy(time = LocalTime.of(9, 5), timeText = "9:05"))

        assertEquals(JsonPrimitive("9:05"), env.sentCustom(service, bookMethod)["FasciaOraria"])
    }

    @Test
    fun book_with_an_unreadable_time_still_sends_the_raw_text() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, bookMethod)

        BookingApi(env.client).book(env.credentials, choice, day, slot.copy(time = null, timeText = "25:99"))

        assertEquals(JsonPrimitive("25:99"), env.sentCustom(service, bookMethod)["FasciaOraria"])
    }

    @Test
    fun book_when_replacing_sends_target_and_true() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, bookMethod)
        env.enqueueCustom(service, bookMethod)
        val api = BookingApi(env.client)

        api.book(env.credentials, choice, day, slot, replacing = target)
        api.book(env.credentials, choice, day, slot, replacing = BookingTarget(BookingKey("12", "78"), isProposal = false))

        val first = env.sentCustom(service, bookMethod, 0)
        assertEquals(JsonPrimitive("12"), first["IDSezione"])
        assertTrue((first.getValue("IDSezione") as JsonPrimitive).isString)
        assertEquals(JsonPrimitive("77"), first["Numero"])
        assertTrue((first.getValue("Numero") as JsonPrimitive).isString)
        assertEquals(JsonPrimitive(true), first["Proposta"])
        assertEquals(JsonPrimitive(true), first["SostituisciPrenotazioneEsistente"])
        val second = env.sentCustom(service, bookMethod, 1)
        assertEquals(JsonPrimitive("78"), second["Numero"])
        assertEquals(JsonPrimitive(false), second["Proposta"])
        assertEquals(JsonPrimitive(true), second["SostituisciPrenotazioneEsistente"])
    }

    // ---- book: MessaggioPrenotazione ----

    @Test
    fun book_is_CONFIRMED_when_MessaggioPrenotazione_is_truthy() = runTest {
        val withText = bookWith("""{"MessaggioPrenotazione":"Prenotazione confermata"}""")
        assertEquals(BookingStatus.CONFIRMED, withText.status)
        assertEquals("Prenotazione confermata", withText.serverMessage)

        // Booleans in any spelling are not a message to show.
        for (truthy in listOf("true", "1", "\"true\"", "\"TRUE\"", "\"1\"", "\" 1 \"")) {
            val confirmation = bookWith("""{"MessaggioPrenotazione":$truthy}""")
            assertEquals(BookingStatus.CONFIRMED, confirmation.status, truthy)
            assertNull(confirmation.serverMessage, truthy)
        }
    }

    @Test
    fun book_trims_the_server_message() = runTest {
        val confirmation = bookWith("""{"MessaggioPrenotazione":"  Prenotazione confermata \n"}""")

        assertEquals(BookingStatus.CONFIRMED, confirmation.status)
        assertEquals("Prenotazione confermata", confirmation.serverMessage)
    }

    @Test
    fun book_is_PROPOSAL_when_MessaggioPrenotazione_is_falsy() = runTest {
        for (falsy in listOf("false", "null", "\"\"", "\"  \"", "0", "\"false\"", "\"FALSE\"", "\"0\"", "\"Nessun valore\"", "\"null\"", "\"undefined\"")) {
            val confirmation = bookWith("""{"MessaggioPrenotazione":$falsy}""")
            assertEquals(BookingStatus.PROPOSAL, confirmation.status, falsy)
            assertNull(confirmation.serverMessage, falsy)
        }
        val missing = bookWith("{}")
        assertEquals(BookingStatus.PROPOSAL, missing.status)
        assertNull(missing.serverMessage)
    }

    @Test
    fun book_is_PROPOSAL_for_a_value_that_is_neither_a_boolean_nor_a_text() = runTest {
        // Ruling: an object, an array or a number other than 0/1 is not shown as a confirmation: a
        // proposal reported as "confirmed" would make the user believe they have the donation.
        for (odd in listOf("{}", "[]", """{"a":1}""", "2", "1.5", "-1")) {
            val confirmation = bookWith("""{"MessaggioPrenotazione":$odd}""")
            assertEquals(BookingStatus.PROPOSAL, confirmation.status, odd)
            assertNull(confirmation.serverMessage, odd)
        }
    }

    @Test
    fun toString_of_confirmation_is_redacted() {
        val text = BookingConfirmation(BookingStatus.CONFIRMED, "Prenotazione del 20270115 a Roma").toString()

        assertTrue("BookingConfirmation(***)" in text, text)
        assertFalse("20270115" in text)
        assertFalse("Roma" in text)
        assertEquals("BookingConfirmation(***)", BookingConfirmation(BookingStatus.PROPOSAL, null).toString())
    }

    // ---- book: errors ----

    @Test
    fun book_pipe_error_is_AlreadyExists() = runTest { // [RF5]
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, bookMethod, existingError)

        val outcome = BookingApi(env.client).book(env.credentials, choice, day, slot)

        val booking = assertIs<BookingOutcome.AlreadyExists>(outcome).booking
        assertEquals(ExistingBookingCode.MOBILE, booking.code)
        assertEquals(LocalDate.of(2027, 1, 15), booking.date)
        assertEquals(BookingKey("12", "77"), booking.key)
        assertEquals(3, booking.cancellationLimitDays)
        // An existing booking is a normal state: no retry and no second request.
        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun book_pipe_error_with_an_unknown_code_is_still_AlreadyExists() = runTest { // [RF5]
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, bookMethod, "CODICENUOVO|Testo")

        val booking = assertIs<BookingOutcome.AlreadyExists>(
            BookingApi(env.client).book(env.credentials, choice, day, slot),
        ).booking

        assertEquals(ExistingBookingCode.OTHER, booking.code)
        assertEquals("CODICENUOVO", booking.rawCode)
    }

    @Test
    fun book_other_application_error_is_thrown_with_the_server_text() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, bookMethod, "Fascia non più disponibile")
        env.enqueueCustomMethodError(service, bookMethod, null)
        val api = BookingApi(env.client)

        // The server's own text is the documented exception to the privacy rule.
        val withText = assertFailsWith<ProtocolException> { api.book(env.credentials, choice, day, slot) }
        val withoutText = assertFailsWith<ProtocolException> { api.book(env.credentials, choice, day, slot) }

        assertEquals(ProtocolError.Application("Fascia non più disponibile"), withText.error)
        assertIs<ProtocolError.Application>(withoutText.error)
        assertNull(withoutText.error.message)
        assertNotNull(withoutText.message)
        assertNull(withText.cause)
        assertNull(withoutText.cause)
        assertNoLeak(withoutText, secrets(env))
        // A refusal is not retried.
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun book_does_not_retry_after_a_transport_failure() = runTest { // [RF5]
        val env = ApiTestEnv()
        val failure = TransportException(null, "timeout")
        env.http.enqueueFailure(env.server.serviceUrl(service, bookMethod), failure)
        // A second reply is available: it must stay unused (ambiguous write, never retried).
        env.enqueueCustom(service, bookMethod)

        val e = assertFailsWith<TransportException> { BookingApi(env.client).book(env.credentials, choice, day, slot) }

        assertSame(failure, e)
        assertEquals(1, env.http.callsTo(env.server.serviceUrl(service, bookMethod)).size)
        assertEquals(1, env.http.calls.size)
        assertNoLeak(e, secrets(env))
    }

    @Test
    fun a_write_is_sent_once_even_when_the_credentials_are_rejected() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomLoginRejected(service, bookMethod)
        env.enqueueCustomLoginRejected(service, cancelMethod)
        // Replies for a second sending are available: they must stay unused.
        env.enqueueTimestamp()
        env.enqueueCustom(service, bookMethod)
        env.enqueueCustom(service, cancelMethod)
        val api = BookingApi(env.client)

        val book = assertFailsWith<ProtocolException> { api.book(env.credentials, choice, day, slot) }
        val cancel = assertFailsWith<ProtocolException> { api.cancel(env.credentials, target) }

        assertIs<ProtocolError.CredentialsRejected>(book.error)
        assertIs<ProtocolError.CredentialsRejected>(cancel.error)
        assertEquals(2, env.http.calls.size)
        assertNoLeak(book, secrets(env))
    }

    @Test
    fun only_MethodOR_says_how_a_write_went() = runTest {
        val ok = """{"OperationOK":true}"""
        val unknown = listOf(
            """{"d":{"BaseOR":{"OperationOK":false,"Error":"Errore generico"},"LoginOR":$ok,"MethodOR":$ok}}""",
            """{"d":{"BaseOR":$ok,"LoginOR":$ok,"MethodOR":null}}""",
            """{"d":{"BaseOR":$ok,"LoginOR":$ok}}""",
        )
        for (reply in unknown) for (method in listOf(bookMethod, cancelMethod)) {
            val env = ApiTestEnv()
            env.http.enqueue(env.server.serviceUrl(service, method), reply)
            val api = BookingApi(env.client)

            val e = assertFailsWith<ProtocolException>(reply) {
                if (method == bookMethod) api.book(env.credentials, choice, day, slot) else api.cancel(env.credentials, target)
            }

            assertIs<ProtocolError.Malformed>(e.error, reply)
            assertNoLeak(e, secrets(env) + "Errore generico")
        }
    }

    // ---- cancel ----

    @Test
    fun cancel_sends_strings_and_proposal_flag() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, cancelMethod)
        env.enqueueCustom(service, cancelMethod)
        val api = BookingApi(env.client)

        api.cancel(env.credentials, target)
        api.cancel(env.credentials, BookingTarget(BookingKey("12", "77"), isProposal = false))

        assertEquals(
            "https://example.test/avis/Server/WebServices/CalendarioDonatoreWS.asmx/CancellaPrenotazione",
            env.http.calls.first().url,
        )
        val first = env.sentCustom(service, cancelMethod, 0)
        assertEquals(JsonPrimitive("12"), first["IDSezione"])
        assertTrue((first.getValue("IDSezione") as JsonPrimitive).isString)
        assertEquals(JsonPrimitive("77"), first["Numero"])
        assertTrue((first.getValue("Numero") as JsonPrimitive).isString)
        assertEquals(JsonPrimitive(true), first["Proposta"])
        assertEquals(
            setOf("IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale", "IDSezione", "Numero", "Proposta"),
            first.keys,
        )
        assertEquals(JsonPrimitive(false), env.sentCustom(service, cancelMethod, 1)["Proposta"])
    }

    @Test
    fun cancel_ok_returns_unit() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, cancelMethod)

        val result: Unit = BookingApi(env.client).cancel(env.credentials, target)

        assertEquals(Unit, result)
        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun cancel_error_without_pipe_is_Application_with_the_server_text() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, cancelMethod, "Prenotazione non cancellabile")
        env.enqueueCustomMethodError(service, cancelMethod, null)
        val api = BookingApi(env.client)

        // The server's own text is the documented exception to the privacy rule.
        val withText = assertFailsWith<ProtocolException> { api.cancel(env.credentials, target) }
        val withoutText = assertFailsWith<ProtocolException> { api.cancel(env.credentials, target) }

        assertEquals(ProtocolError.Application("Prenotazione non cancellabile"), withText.error)
        assertIs<ProtocolError.Application>(withoutText.error)
        assertNull(withoutText.error.message)
        assertNull(withText.cause)
        assertNull(withoutText.cause)
        assertNoLeak(withoutText, secrets(env))
        // A refusal is not retried.
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun cancel_error_with_pipe_is_Application_without_the_server_text() = runTest { // [RF5]
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, cancelMethod, existingError)

        val e = assertFailsWith<ProtocolException> { BookingApi(env.client).cancel(env.credentials, target) }

        assertIs<ProtocolError.Application>(e.error)
        assertNull(e.error.message)
        assertNull(e.cause)
        assertNoLeak(e, secrets(env) + listOf("20270115", "12|77", "Hai già una prenotazione", "ESISTEPRENOTAZIONEMOBILE", "|"))
        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun cancel_error_with_a_lone_pipe_does_not_leak_either() = runTest { // [RF5]
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, cancelMethod, "Prenotazione del giorno 20270115 | Rossi")

        val e = assertFailsWith<ProtocolException> { BookingApi(env.client).cancel(env.credentials, target) }

        assertNull(e.error.message)
        assertNull(e.cause)
        assertNoLeak(e, listOf("20270115", "Rossi", "Prenotazione del giorno", "|"))
    }

    @Test
    fun cancel_does_not_retry_after_a_transport_failure() = runTest { // [RF5]
        val env = ApiTestEnv()
        val failure = TransportException(null, "timeout")
        env.http.enqueueFailure(env.server.serviceUrl(service, cancelMethod), failure)
        env.enqueueCustom(service, cancelMethod)

        val e = assertFailsWith<TransportException> { BookingApi(env.client).cancel(env.credentials, target) }

        assertSame(failure, e)
        assertEquals(1, env.http.calls.size)
        assertNoLeak(e, secrets(env))
    }
}
