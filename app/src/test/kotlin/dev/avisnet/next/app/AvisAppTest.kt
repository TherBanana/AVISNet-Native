package dev.avisnet.next.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.data.DataResult
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class AvisAppTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun the_tabs_switch_the_screen() {
        val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        rule.show { AvisApp(model) { false } }
        for (tab in listOf("Agenda", "Avvisi", "Tessera")) {
            rule.onNode(hasText(tab) and hasClickAction()).performClick()
            rule.onNode(hasText(tab) and hasClickAction()).assertIsSelected()
        }
        rule.save("app-tabs")
    }

    @Test fun an_unanswered_booking_is_told_at_the_start() {
        val backend = FakeBackend().apply {
            onCurrentProvince = { DataResult.Success(Samples.province) }
            bookingUnsure = true
        }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        rule.show { AvisApp(model) { false } }
        rule.onNodeWithText("Controlla i tuoi appuntamenti").assertIsDisplayed()
        rule.onNodeWithContentDescription("Chiudi").performClick()
        rule.onNode(hasText("Tessera") and hasClickAction()).assertIsSelected()
    }

    @Test fun donate_opens_the_booking_and_close_comes_back() {
        val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        rule.show { AvisApp(model) { false } }
        rule.onNode(hasText("Dona") and hasClickAction()).performClick()
        rule.onNodeWithText("Quando vuoi donare?").assertIsDisplayed()
        rule.onNodeWithContentDescription("Chiudi").performClick()
        rule.onNode(hasText("Tessera") and hasClickAction()).assertIsSelected()
        assertTrue("book" !in backend.calls)
    }

    @Test @Config(qualifiers = "+w360dp-h640dp") fun the_bar_holds_large_text_on_a_small_screen() {
        val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        rule.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) { AvisApp(model) { false } }
        }
        rule.onNode(hasText("Dona") and hasClickAction()).assertIsDisplayed()
        rule.save("app-tabs-font2")
    }

    @Test fun a_tapped_notification_opens_the_notices_even_from_a_page_opened_there() {
        val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        rule.show { AvisApp(model) { false } }
        rule.onNodeWithText("Avvisi").performClick()
        rule.onNodeWithText("Vedi le sospensioni").performClick()
        rule.onNodeWithText("Programmata").assertIsDisplayed()
        rule.runOnIdle { model.openNotices = true }
        rule.onNodeWithText("Programmata").assertDoesNotExist()
        rule.onNodeWithText("Ultimi 15 giorni").assertIsDisplayed()
    }

    @Test fun a_tapped_notification_opens_the_notices() {
        val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { false })
        model.openNotices = true
        rule.show { AvisApp(model) { false } }
        rule.onNode(hasText("Avvisi") and hasClickAction()).assertIsSelected()
        rule.onNode(hasText("Tessera") and hasClickAction()).performClick()
        rule.runOnIdle { model.openNotices = true }
        rule.onNode(hasText("Avvisi") and hasClickAction()).assertIsSelected()
    }
}
