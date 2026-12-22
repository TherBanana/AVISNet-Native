package dev.avisnet.next.app.lock

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.AppModel
import dev.avisnet.next.app.AvisApp
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.LOCK_AFTER_MILLIS
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@RunWith(AndroidJUnit4::class)
class LockScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var asked = 0
    private var unlocked = 0
    private var secure = true
    private fun screen() = rule.show { LockScreen({ unlocked++ }) { asked++; secure } }

    @Test fun it_asks_once_by_itself_then_with_the_button() {
        screen()
        rule.waitForIdle()
        assertEquals(1, asked)
        assertEquals(0, unlocked)
        rule.save("lock-light")
        rule.onNodeWithText("Sblocca").performClick()
        assertEquals(2, asked)
        assertEquals(0, unlocked, "sblocca solo la conferma")
    }

    @Test fun a_phone_without_a_lock_any_more_opens() {
        secure = false
        screen()
        rule.waitForIdle()
        assertEquals(1, unlocked)
    }

    @Test fun locked_nothing_of_the_donor_is_read_or_shown_and_then_one_is_back_where_one_was() {
        var now = 0L
        val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
        val model = AppModel(backend, CoroutineScope(Dispatchers.Main), { true }, { now })
        rule.show { AvisApp(model) { true } }
        rule.onNodeWithText("Goccia è bloccata").assertIsDisplayed()
        assertFalse("card" in backend.calls)
        rule.runOnIdle { model.unlocked() }
        // Non un tocco: la riga puo' fermarsi sotto la barra delle schede.
        rule.onNodeWithText("La mia sezione").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("Cerca sulla mappa").assertIsDisplayed()
        rule.runOnIdle {
            model.left()
            now += LOCK_AFTER_MILLIS
            model.returned()
        }
        rule.onNodeWithText("Cerca sulla mappa").assertDoesNotExist()
        rule.onNodeWithText("Goccia è bloccata").assertIsDisplayed()
        rule.runOnIdle { model.unlocked() }
        rule.onNodeWithText("Cerca sulla mappa").assertIsDisplayed()
    }
}
