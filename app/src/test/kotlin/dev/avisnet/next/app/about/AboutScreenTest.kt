package dev.avisnet.next.app.about

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.AppModel
import dev.avisnet.next.app.AvisApp
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.release
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.TransportException
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class AboutScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val backend = FakeBackend()
    private val notes = "- Pagina con le informazioni sull'app.\n- Controllo delle nuove versioni."

    private fun about(dark: Boolean = false) = rule.show(dark) { AboutScreen(backend.updates) {} }
    private fun opened(): String? = shadowOf(rule.activity).nextStartedActivity?.also { assertEquals(Intent.ACTION_VIEW, it.action) }?.dataString

    @Test fun the_links_open_the_project() {
        about()
        rule.save("about")
        val links = mapOf(
            "Autore" to AppLinks.AUTHOR,
            "Codice su GitHub" to AppLinks.SOURCE,
            "Documentazione" to AppLinks.DOCS,
            "Segnala un problema" to AppLinks.ISSUES,
            "Sicurezza e privacy" to AppLinks.PRIVACY,
            "Licenza" to AppLinks.LICENSE,
        )
        for ((label, address) in links) {
            rule.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals(address, opened(), label)
        }
        rule.save("about-scrolled")
        assertEquals(emptyList(), backend.calls)
    }

    @Test fun a_new_release_shows_its_notes_and_its_page() {
        backend.onLatestRelease = { release("0.12.0", notes) }
        about(dark = true)
        rule.onNodeWithText("Controlla ora").performClick()
        rule.onNodeWithText("È disponibile la versione 0.12.0.").assertIsDisplayed()
        rule.save("about-update")
        rule.onNodeWithText("Apri la pagina su GitHub").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("https://github.com/TherBanana/AVISNet-Native/releases/tag/v0.12.0", opened())
    }

    @Test fun it_says_when_there_is_nothing_new_or_no_answer() {
        about()
        rule.onNodeWithText("Controlla ora").performClick()
        rule.onNodeWithText("Hai già l’ultima versione.").assertIsDisplayed()
        backend.onLatestRelease = { throw TransportException(null, "rete") }
        rule.onNodeWithText("Controlla ora").performClick()
        rule.onNodeWithText("Il controllo non è riuscito. Riprova più tardi.").assertIsDisplayed()
    }

    @Test fun the_daily_check_is_off_until_turned_on() {
        about()
        rule.onNode(isToggleable()).performScrollTo().assertIsOff().performClick()
        rule.onNode(isToggleable()).assertIsOn()
        assertEquals(listOf("release"), backend.calls)
    }

    @Test fun reachable_before_signing_in() {
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        rule.show { AvisApp(model) { false } }
        rule.onNodeWithText("Informazioni sull’app").performScrollTo().performClick()
        rule.onNodeWithText("Il progetto").performScrollTo().assertIsDisplayed()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Modena").assertIsDisplayed()
    }

    @Test fun the_card_tells_a_new_release_once() {
        backend.onCurrentProvince = { DataResult.Success(Samples.province) }
        backend.onLatestRelease = { release("0.12.0", notes) }
        runBlocking { backend.updates.check() }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        rule.show { AvisApp(model) { false } }
        rule.onNodeWithText("C’è una nuova versione").assertIsDisplayed()
        rule.onNodeWithText("Vedi").performClick()
        rule.onNodeWithText("Controlla ora").assertExists()
        rule.onNodeWithContentDescription("Indietro").performClick()
        rule.onNodeWithText("C’è una nuova versione").assertDoesNotExist()
    }
}
