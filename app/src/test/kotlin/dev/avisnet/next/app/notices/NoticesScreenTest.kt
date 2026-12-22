package dev.avisnet.next.app.notices

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.card.Extra
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.MobileNotification
import dev.avisnet.next.protocol.NotificationType
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class NoticesScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 12, 22)
    private val backend = FakeBackend()
    private val opened = mutableListOf<Extra>()

    private fun show(dark: Boolean = false): DonorModel {
        val model = DonorModel(backend, CoroutineScope(Dispatchers.Main), {}, CoroutineScope(Dispatchers.Main))
        rule.show(dark) { Notices(model, PaddingValues(), today) { opened += it } }
        return model
    }

    private fun text(value: String) = rule.onNodeWithText(value, substring = true)

    @Test fun notices_are_listed_with_their_moment() {
        show()
        for (value in listOf("Ultimi 15 giorni", "Prenotazione confermata", "Oggi, 9:12", "Venerdì 18 dicembre", "Puoi tornare a donare.")) {
            text(value).assertIsDisplayed()
        }
        rule.save("avvisi-chiaro")
    }

    @Test fun a_notice_leads_to_its_page() {
        show()
        text("Vedi le benemerenze").performScrollTo().performClick()
        text("Vedi le sospensioni").performScrollTo().performClick()
        assertEquals(listOf(Extra.MERITS, Extra.SUSPENSIONS), opened)
    }

    @Test fun missing_title_or_message_leaves_no_null() {
        backend.onNotices = {
            DataResult.Success(
                listOf(
                    MobileNotification(null, "Solo il messaggio", null, null, NotificationType.GENERIC),
                    MobileNotification("Solo il titolo", null, today, null, NotificationType.MERIT),
                ),
            )
        }
        show()
        text("Avviso").assertIsDisplayed()
        text("Solo il titolo").assertIsDisplayed()
        rule.onAllNodesWithText("null", substring = true).assertCountEquals(0)
    }

    @Test fun empty() {
        backend.onNotices = { DataResult.Success(emptyList()) }
        show()
        text("Nessun avviso").assertIsDisplayed()
    }

    @Test fun error_without_data_then_old_data_with_a_notice() {
        backend.onNotices = { DataResult.Failure(DataError.Offline) }
        val model = show()
        text("Non riusciamo a collegarci").assertIsDisplayed()
        backend.onNotices = { DataResult.Success(emptyList()) }
        rule.runOnIdle { model.notices.refresh() }
        text("Nessun avviso").assertIsDisplayed()
        backend.onNotices = { DataResult.Failure(DataError.Offline) }
        rule.runOnIdle { model.notices.refresh() }
        text("Dati non aggiornati").assertIsDisplayed()
    }

    @Test fun dark() {
        show(dark = true)
        rule.save("avvisi-scuro")
    }

    @Test @Config(qualifiers = "+w360dp-h640dp")
    fun large_text_on_a_narrow_screen() {
        RuntimeEnvironment.setFontScale(2f)
        show()
        rule.save("avvisi-grande")
    }

    @Test fun the_alerts_are_off_until_switched_on() {
        show()
        rule.onNodeWithText("Avvisami sul telefono", substring = true).assertIsOff().performClick()
        rule.onNodeWithText("Avvisami sul telefono", substring = true).assertIsOn()
        assertTrue(backend.phone.scheduled)
        rule.save("avvisi-accesi")
        rule.onNodeWithText("Avvisami sul telefono", substring = true).performClick()
        assertFalse(backend.phone.scheduled || backend.alerts.on)
    }

    @Test fun blocked_notifications_lead_to_the_settings() {
        backend.alerts.turnOn(null)
        backend.phone.allowed = false
        show()
        rule.onNodeWithText("Avvisami sul telefono", substring = true).assertIsOff()
        text("Apri le impostazioni").assertIsDisplayed()
        rule.save("avvisi-bloccati")
    }
}
