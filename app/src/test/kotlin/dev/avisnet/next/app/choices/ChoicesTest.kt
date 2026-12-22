package dev.avisnet.next.app.choices

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.ChoiceRules
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.Tesserino
import dev.avisnet.next.protocol.ConvocationType
import dev.avisnet.next.protocol.DonorAvailability
import dev.avisnet.next.protocol.PersonalChoices
import java.time.DayOfWeek
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChoicesTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Il server finto: tiene i valori e li restituisce alla rilettura. */
    private var choices = PersonalChoices(false, true, false, true, "POSTA", false, false)
    private var availability = DonorAvailability(setOf(DayOfWeek.SATURDAY), ConvocationType.SMS, "SMS", null, "CENTRO DI PROVA", null)
    private val errors = mutableListOf<DataError>()
    private var backs = 0
    private val backend = FakeBackend().apply {
        menu = menu.copy(choices = ChoiceRules(true, true, true, true, true, true, true, true, true, true, true))
        onCard = { DataResult.Success(Samples.card().let { Tesserino(it.profile.copy(choices = choices, availability = availability), it.sectionName) }) }
        onChoice = { on ->
            choices = choices.copy(sendReport = on)
            DataResult.Success(Unit)
        }
        onAvailability = { days, contact ->
            availability = availability.copy(days = days, convocationType = contact)
            DataResult.Success(Unit)
        }
    }
    private val model by lazy { DonorModel(backend, CoroutineScope(Dispatchers.Main), { errors += it }, CoroutineScope(Dispatchers.Main)) }
    private val writes get() = backend.calls.filter { it.startsWith("set") }

    private fun tap(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performClick()
        rule.waitForIdle()
    }
    private fun paper() = rule.onNode(isToggleable() and hasText("Ricevi il referto cartaceo"))
    private fun openChoices() = rule.show { ChoicesScreen(model) { backs++ } }
    private fun openAvailability() = rule.show { AvailabilityScreen(model) { backs++ } }

    @Test fun a_choice_is_sent_only_after_the_confirmation() {
        openChoices()
        rule.save("choices-light")
        paper().performClick()
        assertEquals(emptyList(), writes)
        rule.onNodeWithText("Ricevere il referto cartaceo?").assertIsDisplayed()
        tap("Annulla")
        paper().assertIsOff()
        paper().performClick()
        tap("Salva")
        assertEquals(listOf("setPaperReport(true)"), writes)
        paper().assertIsOn()
        rule.onNodeWithText("Modifica salvata.").assertIsDisplayed()
    }

    @Test fun after_a_lost_answer_the_reread_profile_tells_how_it_went() {
        backend.onChoice = { on ->
            choices = choices.copy(sendReport = on)
            DataResult.Failure(DataError.Timeout)
        }
        openChoices()
        paper().performClick()
        tap("Salva")
        rule.onNodeWithText("Modifica salvata.").assertIsDisplayed()

        backend.onChoice = { DataResult.Failure(DataError.Timeout) }
        paper().performClick()
        tap("Salva")
        rule.onNodeWithText("La modifica non risulta salvata.", substring = true).assertIsDisplayed()
        paper().assertIsOn()
        assertEquals(2, writes.size)
    }

    @Test fun without_an_answer_and_without_a_reread_it_says_so_and_stops() {
        openChoices()
        backend.onChoice = { DataResult.Failure(DataError.Offline) }
        rule.waitForIdle()
        backend.onCard = { DataResult.Failure(DataError.Offline) }
        paper().performClick()
        tap("Salva")
        rule.onNodeWithText("Non sappiamo se la modifica", substring = true).assertIsDisplayed()
        paper().assertIsNotEnabled()

        // Torna la rete: rileggendo si scopre com'era andata.
        choices = choices.copy(sendReport = true)
        backend.onCard = { DataResult.Success(Samples.card().let { Tesserino(it.profile.copy(choices = choices), it.sectionName) }) }
        tap("Riprova")
        rule.onNodeWithText("Modifica salvata.").assertIsDisplayed()
        assertEquals(1, writes.size)
    }

    @Test fun a_refusal_shows_the_text_of_the_server_and_an_expired_session_asks_the_pin() {
        openChoices()
        backend.onChoice = { DataResult.Failure(DataError.ServerMessage("Non consentito")) }
        paper().performClick()
        tap("Salva")
        rule.onNodeWithText("Non consentito").assertIsDisplayed()
        backend.onChoice = { DataResult.Failure(DataError.SessionExpired(null)) }
        paper().performClick()
        tap("Salva")
        rule.waitForIdle()
        assertEquals(1, errors.size)
    }

    @Test fun a_server_error_after_saving_is_not_a_refusal() {
        backend.onChoice = { on ->
            choices = choices.copy(sendReport = on)
            DataResult.Failure(DataError.ServerMessage(null))
        }
        openChoices()
        paper().performClick()
        tap("Salva")
        rule.onNodeWithText("Modifica salvata.").assertIsDisplayed()
    }

    @Test fun a_confirmation_left_open_is_dropped_and_the_profile_is_read_again() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        rule.show { if (shown.value) AvailabilityScreen(model) {} }
        tap("Lunedì")
        rule.onNodeWithText("Salva").performScrollTo().performClick()
        rule.onNodeWithText("Salvare la disponibilità?").assertIsDisplayed()
        rule.runOnIdle { shown.value = false }
        // Intanto la sezione cambia il contatto e toglie il sabato.
        availability = availability.copy(days = setOf(DayOfWeek.FRIDAY), convocationType = ConvocationType.LETTER)
        rule.runOnIdle { shown.value = true }
        rule.onNodeWithText("Salvare la disponibilità?").assertDoesNotExist()
        rule.onNodeWithText("Salva").performScrollTo().performClick()
        rule.runOnIdle { (model.choices.asking as Change.Availability).let { assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY) to ConvocationType.LETTER, it.days to it.contact) } }
    }

    @Test fun an_outcome_that_comes_late_stays_on_its_page() {
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        backend.onAvailability = { _, _ -> hold.await(); DataResult.Failure(DataError.Timeout) }
        openAvailabilityModel()
        openChoices()
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        rule.onNodeWithText("La modifica non risulta salvata.", substring = true).assertDoesNotExist()
        rule.runOnIdle { assertEquals(Outcome.NotSaved, model.choices.outcomeFor(availability = true)) }
    }

    /** Una disponibilita' inviata, e la pagina chiusa prima della risposta. */
    private fun openAvailabilityModel() {
        model.choices.ask(Change.Availability(setOf(DayOfWeek.MONDAY), ConvocationType.SMS))
        model.choices.sendChange()
        model.choices.leave()
    }

    @Test fun what_cannot_be_changed_has_no_switch() {
        backend.menu = backend.menu.copy(choices = ChoiceRules(paperReport = true, waivesMerits = true, editWaivesMerits = true))
        openChoices()
        rule.onAllNodes(isToggleable()).assertCountEquals(1)
        rule.onNodeWithText("Quello che qui non si può cambiare lo cambia la tua sezione.").assertIsDisplayed()
        rule.onNodeWithText("Privacy giornalino").assertDoesNotExist()
    }

    @Test fun a_build_without_writes_only_shows() {
        backend.choicesEnabled = false
        openAvailability()
        rule.onNodeWithText("Sabato").assertIsDisplayed()
        rule.onNodeWithText("In questa versione dell’app le modifiche sono spente.").assertIsDisplayed()
        rule.onNodeWithText("Salva").assertDoesNotExist()
    }

    @Test fun the_availability_is_saved_whole() {
        openAvailability()
        rule.onNodeWithText("Salva").performScrollTo().assertIsNotEnabled()
        tap("Lunedì")
        tap("E-mail")
        rule.save("availability-light")
        rule.onNodeWithText("Salva").performScrollTo().performClick()
        assertEquals(emptyList(), writes)
        rule.save("availability-confirm")
        rule.runOnIdle { (model.choices.asking as Change.Availability).let { assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY) to ConvocationType.EMAIL, it.days to it.contact) } }
        rule.runOnIdle { model.choices.sendChange() }
        rule.waitForIdle()
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY), availability.days)
        assertEquals(ConvocationType.EMAIL, availability.convocationType)
        rule.onNodeWithText("Modifica salvata.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Salva").performScrollTo().assertIsNotEnabled()
    }

    @Test fun leaving_with_changes_asks_first() {
        openAvailability()
        tap("Lunedì")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(0, backs)
        tap("Esci senza salvare")
        assertEquals(1, backs)
        assertEquals(emptyList(), writes)
    }

    @Test fun an_unknown_contact_is_never_made_up() {
        availability = availability.copy(convocationType = null, convocationDescription = null)
        openAvailability()
        tap("Lunedì")
        rule.onNodeWithText("Salva").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Per salvare scegli anche come contattarti.").assertExists()
    }

    @Test fun an_unknown_contact_that_cannot_be_chosen_leaves_the_days_as_they_are() {
        availability = availability.copy(convocationType = null, convocationDescription = null)
        backend.menu = backend.menu.copy(choices = ChoiceRules(availability = true, editDays = true))
        rule.show(dark = true) { AvailabilityScreen(model) {} }
        rule.onNodeWithText("Sabato").assertIsDisplayed()
        rule.onNodeWithText("Salva").assertDoesNotExist()
        rule.save("availability-dark")
    }
}
