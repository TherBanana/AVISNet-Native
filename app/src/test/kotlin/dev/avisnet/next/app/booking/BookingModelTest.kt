package dev.avisnet.next.app.booking

import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.done
import dev.avisnet.next.data.AppointmentPage
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.ProvinceConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Test
import java.io.File
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookingModelTest {
    private val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val errors = mutableListOf<DataError>()
    private var changed = 0
    private var rulesRead = 0
    private val thursday = LocalDate.of(2027, 1, 14)

    private fun flags(vararg flags: Pair<String, String>) {
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, mapOf(*flags))) }
    }

    private fun model() =
        BookingModel(backend, scope, CoroutineScope(Dispatchers.Unconfined), { errors += it }, { changed++ }, { rulesRead++ }).apply { start() }

    private fun atSummary() = model().apply {
        pickDay(thursday)
        pickSlot(slots!![2])
        toSummary()
        read = true
    }

    private fun writes() = backend.calls.count { it == "book" }

    private val two = listOf(BookingOption("Plasma", BookingId.of("2")), BookingOption("Sangue intero", BookingId.of("1")))
    private val already = ExistingBooking(ExistingBookingCode.MOBILE, "", "Hai una prenotazione", null, null, null)

    @Test fun single_choices_are_skipped_and_the_first_week_is_read() {
        val model = model()
        assertNull(model.question)
        assertEquals(Samples.weeks[0], model.week)
        assertEquals(3, model.days?.size)
        assertFalse(model.loading)
        assertEquals(listOf("types", "places", "months", "weeks(1)", "days(2027-01-11)"), backend.calls.drop(2))
    }

    @Test fun the_province_can_ask_the_place_first() {
        flags("ScambiaPrimiPassaggi" to "1")
        backend.onPlaces = { before ->
            assertNull(before)
            done(listOf(backend.place))
        }
        var sent: BookingId? = null
        backend.onTypes = { before -> sent = before; done(two) }
        val model = model()
        assertEquals(Ask.TYPE, model.question?.ask)
        assertEquals(backend.place.id, sent)
    }

    @Test fun choosing_and_going_back_one_question_at_a_time() {
        backend.onTypes = { done(two) }
        val model = model()
        assertEquals(Ask.TYPE, model.question?.ask)
        assertFalse(model.back())
        model.choose(model.question!!, two[0])
        assertNull(model.question)
        assertEquals("Plasma", model.chosen(Ask.TYPE)?.label)
        assertTrue(model.back())
        assertEquals(Ask.TYPE, model.question?.ask)
        assertNull(model.week)
        assertNull(model.chosen(Ask.PLACE))
    }

    @Test fun next_week_goes_on_to_the_next_month_without_repeating_a_shared_week() {
        val shared = Samples.weeks[1]
        val february = shared.copy(start = LocalDate.of(2027, 2, 1), end = LocalDate.of(2027, 2, 7))
        backend.onWeeks = { done(if (it.text == "1") Samples.weeks else listOf(shared, february)) }
        val model = model()
        model.pickDay(thursday)
        model.nextWeek()
        assertNull(model.day)
        assertEquals(shared, model.week)
        model.nextWeek()
        assertEquals(february, model.week)
        assertFalse(model.hasNext)
        model.previousWeek()
        assertEquals(shared, model.week)
    }

    @Test fun a_last_month_without_weeks_stays_on_the_last_week() {
        val model = model()
        model.nextWeek()
        assertTrue(model.hasNext)
        model.nextWeek()
        assertEquals(Samples.weeks[1], model.week)
        assertFalse(model.hasNext)
        assertNotNull(model.days)
    }

    @Test fun an_empty_agenda_is_not_an_error() {
        backend.onMonths = { done(emptyList()) }
        val model = model()
        assertNull(model.week)
        assertFalse(model.loading)
        assertNull(model.error)
    }

    @Test fun a_failed_read_can_be_repeated_from_where_it_stopped() {
        val good = backend.onDays
        backend.onDays = { DataResult.Failure(DataError.UpdateRequired(2000)) }
        val model = model()
        assertEquals(listOf<DataError>(DataError.UpdateRequired(2000)), errors)
        backend.onDays = good
        backend.calls.clear()
        model.retry()
        assertEquals(1, rulesRead)
        assertEquals(listOf("days(2027-01-11)"), backend.calls)
        assertNull(model.error)
    }

    @Test fun a_new_day_drops_the_answer_of_the_one_before() {
        val gate = CompletableDeferred<Unit>()
        backend.onSlots = { day ->
            if (day == thursday) gate.await()
            done(listOf(Samples.slot(if (day == thursday) "7:00" else "9:00")))
        }
        val model = model()
        model.pickDay(thursday)
        model.pickDay(thursday.plusDays(2))
        gate.complete(Unit)
        assertEquals(listOf("9:00"), model.slots?.map { it.timeText })
        assertFalse(model.loading)
    }

    @Test fun an_existing_booking_stops_the_choice() {
        backend.onTypes = { DataResult.Success(BookingOutcome.AlreadyExists(already)) }
        val model = model()
        assertEquals(already, model.existing)
        assertNull(model.error)
        assertFalse(model.back())
    }

    @Test fun nothing_is_written_before_the_tap_on_the_summary() {
        val model = atSummary()
        assertEquals(0, writes())
        model.confirm()
        assertEquals(1, writes())
        assertEquals(BookingStep.DONE, model.step)
        assertEquals(1, changed)
        model.confirm()
        assertEquals(1, writes())
    }

    @Test fun with_the_switch_off_the_tap_writes_nothing() {
        backend.bookingEnabled = false
        val model = atSummary()
        assertFalse(model.mayConfirm)
        model.confirm()
        assertEquals(0, writes())
        assertEquals(BookingStep.SUMMARY, model.step)
    }

    @Test fun the_message_of_the_avis_must_be_read_first_every_time() {
        flags("MessaggioPreConfermaPrenotazione" to "%3Cp%3EPorta%20un%20documento%3C%2Fp%3E")
        val model = atSummary()
        assertEquals("Porta un documento", model.rules?.toRead)
        model.read = false
        model.confirm()
        assertEquals(0, writes())
        model.read = true
        assertTrue(model.back())
        model.toSummary()
        assertFalse(model.mayConfirm)
        model.read = true
        model.confirm()
        assertEquals(1, writes())
    }

    @Test fun a_double_tap_is_one_booking_and_back_waits() {
        val gate = CompletableDeferred<Unit>()
        val good = backend.onBook
        backend.onBook = { a, b, c -> gate.await(); good(a, b, c) }
        val model = atSummary()
        model.confirm()
        model.confirm()
        assertTrue(model.back())
        model.start()
        assertEquals(BookingStep.SUMMARY, model.step)
        gate.complete(Unit)
        assertEquals(1, writes())
        assertEquals(BookingStep.DONE, model.step)
        assertFalse(model.sending)
    }

    @Test fun an_uncertain_outcome_is_never_sent_again_and_rereads_the_agenda() {
        for (error in listOf(
            DataError.Offline, DataError.Timeout, DataError.ServerUnavailable(500), DataError.ProtocolChanged, DataError.Unknown("X"),
            DataError.NotLoggedIn, DataError.SessionExpired(null), DataError.AlreadyInProgress,
        )) {
            backend.calls.clear()
            backend.bookingUnsure = false
            changed = 0
            backend.onBook = { _, _, _ -> DataResult.Failure(error) }
            val model = atSummary()
            model.confirm()
            assertEquals(SendProblem.Unsure, model.problem)
            assertFalse(model.mayConfirm)
            model.confirm()
            assertFalse(model.back())
            assertEquals(1, writes())
            assertEquals(1, changed)
            assertTrue(backend.bookingUnsure)
        }
    }

    @Test fun after_an_uncertain_outcome_donate_rereads_the_appointments_and_asks() {
        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.Timeout) }
        val model = atSummary()
        model.confirm()
        backend.onAppointments = { DataResult.Failure(DataError.Offline) }
        model.start()
        assertEquals(BookingStep.CHECK, model.step)
        model.sendAgain()
        assertEquals(BookingStep.CHECK, model.step, "senza rilettura non si riparte")
        backend.onAppointments = { DataResult.Success(AppointmentPage(emptyList(), 0)) }
        model.retry()
        assertEquals(emptyList(), model.found)
        model.pickDay(thursday)
        model.toSummary()
        model.confirm()
        assertEquals(1, writes())
        model.sendAgain()
        assertEquals(BookingStep.PICK, model.step)
        assertFalse(backend.bookingUnsure)
        assertNotNull(model.week)
    }

    @Test fun the_doubt_outlives_the_session_and_is_told_once() {
        backend.bookingUnsure = true
        val model = model()
        assertEquals(BookingStep.CHECK, model.step)
        assertTrue(model.announce())
        assertFalse(model.announce())
        model.foundIt()
        assertFalse(backend.bookingUnsure)
        assertFalse(model().announce())
    }

    @Test fun the_doubt_is_raised_before_the_request_and_dropped_with_the_answer() {
        var during = false
        val good = backend.onBook
        backend.onBook = { a, b, c -> during = backend.bookingUnsure; good(a, b, c) }
        atSummary().confirm()
        assertTrue(during)
        assertFalse(backend.bookingUnsure)
        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.WritesDisabled) }
        val model = atSummary()
        model.confirm()
        assertIs<SendProblem.Failed>(model.problem)
        assertFalse(backend.bookingUnsure)
    }

    @Test fun the_mark_outlives_the_process() {
        val file = File.createTempFile("mark", "").apply { delete() }
        assertFalse(BookingMark(file).raised)
        BookingMark(file).raised = true
        assertTrue(BookingMark(file).raised)
        BookingMark(file).raised = false
        assertFalse(file.exists())
    }

    @Test fun an_existing_booking_after_the_send_is_not_a_success() {
        backend.onBook = { _, _, _ -> DataResult.Success(BookingOutcome.AlreadyExists(already)) }
        val model = atSummary()
        model.confirm()
        assertEquals(BookingStep.PICK, model.step)
        assertEquals(already, model.existing)
        assertTrue(model.existingAfterSend)
        assertFalse(backend.bookingUnsure)
    }

    @Test fun favorites_are_kept_per_province_and_never_choose_by_themselves() {
        val file = File.createTempFile("places", "").apply { delete() }
        backend.onPlaces = { done(listOf(backend.place, BookingOption("Altra", BookingId.of("8")))) }
        backend.favoritePlaces = setOf("99/7")
        val model = model()
        assertFalse(model.isFavorite(backend.place), "stessa sede, altra provincia")
        model.toggleFavorite(backend.place)
        assertEquals(setOf("99/7", "1/7"), backend.favoritePlaces)
        FavoritePlaces(file).keys = backend.favoritePlaces
        assertEquals(backend.favoritePlaces, FavoritePlaces(file).keys)
        val again = model()
        assertTrue(again.isFavorite(backend.place))
        assertEquals(Ask.PLACE, again.question?.ask)
        again.toggleFavorite(backend.place)
        assertEquals(setOf("99/7"), backend.favoritePlaces)
    }

    @Test fun the_check_waits_for_a_send_still_running() {
        val gate = CompletableDeferred<Unit>()
        val good = backend.onBook
        backend.onBook = { a, b, c -> gate.await(); good(a, b, c) }
        val process = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val session = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        fun inProcess(scope: CoroutineScope) = BookingModel(backend, scope, process, {}, {}, {}).apply { start() }
        inProcess(session).apply {
            pickDay(thursday)
            pickSlot(slots!![2])
            toSummary()
            read = true
            confirm()
        }
        session.cancel()
        val next = inProcess(scope)
        assertEquals(BookingStep.CHECK, next.step)
        assertNull(next.found)
        gate.complete(Unit)
        assertNotNull(next.found)
    }

    @Test fun a_second_tap_does_not_answer_the_next_question() {
        val gate = CompletableDeferred<Unit>()
        backend.onTypes = { done(two) }
        backend.onPlaces = { gate.await(); done(listOf(backend.place, two[1])) }
        val model = model()
        val type = model.question!!
        model.choose(type, two[0])
        model.choose(type, two[1])
        assertEquals("Plasma", model.chosen(Ask.TYPE)?.label)
        assertNull(model.chosen(Ask.PLACE))
        gate.complete(Unit)
        assertEquals(Ask.PLACE, model.question?.ask)
    }

    @Test fun a_time_of_another_day_is_not_taken() {
        val model = model()
        model.pickDay(thursday)
        val gate = CompletableDeferred<Unit>()
        val old = model.slots!![0]
        backend.onSlots = { gate.await(); done(listOf(Samples.slot("12:00"))) }
        model.pickDay(thursday.plusDays(2))
        model.pickSlot(old)
        gate.complete(Unit)
        assertNull(model.slot)
    }

    @Test fun a_failing_next_month_keeps_the_known_weeks() {
        val good = backend.onWeeks
        backend.onWeeks = { if (it.text == "1") good(it) else DataResult.Failure(DataError.Offline) }
        val model = model()
        model.nextWeek()
        model.nextWeek()
        assertEquals(Samples.weeks[1], model.week)
        assertEquals(DataError.Offline, model.error)
        model.previousWeek()
        assertEquals(Samples.weeks[0], model.week)
        assertNull(model.error)
    }

    @Test fun the_province_can_hide_the_bookings() {
        flags("Prenotazioni" to "1")
        assertTrue(model().rules!!.hidden)
        assertFalse("types" in backend.calls)
    }

    @Test fun a_message_that_has_no_text_still_asks_to_be_read() {
        flags("MessaggioPreConfermaPrenotazione" to "%3Cimg%20src%3D%22a.png%22%3E")
        val model = atSummary()
        assertNull(model.rules?.toRead)
        assertEquals(true, model.rules?.mustRead)
        model.read = false
        assertFalse(model.mayConfirm)
    }

    @Test fun a_refused_time_goes_back_to_the_choice_with_fresh_times() {
        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.ServerMessage("Orario non disponibile")) }
        val model = atSummary()
        backend.calls.clear()
        model.confirm()
        assertEquals(BookingStep.PICK, model.step)
        assertEquals("Orario non disponibile", assertIs<SendProblem.Refused>(model.problem).serverText)
        assertNull(model.slot)
        assertEquals(thursday, model.day)
        assertEquals(listOf("book", "slots(2027-01-14)"), backend.calls)
    }

    @Test fun a_booking_in_flight_survives_the_screen() {
        val gate = CompletableDeferred<Unit>()
        var finished = false
        val good = backend.onBook
        backend.onBook = { a, b, c -> gate.await(); finished = true; good(a, b, c) }
        val model = atSummary()
        model.confirm()
        scope.cancel()
        gate.complete(Unit)
        assertTrue(finished)
        assertTrue(backend.bookingUnsure, "nessuno ha visto l'esito: al rientro si controlla")
    }
}
