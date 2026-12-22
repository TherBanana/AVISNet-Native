package dev.avisnet.next.app.booking

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.BookingChangeDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class ManageScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
    private val clicks = mutableListOf<String>()

    private fun show(dark: Boolean = false, scale: Float = 1f) {
        val model = BookingModel(backend, CoroutineScope(Dispatchers.Main), CoroutineScope(Dispatchers.Main), {}, {}, {})
        model.manage(Samples.next)
        rule.show(dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                BookingScreen(model, { clicks += "close" }, { clicks += "agenda" })
            }
        }
    }

    private fun cancel(prefix: String, dark: Boolean = false, scale: Float = 1f) {
        show(dark, scale)
        rule.save("$prefix-gestisci")
        rule.onNodeWithText("Cancella").performClick()
        rule.onNodeWithText("Cancella l’appuntamento").assertIsNotEnabled()
        rule.onNodeWithText("Voglio cancellare questo appuntamento").performScrollTo().performClick()
        rule.save("$prefix-cancellare")
        rule.onNodeWithText("Cancella l’appuntamento").assertIsEnabled().performClick()
        rule.onNodeWithText("Appuntamento cancellato").assertIsDisplayed()
        rule.save("$prefix-cancellato")
        rule.onNodeWithText("Vai all’agenda").performClick()
        assertEquals(listOf("agenda"), clicks)
        assertEquals(1, backend.calls.count { it == "cancel" })
    }

    @Test fun cancel_from_the_appointment() = cancel("manage")

    @Test fun cancel_dark() = cancel("manage-dark", dark = true)

    @Test @Config(qualifiers = "+w360dp-h640dp") fun cancel_with_large_text_on_a_small_screen() = cancel("manage-font2", scale = 2f)

    @Test fun move_from_the_appointment() {
        show()
        rule.onNodeWithText("Sposta").performClick()
        rule.onNodeWithContentDescription("sabato 16 gennaio").performClick()
        rule.onNodeWithText("9:00").performScrollTo().performClick()
        rule.onNodeWithText("Continua: 16 gennaio, 9:00").performClick()
        rule.onNodeWithText("14 gennaio, 8:30").assertIsDisplayed()
        rule.onNodeWithText("Giorno, ora e sede sono giusti").performScrollTo().performClick()
        rule.save("manage-sposta")
        rule.onNodeWithText("Sposta l’appuntamento").performClick()
        rule.onNodeWithText("Ci vediamo\nil 16 gennaio").assertExists()
        rule.save("manage-spostato")
    }

    @Test fun what_cannot_be_changed_says_why() {
        backend.onDecision = { DataResult.Success(BookingChangeDecision.TooLate(3, null)) }
        show()
        rule.onNodeWithText("Si può cambiare solo fino a 3 giorni prima: contatta la tua Avis.").assertIsDisplayed()
        rule.onNodeWithText("Sposta").assertDoesNotExist()
        rule.onNodeWithText("Cancella").assertDoesNotExist()
        rule.save("manage-tardi")
    }

    @Test @Config(qualifiers = "+w360dp-h640dp") fun an_uncertain_cancellation_is_visible() {
        backend.onCancel = { DataResult.Failure(DataError.Timeout) }
        show()
        rule.onNodeWithText("Cancella").performClick()
        rule.onNodeWithText("Voglio cancellare questo appuntamento").performScrollTo().performClick()
        rule.onNodeWithText("Cancella l’appuntamento").performClick()
        rule.onNodeWithText("Non sappiamo se", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Cancella l’appuntamento").assertDoesNotExist()
        rule.save("manage-incerto")
    }
}
