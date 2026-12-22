package dev.avisnet.next.app.booking

import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.done
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.AppointmentType
import dev.avisnet.next.protocol.BookingChangeDecision
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingKey
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.BookingTarget
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.ProvinceConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManageModelTest {
    private val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
    private var changed = 0
    private val old = BookingTarget(BookingKey("12", "77"), isProposal = false)
    private val saturday = LocalDate.of(2027, 1, 16)

    private fun empty() = BookingModel(backend, CoroutineScope(Dispatchers.Unconfined), CoroutineScope(Dispatchers.Unconfined), {}, { changed++ }, {})
    private fun model() = empty().apply { manage(Samples.next) }
    private fun cancelling() = model().apply {
        toCancel()
        read = true
    }

    private fun count(name: String) = backend.calls.count { it == name }

    private fun booking(date: LocalDate?, key: BookingKey?, code: ExistingBookingCode = ExistingBookingCode.MOBILE) =
        ExistingBooking(code, "", "testo", date, key, null)

    @Test fun moving_replaces_the_old_booking_in_every_request() {
        val model = model()
        assertEquals(BookingChangeDecision.Allowed, model.decision)
        model.move()
        model.pickDay(saturday)
        model.pickSlot(model.slots!![0])
        model.toSummary()
        assertFalse(model.mayConfirm)
        assertEquals(0, count("book"))
        model.read = true
        model.confirm()
        assertEquals(BookingStep.DONE, model.step)
        assertEquals(1, count("book"))
        assertEquals(0, count("cancel"))
        // Tipi, sedi, mesi, settimane, giorni e invio.
        assertEquals(List<BookingTarget?>(6) { old }, backend.replaced)
        assertEquals(1, changed)
    }

    @Test fun a_new_booking_after_a_move_replaces_nothing() {
        val model = model()
        model.move()
        backend.replaced.clear()
        model.start()
        assertNull(model.replacing)
        assertTrue(backend.replaced.isNotEmpty() && backend.replaced.all { it == null })
    }

    @Test fun cancelling_needs_the_tick_and_is_sent_once() {
        val gate = CompletableDeferred<Unit>()
        var asked: BookingTarget? = null
        backend.onCancel = { asked = it; assertTrue(backend.bookingUnsure); gate.await(); DataResult.Success(Unit) }
        val model = model()
        model.confirmCancel()
        model.toCancel()
        model.confirmCancel()
        assertEquals(0, count("cancel"))
        model.read = true
        model.confirmCancel()
        model.confirmCancel()
        assertTrue(model.back())
        gate.complete(Unit)
        assertEquals(1, count("cancel"))
        assertEquals(old, asked)
        assertEquals(BookingStep.CANCELLED, model.step)
        assertEquals(1, changed)
        assertFalse(backend.bookingUnsure)
        assertEquals(0, count("book"))
    }

    @Test fun with_the_switch_off_nothing_is_cancelled() {
        backend.bookingEnabled = false
        cancelling().confirmCancel()
        assertEquals(0, count("cancel"))
    }

    @Test fun an_uncertain_cancellation_is_checked_before_anything_else() {
        for (error in listOf(DataError.Timeout, DataError.ProtocolChanged, DataError.NotLoggedIn)) {
            backend.calls.clear()
            backend.bookingUnsure = false
            backend.onCancel = { DataResult.Failure(error) }
            val model = cancelling()
            model.confirmCancel()
            assertEquals(SendProblem.Unsure, model.problem)
            model.confirmCancel()
            assertEquals(1, count("cancel"))
            assertFalse(model.back())
            model.manage(Samples.next)
            assertEquals(BookingStep.CHECK, model.step)
            model.sendAgain()
            assertEquals(BookingStep.MANAGE, model.step)
            assertEquals(BookingChangeDecision.Allowed, model.decision)
        }
    }

    @Test fun a_refused_cancellation_goes_back_and_reads_the_state_again() {
        backend.onCancel = { DataResult.Failure(DataError.ServerMessage("Troppo tardi")) }
        val model = cancelling()
        backend.calls.clear()
        model.confirmCancel()
        assertEquals(BookingStep.MANAGE, model.step)
        assertEquals("Troppo tardi", assertIs<SendProblem.Refused>(model.problem).serverText)
        assertEquals(listOf("cancel", "existing", "decision"), backend.calls)
        assertFalse(backend.bookingUnsure)
    }

    @Test fun what_the_province_forbids_cannot_be_started() {
        for (decision in listOf(BookingChangeDecision.NotAllowed, BookingChangeDecision.TooLate(3, null))) {
            backend.onDecision = { DataResult.Success(decision) }
            val model = model()
            model.move()
            model.toCancel()
            assertEquals(BookingStep.MANAGE, model.step)
        }
    }

    @Test fun an_answer_about_another_appointment_changes_nothing() {
        val other = BookingKey("12", "99")
        val day = Samples.next.date
        for (answer in listOf(booking(day!!.plusDays(1), old.key), booking(day.plusDays(1), other), booking(null, other), null)) {
            backend.onExisting = { DataResult.Success(answer) }
            assertEquals(BookingChangeDecision.NotAllowed, model().decision)
        }
        // Stesso giorno, chiave del servizio delle prenotazioni: vale quella, come nel legacy.
        backend.onExisting = { DataResult.Success(booking(day, other)) }
        var asked: BookingTarget? = null
        backend.onCancel = { asked = it; DataResult.Success(Unit) }
        cancelling().confirmCancel()
        assertEquals(other, asked?.key)
    }

    @Test fun without_the_menu_only_a_request_can_be_changed() {
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, mapOf("Prenotazioni" to "1"))) }
        assertEquals(BookingChangeDecision.NotAllowed, model().decision)
        backend.onExisting = { DataResult.Success(booking(null, it.key, ExistingBookingCode.PROPOSAL)) }
        val model = empty().apply { manage(Samples.appointment(LocalDate.of(2027, 1, 14), AppointmentType.PROPOSAL)) }
        assertEquals(BookingChangeDecision.Allowed, model.decision)
    }

    @Test fun back_from_the_move_returns_to_the_appointment() {
        backend.onTypes = { done(listOf(backend.type, BookingOption("Plasma", BookingId.of("2")))) }
        val model = model()
        model.move()
        model.choose(model.question!!, backend.type)
        assertTrue(model.back())
        assertEquals(Ask.TYPE, model.question?.ask)
        assertTrue(model.back())
        assertEquals(BookingStep.MANAGE, model.step)
        assertNull(model.replacing)
        assertFalse(model.back())
    }

    @Test fun the_booking_that_blocks_a_new_one_can_be_managed() {
        backend.onTypes = { DataResult.Success(BookingOutcome.AlreadyExists(booking(LocalDate.of(2027, 1, 14), old.key))) }
        val model = empty().apply { start() }
        model.manageExisting()
        assertEquals(BookingStep.MANAGE, model.step)
        assertEquals(BookingChangeDecision.Allowed, model.decision)
        assertFalse("existing" in backend.calls)
        assertFalse(model.canManage(booking(null, old.key, ExistingBookingCode.CONVOCATION)))
        assertFalse(model.canManage(booking(null, null)))
    }

    private fun moving() = model().apply {
        move()
        pickDay(saturday)
        pickSlot(slots!![0])
        toSummary()
        read = true
    }

    @Test fun an_uncertain_move_is_sent_once_and_never_becomes_a_booking() {
        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.Timeout) }
        val model = moving()
        model.confirm()
        model.confirm()
        model.retry()
        assertEquals(SendProblem.Unsure, model.problem)
        assertEquals(1, count("book"))
        assertEquals(old, backend.replaced.last())
        assertTrue(backend.bookingUnsure)
        // Da "Dona" si dichiara che si prenota da capo, dall'agenda si torna all'appuntamento.
        model.start()
        assertEquals(BookingStep.CHECK, model.step)
        assertTrue(model.checkLeadsToNew)
        model.manage(Samples.next)
        assertEquals(BookingStep.CHECK, model.step)
        assertFalse(model.checkLeadsToNew)
        model.sendAgain()
        assertEquals(BookingStep.MANAGE, model.step)
        assertEquals(1, count("book"))
    }

    @Test fun a_refused_move_is_still_a_move() {
        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.ServerMessage("Orario occupato")) }
        val model = moving()
        model.confirm()
        assertEquals(BookingStep.PICK, model.step)
        assertEquals(old, model.replacing)
        assertEquals(1, count("book"))
        assertFalse(backend.bookingUnsure)
        assertEquals(1, changed)
        model.pickSlot(model.slots!![0])
        model.toSummary()
        assertFalse(model.mayConfirm)
    }

    @Test fun a_move_that_finds_a_booking_offers_to_manage_it() {
        backend.onBook = { _, _, _ -> DataResult.Success(BookingOutcome.AlreadyExists(booking(Samples.next.date, old.key))) }
        val model = moving()
        model.confirm()
        assertTrue(model.existingAfterSend)
        model.manageExisting()
        assertEquals(BookingStep.MANAGE, model.step)
        assertNull(model.replacing)
        assertEquals(1, count("book"))
    }

    @Test fun the_tick_does_not_survive_going_back() {
        val model = cancelling()
        assertTrue(model.back())
        model.toCancel()
        assertEquals(BookingStep.CANCEL, model.step)
        assertFalse(model.mayConfirm)
    }

    @Test fun an_appointment_changed_meanwhile_is_not_touched() {
        for (open in listOf(BookingModel::move, BookingModel::toCancel)) {
            backend.onExisting = { DataResult.Success(booking(Samples.next.date, old.key)) }
            val model = model()
            changed = 0
            backend.onExisting = { DataResult.Success(booking(Samples.next.date!!.plusDays(7), old.key)) }
            open(model)
            assertEquals(BookingStep.MANAGE, model.step)
            assertNull(model.replacing)
            assertTrue(model.gone)
            assertEquals(1, changed)
        }
        assertEquals(0, count("book") + count("cancel"))
    }

    @Test fun nothing_can_be_cancelled_while_the_state_is_being_read() {
        val model = model()
        val gate = CompletableDeferred<Unit>()
        backend.onDecision = { gate.await(); DataResult.Success(BookingChangeDecision.Allowed) }
        model.toCancel()
        model.read = true
        model.confirmCancel()
        assertEquals(0, count("cancel"))
        gate.complete(Unit)
        assertTrue(model.mayConfirm)
    }

    @Test fun a_request_can_be_moved_even_without_the_menu() {
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, mapOf("Prenotazioni" to "1"))) }
        backend.onExisting = { DataResult.Success(booking(null, it.key, ExistingBookingCode.PROPOSAL)) }
        val model = empty().apply { manage(Samples.appointment(LocalDate.of(2027, 1, 14), AppointmentType.PROPOSAL)) }
        model.move()
        assertTrue(model.days.orEmpty().isNotEmpty())
        assertEquals(true, model.replacing?.isProposal)
    }

    @Test fun a_request_just_approved_can_be_changed_even_without_the_menu() {
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, mapOf("Prenotazioni" to "1"))) }
        backend.onExisting = { DataResult.Success(booking(null, it.key, ExistingBookingCode.CONFIRMED_PROPOSAL)) }
        val request = Samples.appointment(LocalDate.of(2027, 1, 14), AppointmentType.PROPOSAL)
        val model = empty().apply { manage(request) }
        model.toCancel()
        assertEquals(BookingStep.CANCEL, model.step)
        model.back()
        model.move()
        assertEquals(BookingStep.PICK, model.step)
        assertEquals(false, model.replacing?.isProposal)
    }
}
