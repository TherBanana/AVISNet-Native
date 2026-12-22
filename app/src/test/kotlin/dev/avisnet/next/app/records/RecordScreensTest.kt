package dev.avisnet.next.app.records

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class RecordScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val backend = FakeBackend()
    private val model by lazy { DonorModel(backend, CoroutineScope(Dispatchers.Main), {}, CoroutineScope(Dispatchers.Main)) }
    private val today = LocalDate.of(2026, 12, 22)

    private fun see(vararg texts: String) = texts.forEach { rule.onNodeWithText(it).assertIsDisplayed() }

    @Test fun suspensions() {
        rule.show { SuspensionsScreen(model, {}, today) }
        see("In corso", "Dal 1 dicembre 2026, fine prevista il 15 gennaio 2027", "Programmata", "Conclusa", "Dal 2 maggio 2024, fino al 2 giugno 2024")
        rule.save("suspensions-light")
    }

    @Test fun merits() {
        rule.show(dark = true) { MeritsScreen(model, {}) }
        see("Distintivo in argento", "Da ritirare nella tua sezione", "Ritirata")
        rule.save("merits-dark")
    }

    @Test fun section_opens_phone_mail_and_map() {
        rule.show { SectionScreen(model, {}) }
        see("Avis Comunale di Prova", "Codice nazionale")
        rule.save("section-light")
        fun started(): Pair<String?, String?> = shadowOf(rule.activity).nextStartedActivity.let { it.action to it.dataString }
        rule.onNodeWithText("Chiama").performClick()
        assertEquals<Pair<String?, String?>>(Intent.ACTION_DIAL to "tel:555%200100", started())
        rule.onNodeWithText("Scrivi").performClick()
        assertEquals<Pair<String?, String?>>(Intent.ACTION_SENDTO to "mailto:prova%40example.test", started())
        rule.onNodeWithText("Cerca sulla mappa").performClick()
        assertEquals("geo:0,0?q=Via%20di%20Prova%201%2C%2000100%20Prova", started().second)
    }

    @Test fun empty_and_failed() {
        backend.onSection = { DataResult.Failure(DataError.Offline) }
        rule.show { SectionScreen(model, {}) }
        backend.onSection = { DataResult.Success(null) }
        rule.onNodeWithText("Riprova").performClick()
        see("Sezione non trovata")
    }
}
