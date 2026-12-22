package dev.avisnet.next.app.exams

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataResult
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExamsScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val backend = FakeBackend()
    private val model by lazy { DonorModel(backend, CoroutineScope(Dispatchers.Main), {}, CoroutineScope(Dispatchers.Main)) }

    private fun exams(dark: Boolean = false) = rule.show(dark) { ExamsScreen(model, {}) }

    @Test fun the_exams_are_listed_and_the_reports_are_left_to_the_official_app() {
        exams()
        rule.onNodeWithText("10 marzo 2026").assertIsDisplayed()
        rule.onNodeWithText("4 marzo 2025").assertIsDisplayed()
        rule.onNodeWithText("I referti si leggono nell’app ufficiale AVISNet Mobile.").assertIsDisplayed()
        rule.save("exams-light")
        assertEquals(listOf("exams"), backend.calls)
    }

    @Test fun no_exams() {
        backend.onExams = { DataResult.Success(emptyList()) }
        exams(dark = true)
        rule.onNodeWithText("Nessun esame").assertIsDisplayed()
        rule.save("exams-empty-dark")
    }
}
