package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test

/** The booking of exams: the same steps as a donation, with the methods and the fields of `PrenotazioniEsami.js`. */
@OptIn(ServerStateChange::class)
class ExamBookingTest {
    private val service = "CalendarioDonatoreWS"
    private val today = LocalDate.of(2026, 12, 18)

    // The department arrives as a number and goes back as a string, the section keeps its type: like the legacy.
    private val choice = BookingChoice(BookingId.of("7", isNumber = true), BookingId.of("3", isNumber = true), BookingKind.EXAMS)
    private val old = BookingTarget(BookingKey("12", "77"), isProposal = false, BookingKind.EXAMS)
    private val slot = TimeSlot(LocalTime.of(8, 30), "08:30", "4", "21", "345", "678", "9")
    private val state = "ESISTEPRENOTAZIONEMOBILE|Hai già una prenotazione|20270115|12|77|3|Cardiologia"

    /** What [method] sent, without the credentials. */
    private fun sent(env: ApiTestEnv, method: String, vararg fields: String, body: String) {
        val request = env.sentCustom(service, method)
        val expected = Json.parseToJsonElement(body) as JsonObject
        assertEquals(expected, JsonObject(request.filterKeys { it in expected.keys || it in fields }), method)
    }

    private val calendarFields = arrayOf("SedeDonatore", "TipoDonazione", "Proposta", "IDSezione", "Numero", "PuntoPrelievo", "IDTipoDonazione", "MobilePrenotazione", "SostituisciPrenotazioneEsistente", "IDSezioneEsami")

    @Test
    fun the_reads_go_to_the_methods_of_the_exams() = runTest {
        val env = ApiTestEnv()
        val api = BookingApi(env.client)
        val week = BookingWeek("", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20))
        env.enqueueCustom(service, "GetElencoRepartiEsami", """{"Reparti":{"b":"2","A":"1"}}""")
        env.enqueueCustom(service, "GetElencoSezioniEsami", """{"SezioniEsami":{"Centro":7}}""")
        env.enqueueCustom(service, "GetMesiPerEsami", """{"Mesi":{"gennaio":1}}""")
        env.enqueueCustom(service, "GetSettimanePerEsami", """{"Settimane":{"s":"20270111-20270117"}}""")
        env.enqueueCustom(service, "GetGiorniPerEsami", """{"Giorni":{"g":"20270114"}}""")
        env.enqueueCustom(service, "GetFasceOrariePerEsami", """{"FasceOrarie":{"f":"4|21|345|678|08:30|9"}}""")

        val departments = api.donationTypes(env.credentials, replacing = old, kind = BookingKind.EXAMS)
        assertEquals(listOf("A", "b"), assertIs<BookingOutcome.Done<List<BookingOption>>>(departments).value.map { it.label })
        api.places(env.credentials, BookingId.of("3", isNumber = true), kind = BookingKind.EXAMS)
        api.months(env.credentials, choice, today)
        api.weeks(env.credentials, choice, today, BookingId.of("1", isNumber = true), replacing = old)
        api.days(env.credentials, choice, week)
        assertEquals(BookingOutcome.Done(listOf(slot)), api.timeSlots(env.credentials, choice, today))

        sent(env, "GetElencoRepartiEsami", *calendarFields, body = """{"sostituisciPrenotazioneEsistente":true}""")
        sent(env, "GetElencoSezioniEsami", *calendarFields, body = """{"IDReparto":"3","sostituisciPrenotazioneEsistente":false}""")
        val fixed = """"SezioneEsami":7,"Reparto":"3""""
        sent(env, "GetMesiPerEsami", *calendarFields, body = """{$fixed,"StartDate":"20261218","SostituisciPrenotazioneEsistente":false}""")
        sent(env, "GetSettimanePerEsami", *calendarFields, body = """{$fixed,"StartDate":"20261218","Month":"1","SostituisciPrenotazioneEsistente":true}""")
        sent(env, "GetGiorniPerEsami", *calendarFields, body = """{$fixed,"StartDate":20261214,"EndDate":20261220,"SostituisciPrenotazioneEsistente":false}""")
        sent(env, "GetFasceOrariePerEsami", *calendarFields, body = """{$fixed,"GiornoDonazione":"20261218"}""")
        assertEquals(6, env.http.calls.size)
    }

    @Test
    fun booking_and_cancelling_never_touch_the_donations() = runTest {
        val env = ApiTestEnv()
        val api = BookingApi(env.client)
        env.enqueueCustom(service, "PrenotaOrarioEsami", "{}")
        env.enqueueCustom(service, "CancellaPrenotazioneEsami", "{}")
        val done = api.book(env.credentials, choice, today, slot, replacing = old)
        assertEquals(BookingOutcome.Done(BookingConfirmation(BookingStatus.CONFIRMED, null)), done)
        api.cancel(env.credentials, old)

        sent(
            env, "PrenotaOrarioEsami", *calendarFields,
            body = """{"SezioneEsami":7,"Reparto":"3","GiornoDonazione":"20261218","IDPPFOD":"678","FasciaOraria":"08:30","TipoCalendario":"4",
                "IDSezioneCalendario":"21","NumeroCalendario":"345","NumeroMacchina":"9","IDSezione":"12","Numero":"77","SostituisciPrenotazioneEsistente":true}""",
        )
        sent(env, "CancellaPrenotazioneEsami", *calendarFields, body = """{"IDSezione":"12","Numero":"77"}""")
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun a_donation_is_never_replaced_by_exams() = runTest {
        val env = ApiTestEnv()
        assertFailsWith<IllegalArgumentException> { BookingApi(env.client).book(env.credentials, choice, today, slot, old.copy(kind = BookingKind.DONATION)) }
        assertEquals(0, env.http.calls.size)
    }

    @Test
    fun the_existing_booking_has_a_department_and_no_days_of_notice() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, "GetPrenotazioneInfo", """{"Messaggio":"$state"}""")
        val found = BookingApi(env.client).existingBooking(env.credentials, old)!!
        assertEquals(BookingOption("Cardiologia", BookingId.of("3")), found.department)
        assertNull(found.cancellationLimitDays)
        assertEquals(old, found.target)
        sent(env, "GetPrenotazioneInfo", *calendarFields, body = """{"IDSezione":12,"Numero":77,"IsAferesi":false}""")
    }

    @Test
    fun changing_follows_the_flags_of_the_exams() {
        val consent = "ConsentiCancellazioneDaUtente" to "1"
        val exams = "PermettiEliminazioneUtenteEventiSanitari" to "1"
        val avisnet = "PermettiEliminazioneUtenteEventiSanitariAncheAVISNet" to "1"
        fun decide(text: String, vararg flags: Pair<String, String>) =
            BookingChangePolicy.evaluate(ExistingBookingParser.parse(text, BookingKind.EXAMS), ProvinceConfig(1, mapOf(*flags)), LocalDate.of(2027, 1, 10))
        val bySection = state.replace("MOBILE", "")
        assertEquals(BookingChangeDecision.NotAllowed, decide(state, exams))
        assertEquals(BookingChangeDecision.NotAllowed, decide(state, consent))
        assertEquals(BookingChangeDecision.Allowed, decide(state, consent, exams))
        assertEquals(BookingChangeDecision.NotAllowed, decide(bySection, consent, exams))
        assertEquals(BookingChangeDecision.Allowed, decide(bySection, consent, exams, avisnet))
        assertEquals(
            BookingChangeDecision.TooLate(6, "Chiama"),
            decide(
                state, consent, exams, "GiorniLimiteAnticipoCancellazioneAppuntamentoEventiSanitari" to "6",
                "TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoEventiSanitari" to "Chiama",
            ),
        )
        // Neither the department (3) nor the limit of the donations counts.
        assertEquals(BookingChangeDecision.Allowed, decide(state, consent, exams, "GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi" to "30"))
    }
}
