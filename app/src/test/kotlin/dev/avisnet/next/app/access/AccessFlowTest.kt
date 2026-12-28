package dev.avisnet.next.app.access

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.ProvinceConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class AccessFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val backend = FakeBackend()
    private var signedIn = 0

    private fun model(reason: DataError? = null) = AccessModel(
        backend, CoroutineScope(Dispatchers.Main), CoroutineScope(Dispatchers.Main),
        Samples.province.takeIf { reason != null }, reason,
    ) { signedIn++ }

    private fun show(model: AccessModel, dark: Boolean = false) = rule.show(dark) { AccessFlow(model, onAbout = {}) }

    private fun field(label: String) = rule.onNode(hasSetTextAction() and hasText(label))

    private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    private fun walk(prefix: String, dark: Boolean = false) {
        backend.onSelect = { DataResult.Success(ProvinceConfig(1, mapOf("provincePrivacyStatement" to "%3Cp%3ETesto%20di%20prova%3C%2Fp%3E"))) }
        show(model(), dark)
        rule.save("$prefix-scegli")
        rule.onNodeWithText("Modena").performClick()
        field("Cellulare o e-mail").performTextInput("555 0142")
        field("PIN").performTextInput("12345")
        rule.save("$prefix-accesso")
        rule.onNodeWithText("Ricevi il PIN").performScrollTo().performClick()
        rule.save("$prefix-richiedi")
        rule.onNodeWithText("Inviami il PIN").performScrollTo().performClick()
        rule.save("$prefix-richiedi-errori")
        rule.onNodeWithText("Leggi l’informativa").performScrollTo().performClick()
        rule.onNodeWithText("Testo di prova").assertIsDisplayed()
        back()
        field("Nome").performScrollTo().performTextInput("Mario")
        field("Cognome").performScrollTo().performTextInput("Rossi")
        field("Data di nascita").performScrollTo().performTextInput("31011980")
        rule.onNodeWithText("31/01/1980", substring = true).assertExists()
        rule.onNodeWithText("Accetto il trattamento dei dati personali").performScrollTo().performClick()
        rule.save("$prefix-richiedi-pieno")
        rule.onNodeWithText("Inviami il PIN").performScrollTo().performClick()
        rule.onNodeWithText("PIN richiesto: arriva per SMS o e-mail.").assertExists()
        rule.save("$prefix-pin-richiesto")
    }

    @Test fun from_the_list_to_the_requested_pin() = walk("access")

    @Test fun dark() = walk("access-dark", dark = true)

    @Test @Config(qualifiers = "+w360dp-h640dp") fun narrow() = walk("access-360")

    @Test fun large_text() {
        RuntimeEnvironment.setFontScale(2f)
        walk("access-font2")
    }

    @Test fun a_repeated_id_in_the_remote_list_does_not_crash() {
        val twice = Samples.tracker(listOf("Modena", "Parma")).let { it.copy(info = it.info.copy(provinces = it.info.provinces.map { p -> p.copy(id = "7") })) }
        backend.onProvinces = { DataResult.Success(twice) }
        show(model())
        rule.onNode(hasText("Modena")).assertExists()
        rule.onNode(hasText("Parma")).assertExists()
    }

    @Test fun search_and_back() {
        show(model())
        rule.onNode(hasSetTextAction()).performTextInput("mod")
        rule.onNodeWithText("Modena").assertIsDisplayed()
        rule.onNodeWithText("Bergamo").assertDoesNotExist()
        rule.onNodeWithText("Modena").performClick()
        rule.onNodeWithText("Entra con il tuo PIN").assertExists()
        back()
        rule.onNodeWithText("Modena").assertIsDisplayed()
    }

    @Test fun a_refused_login_says_why_and_the_eye_works() {
        backend.onLogin = { _, _, _, _ -> DataResult.Failure(DataError.LoginRejected(null)) }
        show(model(DataError.SessionExpired("Il PIN è scaduto.")))
        rule.onNodeWithText("Il PIN è scaduto.", substring = true).assertExists()
        rule.onNodeWithText("Accedi").performScrollTo().performClick()
        rule.onNodeWithText("Scrivi il PIN.").assertExists()
        field("Cellulare o e-mail").performTextInput("555 0142")
        field("PIN").performTextInput("12345")
        rule.onNodeWithContentDescription("Mostra il PIN").performClick()
        rule.onNodeWithText("12345", substring = true).assertExists()
        rule.onNodeWithText("Accedi").performScrollTo().performClick()
        rule.onNodeWithText("PIN o dati non corretti.").assertExists()
        rule.onNodeWithText("12345", substring = true).assertDoesNotExist()
        rule.save("access-scaduta")
    }

    @Test fun a_running_login_disables_the_button_and_holds_back() {
        backend.onLogin = { _, _, _, _ -> CompletableDeferred<Nothing>().await() }
        val model = model()
        show(model)
        rule.onNodeWithText("Modena").performClick()
        field("Cellulare o e-mail").performTextInput("555 0142")
        field("PIN").performTextInput("12345")
        rule.onNodeWithText("Accedi").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Caricamento in corso").assertExists()
        back()
        rule.onNodeWithText("Entra con il tuo PIN").assertExists()
    }

    @Test fun errors_and_blocks_of_the_list() {
        backend.onProvinces = { DataResult.Failure(DataError.Offline) }
        show(model())
        rule.onNodeWithText("Non riusciamo a collegarci").assertExists()
        rule.save("access-senza-rete")
        backend.onProvinces = { DataResult.Failure(DataError.UpdateRequired(2000)) }
        rule.onNodeWithText("Riprova").performScrollTo().performClick()
        rule.onNodeWithText("Serve una versione più recente").assertExists()
        rule.onNodeWithText("Qual è", substring = true).assertDoesNotExist()
        rule.save("access-blocco")
        backend.onProvinces = { DataResult.Success(Samples.tracker()) }
        rule.onNodeWithText("Riprova").performClick()
        rule.onNodeWithText("Modena").assertExists()
    }
}
