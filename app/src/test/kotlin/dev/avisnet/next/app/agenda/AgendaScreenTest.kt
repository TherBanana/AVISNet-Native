package dev.avisnet.next.app.agenda

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.AppointmentPage
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.Appointment
import dev.avisnet.next.protocol.AppointmentDirection
import dev.avisnet.next.protocol.AppointmentType
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class AgendaScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 12, 22)
    private val backend = FakeBackend()

    private fun answer(upcoming: List<Appointment>, past: List<Appointment> = Samples.past, total: Int = past.size) {
        backend.onAppointments = {
            DataResult.Success(
                if (it == AppointmentDirection.UPCOMING) AppointmentPage(upcoming, upcoming.size) else AppointmentPage(past, total),
            )
        }
    }

    private val managed = mutableListOf<Appointment>()

    private fun show(dark: Boolean = false): DonorModel {
        val model = DonorModel(backend, CoroutineScope(Dispatchers.Main), {}, CoroutineScope(Dispatchers.Main))
        rule.show(dark) { Agenda(model, PaddingValues(), today, onManage = { managed += it }) }
        return model
    }

    private fun text(value: String) = rule.onNodeWithText(value, substring = true)

    private fun scrollTo(value: String) =
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(value, substring = true))

    private fun absent(value: String) = rule.onAllNodesWithText(value, substring = true, ignoreCase = true).assertCountEquals(0)

    @Test fun only_what_can_be_changed_opens_the_appointment() {
        val later = Samples.appointment(LocalDate.of(2027, 4, 20), activity = "Plasma")
        val exams = Samples.appointment(LocalDate.of(2027, 5, 6), AppointmentType.EXAMS, activity = "Esami di controllo")
        answer(listOf(Samples.next, later, exams), total = 0)
        show()
        text("Sposta o cancella").performClick()
        scrollTo("Plasma")
        text("Plasma").performClick()
        scrollTo("maggio 2027")
        text("maggio 2027").assertHasNoClickAction()
        assertEquals(listOf(Samples.next, later), managed)
        rule.save("agenda-gestisci")
    }

    @Test fun exams_open_only_where_the_province_books_them() {
        backend.menu = backend.menu.copy(examBooking = true)
        val exams = Samples.appointment(LocalDate.of(2027, 5, 6), AppointmentType.EXAMS, activity = "Esami di controllo")
        answer(listOf(exams), total = 0)
        show()
        text("Sposta o cancella").performClick()
        assertEquals(listOf(exams), managed)
    }

    @Test fun a_convocation_cannot_be_moved() {
        answer(listOf(Samples.appointment(LocalDate.of(2027, 1, 14), AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT)), total = 0)
        show()
        absent("Sposta")
    }

    @Test fun the_next_appointment_and_the_past_ones() {
        answer(listOf(Samples.next), total = 8)
        show()
        for (value in listOf("14", "giovedì", "gennaio 2027", "Ore 8:30, sangue intero", "Centro Trasfusionale", "Confermata")) {
            text(value).assertIsDisplayed()
        }
        text("Passati").assertIsDisplayed()
        rule.save("agenda-chiaro")
        scrollTo("e altri 5 più vecchi")
        text("Esami di controllo").assertIsDisplayed()
        absent("null")
    }

    @Test fun a_day_already_gone_is_not_upcoming() {
        answer(listOf(Samples.appointment(today.minusDays(1), activity = "Vecchio"), Samples.next), past = emptyList())
        show()
        text("gennaio 2027").assertIsDisplayed()
        absent("Vecchio")
        absent("Passati")
    }

    @Test fun a_past_appointment_without_a_donation_says_so() {
        answer(listOf(Samples.next), past = listOf(Samples.appointment(LocalDate.of(2026, 6, 24), past = true, activity = "Sangue")) + Samples.past)
        show()
        scrollTo("Nessuna donazione registrata")
        rule.onAllNodesWithText("Nessuna donazione registrata", substring = true).assertCountEquals(1)
        rule.save("agenda-senza-donazione")
    }

    @Test fun a_convocation_still_to_fix_stays_after_the_real_appointments() {
        val old = Samples.appointment(today.minusDays(9), AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT, activity = "Plasma")
        answer(listOf(old, Samples.next), past = emptyList())
        show()
        text("Confermata").assertIsDisplayed()
        scrollTo("Contatta la tua Avis per fissarlo")
    }

    @Test fun other_types_say_their_state_and_missing_fields_leave_no_null() {
        val bare = Appointment(null, AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT, false, null, null, null, null, false, false, false, null, null)
        answer(
            listOf(
                bare,
                Samples.appointment(LocalDate.of(2027, 2, 3), AppointmentType.PROPOSAL, activity = "Plasma"),
                Samples.appointment(null, AppointmentType.WAITING_LIST, activity = null, time = null),
            ),
            past = listOf(bare),
        )
        show()
        text("Data da definire").assertIsDisplayed()
        text("Contatta la tua Avis per fissarlo").assertIsDisplayed()
        scrollTo("In attesa di conferma")
        scrollTo("In lista d’attesa")
        scrollTo("Passati")
        absent("null")
    }

    @Test fun no_upcoming_appointment_is_a_gentle_empty_state() {
        answer(emptyList())
        show()
        text("Nessun appuntamento in programma").assertIsDisplayed()
        rule.save("agenda-vuota")
    }

    @Test fun one_failed_read_does_not_hide_the_other() {
        backend.onAppointments = {
            if (it == AppointmentDirection.UPCOMING) DataResult.Failure(DataError.Offline) else DataResult.Success(AppointmentPage(Samples.past, 3))
        }
        show()
        text("Non riusciamo a collegarci").assertIsDisplayed()
        scrollTo("Esami di controllo")
    }

    @Test fun both_failed_reads_show_one_error_and_retry_reads_again() {
        backend.onAppointments = { DataResult.Failure(DataError.Offline) }
        show()
        rule.onAllNodesWithText("Non riusciamo a collegarci").assertCountEquals(1)
        rule.save("agenda-offline")
        answer(listOf(Samples.next))
        text("Riprova").performClick()
        text("gennaio 2027").assertIsDisplayed()
    }

    @Test fun old_data_stays_with_a_notice_when_the_refresh_fails() {
        answer(listOf(Samples.next))
        val model = show()
        text("gennaio 2027").assertIsDisplayed()
        backend.onAppointments = { DataResult.Failure(DataError.Offline) }
        rule.runOnIdle { model.upcoming.refresh() }
        text("Dati non aggiornati").assertIsDisplayed()
        text("gennaio 2027").assertIsDisplayed()
    }

    @Test fun dark() {
        answer(listOf(Samples.next, Samples.appointment(LocalDate.of(2027, 4, 20), AppointmentType.PROPOSAL)))
        show(dark = true)
        rule.save("agenda-scuro")
    }

    @Test @Config(qualifiers = "+w360dp-h640dp")
    fun large_text_on_a_narrow_screen() {
        RuntimeEnvironment.setFontScale(2f)
        answer(listOf(Samples.next, Samples.appointment(LocalDate.of(2027, 4, 20), AppointmentType.PROPOSAL)), total = 8)
        show()
        rule.save("agenda-grande")
        scrollTo("Poi")
        rule.save("agenda-grande-righe")
        scrollTo("e altri 5 più vecchi")
        rule.save("agenda-grande-fondo")
    }
}
