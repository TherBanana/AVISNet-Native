package dev.avisnet.next.app.card

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.LogoutState
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.ChoiceRules
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.DonationPage
import dev.avisnet.next.data.ProvinceMenu
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class CardScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val backend = FakeBackend()
    private val model by lazy { DonorModel(backend, CoroutineScope(Dispatchers.Main), {}, CoroutineScope(Dispatchers.Main)) }
    private val clicks = mutableListOf<String>()

    private var today = LocalDate.of(2026, 12, 22)

    @Composable
    private fun Card() = CardScreen(model, PaddingValues(), { clicks += "code" }, { clicks += "history" }, { clicks += "profile" }, { clicks += "agenda" }, { clicks += it.name }, today)

    @Composable
    private fun Scaled(scale: Float, content: @Composable () -> Unit) {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density, scale), content = content)
    }

    @Test fun card_shows_data_and_navigates() {
        rule.show { Card() }
        rule.onNodeWithText("23 donazioni").assertIsDisplayed()
        rule.onNodeWithContentDescription("Gruppo sanguigno zero positivo").assertExists()
        rule.save("card-light")
        rule.onNodeWithText("23 donazioni").performClick()
        rule.onNodeWithContentDescription("Profilo").performClick()
        rule.onNodeWithContentDescription("Mostra il codice a barre grande").performClick()
        rule.onNodeWithText("giovedì, gennaio").performScrollTo().performClick()
        rule.onNodeWithText("Esami").performScrollTo().performClick()
        rule.onNodeWithText("Sospensioni").performScrollTo().performClick()
        rule.onNodeWithText("Benemerenze").performScrollTo().performClick()
        rule.onNodeWithText("La mia sezione").performScrollTo().performClick()
        assertEquals(listOf("history", "profile", "code", "agenda", "EXAMS", "SUSPENSIONS", "MERITS", "SECTION"), clicks)
        rule.save("card-light-scrolled")
    }

    @Test fun card_dark() {
        rule.show(dark = true) { Card() }
        rule.save("card-dark")
    }

    @Test fun card_large_font() {
        rule.show { Scaled(2f) { Card() } }
        rule.save("card-large")
        rule.onNodeWithText("Ultima donazione: 1 ottobre 2026").performScrollTo()
        rule.save("card-large-scrolled")
    }

    @Test @Config(qualifiers = "+w360dp-h640dp")
    fun card_narrow_with_long_name_and_many_donations() {
        backend.onCard = { DataResult.Success(Samples.card("MARIA VITTORIA ALESSANDRA", "DE LUCA D'ANGELO", 237, group = "AB", rh = "NEG")) }
        rule.show { Card() }
        rule.onNodeWithText("237 donazioni").assertExists()
        rule.save("card-narrow")
    }

    @Test fun card_without_donations_and_appointment() {
        backend.onCard = { DataResult.Success(Samples.card(total = 0)) }
        backend.onNext = { DataResult.Success(null) }
        rule.show { Card() }
        rule.onNodeWithText("La tua prima donazione ti aspetta.").assertExists()
        rule.onNodeWithText("Nessun appuntamento in programma.").assertExists()
        rule.save("card-empty")
    }

    @Test fun a_day_already_gone_is_not_the_next_donation() {
        today = LocalDate.of(2027, 1, 15)
        rule.show { Card() }
        rule.onNodeWithText("Nessun appuntamento in programma.").assertExists()
        rule.onNodeWithText("giovedì, gennaio").assertDoesNotExist()
    }

    @Test fun next_appointment_error_stays_in_its_section() {
        backend.onNext = { DataResult.Failure(DataError.Offline) }
        rule.show { Card() }
        rule.onNodeWithText("23 donazioni").assertExists()
        backend.onNext = { DataResult.Success(Samples.next) }
        rule.onNodeWithText("Riprova").performScrollTo().performClick()
        rule.onNodeWithText("giovedì, gennaio").assertExists()
    }

    @Test fun a_province_can_hide_the_other_pages() {
        backend.menu = ProvinceMenu(exams = false, suspensions = false, merits = true, section = true)
        rule.show { Card() }
        rule.onNodeWithText("Ultima donazione: 1 ottobre 2026").assertExists()
        rule.onNodeWithText("Esami").assertDoesNotExist()
        rule.onNodeWithText("Sospensioni").assertDoesNotExist()
        rule.onNodeWithText("Benemerenze").assertExists()
    }

    @Test fun card_loading() {
        backend.onCard = { awaitCancellation() }
        rule.show { Card() }
        rule.onNodeWithContentDescription("Caricamento in corso").assertExists()
        rule.save("card-loading")
    }

    @Test fun card_missing_keeps_the_profile_reachable() {
        backend.onCard = { DataResult.Success(null) }
        rule.show { Card() }
        rule.onNodeWithText("Donatore non trovato").assertExists()
        rule.onNodeWithText("Profilo").performClick()
        assertEquals(listOf("profile"), clicks)
    }

    @Test fun card_error_can_be_retried() {
        backend.onCard = { DataResult.Failure(DataError.Offline) }
        rule.show { Card() }
        rule.save("card-error")
        backend.onCard = { DataResult.Success(Samples.card()) }
        rule.onNodeWithText("Riprova").performClick()
        rule.onNodeWithText("23 donazioni").assertExists()
    }

    @Test fun code_screen_brightens_and_restores() {
        var shown by mutableStateOf(true)
        rule.show(dark = true) { if (shown) CodeScreen(model) { clicks += "close" } }
        rule.onNodeWithText("RSSMRA80A31H501Z").assertExists()
        val window = rule.activity.window
        assertEquals(1f, window.attributes.screenBrightness)
        assertEquals(true, window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        rule.save("code")
        rule.onNodeWithContentDescription("Chiudi").performClick()
        assertEquals(listOf("close"), clicks)
        shown = false
        rule.waitForIdle()
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, window.attributes.screenBrightness)
        assertEquals(0, window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    @Test fun status_icons_are_light_only_while_the_card_is_visible() {
        var shown by mutableStateOf(true)
        val window = rule.activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        // Come nell'app col tema chiaro: icone scure.
        rule.runOnUiThread { controller.isAppearanceLightStatusBars = true }
        rule.show { if (shown) Card() }
        rule.waitForIdle()
        assertEquals(false, controller.isAppearanceLightStatusBars)
        shown = false
        rule.waitForIdle()
        assertEquals(true, controller.isAppearanceLightStatusBars)
    }

    @Test @Config(qualifiers = "+land")
    fun code_screen_in_landscape_is_not_rotated() {
        rule.show { CodeScreen(model) {} }
        rule.onNodeWithText("Mario Rossi").assertIsDisplayed()
        rule.save("code-land")
    }

    @Test fun history_expands_a_year() {
        rule.show { HistoryScreen(model) {} }
        rule.onNodeWithText("donazioni\ndal 2020").assertExists()
        rule.save("history")
        val row = rule.onNode(hasText("2026") and hasClickAction())
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Compresso"))
        row.performClick()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Espanso"))
        rule.onNodeWithText("1 ottobre 2026").assertExists()
        rule.save("history-open")
    }

    @Test fun history_with_older_rows_claims_no_start_year() {
        backend.onDonations = { DataResult.Success(DonationPage(Samples.donations.take(2), 150)) }
        rule.show(dark = true) { Scaled(2f) { HistoryScreen(model) {} } }
        rule.onNodeWithText("donazioni").assertExists()
        rule.save("history-large")
    }

    @Test fun history_empty() {
        backend.onDonations = { DataResult.Success(DonationPage(emptyList(), 0)) }
        rule.show { HistoryScreen(model) {} }
        rule.onNodeWithText("Ancora nessuna donazione").assertExists()
    }

    @Test fun profile_asks_before_logging_out() {
        rule.show { ProfileScreen(model, LogoutState.IDLE, { clicks += "logout" }, {}, {}) {} }
        rule.onNodeWithText("0 Rh positivo").assertExists()
        rule.save("profile")
        rule.onNodeWithText("Esci").performScrollTo().performClick()
        rule.onNodeWithText("Annulla").performClick()
        assertEquals(emptyList(), clicks)
        rule.onNodeWithText("Esci").performClick()
        rule.onNode(hasText("Esci") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf("logout"), clicks)
    }

    @Test fun the_profile_opens_the_choices_only_if_the_province_has_them() {
        backend.menu = backend.menu.copy(choices = ChoiceRules(paperReport = true, availability = true))
        rule.show { ProfileScreen(model, LogoutState.IDLE, {}, { clicks += it.name }, {}) {} }
        rule.onNodeWithText("Scelte personali").performScrollTo().performClick()
        rule.onNodeWithText("Disponibilità").performScrollTo().performClick()
        assertEquals(listOf("CHOICES", "AVAILABILITY"), clicks)
        rule.save("profile-choices")
    }

    @Test fun profile_failed_logout_offers_retry_even_without_data() {
        backend.onCard = { DataResult.Failure(DataError.Offline) }
        rule.show(dark = true) { ProfileScreen(model, LogoutState.FAILED, { clicks += "logout" }, {}, {}) {} }
        rule.onNodeWithText("L’uscita non è riuscita: i dati di accesso sono ancora su questo telefono.").performScrollTo().assertIsDisplayed()
        rule.save("profile-failed")
        rule.onAllNodes(hasText("Riprova") and hasClickAction())[1].performScrollTo().performClick()
        assertEquals(listOf("logout"), clicks)
    }
}
