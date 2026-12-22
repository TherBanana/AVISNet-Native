package dev.avisnet.next.app.booking

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.done
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.AppointmentType
import dev.avisnet.next.protocol.BookingChoice
import dev.avisnet.next.protocol.BookingConfirmation
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingStatus
import dev.avisnet.next.protocol.BookingTarget
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.ProvinceConfig
import java.io.File
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExamBookingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val department = BookingOption("CARDIOLOGIA", BookingId.of("3"))
    private var flags = mapOf("AbilitaPrenotazioneEventiSanitari" to "1", "MessaggioPreConfermaPrenotazione" to "Mangia%20prima%20di%20donare")
    private var booked: BookingChoice? = null
    private val backend = FakeBackend().apply {
        onCurrentProvince = { DataResult.Success(Samples.province) }
        onConfig = { DataResult.Success(ProvinceConfig(1, flags)) }
        onTypes = { done(listOf(department, BookingOption("ANALISI DEL SANGUE", BookingId.of("4")))) }
        onBook = { choice, _, _ -> booked = choice; done(BookingConfirmation(BookingStatus.CONFIRMED, null)) }
        onExisting = { DataResult.Success(ExistingBooking(ExistingBookingCode.MOBILE, "", "testo", LocalDate.of(2027, 1, 14), it.key, null, BookingKind.EXAMS, department)) }
    }
    private val exams = Samples.appointment(LocalDate.of(2027, 1, 14), AppointmentType.EXAMS, activity = "Esami di controllo")

    private fun model(scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined)) = BookingModel(backend, scope, scope, {}, {}, {})

    @Test fun the_screens_talk_about_exams() {
        val model = model(CoroutineScope(Dispatchers.Main)).apply { start(BookingKind.EXAMS) }
        rule.show { BookingScreen(model, {}, {}) }
        rule.onNodeWithText("Cosa ti serve?").assertIsDisplayed()
        rule.save("exam-booking-what")
        rule.onNodeWithText("Cardiologia").performClick()
        rule.onNodeWithText("Quando vuoi andare?").assertIsDisplayed()
        rule.onNodeWithContentDescription("giovedì 14 gennaio").performScrollTo().performClick()
        rule.onNodeWithText("8:30").performScrollTo().performClick()
        rule.onNodeWithText("Continua: 14 gennaio, 8:30").performClick()
        // Il messaggio per i donatori non c'e', la conferma si'.
        rule.onNodeWithText("Giorno, ora e sede sono giusti").performScrollTo().performClick()
        rule.save("exam-booking-summary")
        assertEquals(null, booked)
        rule.onNodeWithText("Prenota gli esami").performClick()
        rule.onNodeWithText("Torna alla tessera").assertIsDisplayed()
        rule.save("exam-booking-done")
        assertEquals(BookingKind.EXAMS to department.id, booked!!.kind to booked!!.type)
        assertEquals(setOf(BookingKind.EXAMS), backend.kinds.toSet())
    }

    @Test fun moving_exams_keeps_the_department_in_both_orders() {
        for (placeFirst in listOf("0", "1")) {
            flags = flags + ("ScambiaPrimiPassaggi" to placeFirst)
            backend.onPlaces = { done(listOf(backend.place, BookingOption("Altra sede", BookingId.of("8", isNumber = true)))) }
            backend.calls.clear()
            backend.replaced.clear()
            val model = model().apply { manage(exams) }
            model.move()
            assertEquals(Ask.PLACE, model.question?.ask)
            model.choose(model.question!!, backend.place)
            model.change(model.questions.single { it.ask == Ask.PLACE })
            assertEquals(department, model.chosen(Ask.TYPE))
            model.choose(model.question!!, backend.place)
            assertTrue(model.days!!.isNotEmpty())
            assertFalse("types" in backend.calls, "il reparto non si sceglie")
            assertEquals(setOf(BookingKind.EXAMS), backend.replaced.map { it?.kind }.toSet())
        }
    }

    @Test fun cancelling_exams_cancels_exams() {
        var asked: BookingTarget? = null
        backend.onCancel = { asked = it; DataResult.Success(Unit) }
        val model = model().apply { manage(exams) }
        model.toCancel()
        model.read = true
        model.confirmCancel()
        assertEquals(BookingKind.EXAMS, asked?.kind)
        model.startAgain()
        assertEquals(BookingKind.EXAMS, model.kind)
        model.start()
        assertEquals(BookingKind.DONATION, model.kind)
    }

    @Test fun an_uncertain_request_for_exams_is_still_about_exams_after_a_restart() {
        val file = File.createTempFile("mark", null).apply { delete() }
        BookingMark(file).apply { kind = BookingKind.EXAMS; raised = true }
        val again = BookingMark(file)
        assertEquals(true to BookingKind.EXAMS, again.raised to again.kind)
        file.writeText("")
        assertEquals(BookingKind.DONATION, BookingMark(file).kind, "il segno delle versioni di prima")
        file.delete()

        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.Timeout) }
        model().apply {
            start(BookingKind.EXAMS)
            choose(question!!, department)
            pickDay(LocalDate.of(2027, 1, 14))
            pickSlot(slots!![0])
            toSummary()
            read = true
            confirm()
        }
        val model = model().apply { ensure() }
        assertEquals(BookingStep.CHECK to BookingKind.EXAMS, model.step to model.kind)
        model.sendAgain()
        assertEquals(BookingKind.EXAMS, model.kind)
    }

    @Test fun where_the_province_has_no_exam_booking_nothing_is_offered() {
        flags = emptyMap()
        val model = model().apply { start(BookingKind.EXAMS) }
        assertTrue(model.rules!!.hidden)
        assertEquals(emptyList(), backend.calls.filter { it == "types" || it == "places" })
        model.manage(exams)
        model.move()
        model.toCancel()
        assertEquals(BookingStep.MANAGE, model.step)
    }
}
