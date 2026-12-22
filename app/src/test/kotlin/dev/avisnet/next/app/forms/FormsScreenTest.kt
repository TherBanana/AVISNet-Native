package dev.avisnet.next.app.forms

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.FormDocument
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class FormsScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val backend = FakeBackend()
    private val model by lazy { DonorModel(backend, CoroutineScope(Dispatchers.Main), {}, CoroutineScope(Dispatchers.Main)) }

    private fun forms(dark: Boolean = false) {
        rule.show(dark) { FormsScreen(model, {}, share = { _, file -> Uri.fromParts("content", file.name, null).also { shared = file } }) }
        rule.onNodeWithText("Donazione").performClick()
    }

    private var shared: File? = null

    /** La copia del file si scrive su un altro thread, e `waitUntil` da solo non fa girare la coda principale. */
    private fun until(condition: () -> Boolean) = rule.waitUntil(5_000) {
        rule.waitForIdle()
        condition()
    }

    private fun started(): Intent {
        var intent: Intent? = null
        until {
            intent = intent ?: shadowOf(app).nextStartedActivity
            intent != null
        }
        return intent!!
    }

    @Test fun a_file_is_downloaded_and_handed_over_read_only() {
        forms()
        rule.onNodeWithText("Consigli per il donatore").assertIsDisplayed()
        rule.save("forms-light")
        rule.onNodeWithText("Questionario prima della donazione").performClick()
        val intent = started()
        assertEquals(listOf("forms", "formDocuments(1)", "formFile(7)"), backend.calls)
        assertEquals(Intent.ACTION_VIEW to "application/pdf", intent.action to intent.type)
        assertEquals("content:questionario.pdf", intent.dataString)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        assertEquals("%PDF-prova", shared!!.readText())
    }

    @Test fun a_link_opens_the_browser_and_a_bad_one_says_so() {
        forms()
        rule.onNodeWithText("Consigli per il donatore").performClick()
        assertEquals("https://example.test/consigli", started().dataString)
        rule.onNodeWithText("Collegamento sbagliato").performClick()
        rule.onNodeWithText("Questo documento non è disponibile", substring = true).assertIsDisplayed()
        assertEquals(listOf("forms", "formDocuments(1)"), backend.calls)
    }

    @Test fun without_an_app_the_file_can_be_saved() {
        shadowOf(app).checkActivities(true)
        forms(dark = true)
        rule.onNodeWithText("Questionario prima della donazione").performClick()
        until { model.forms.problem != null }
        rule.onNodeWithText("Salva il file").assertIsDisplayed()
        rule.save("forms-no-app-dark")
    }

    @Test fun failures_and_empty_lists() {
        backend.onFormFile = { DataResult.Success(null) }
        forms()
        rule.onNodeWithText("Questionario prima della donazione").performClick()
        rule.onNodeWithText("Questo documento non è disponibile", substring = true).assertIsDisplayed()
        backend.onFormFile = { DataResult.Failure(DataError.Offline) }
        rule.onNodeWithText("Questionario prima della donazione").performClick()
        rule.runOnIdle { assertEquals(FormProblem.Failed(DataError.Offline), model.forms.problem) }
        rule.onNodeWithText("Iscrizione").performClick()
        rule.onNodeWithText("Nessun documento in questa categoria.").assertIsDisplayed()
    }

    @Test fun a_file_that_arrives_after_leaving_does_not_open() {
        val hold = CompletableDeferred<Unit>()
        backend.onFormFile = { hold.await(); DataResult.Success("%PDF-".toByteArray()) }
        forms()
        rule.onNodeWithText("Questionario prima della donazione").performClick()
        rule.onNodeWithText("Scaricamento in corso…").assertIsDisplayed()
        rule.runOnIdle { model.forms.leave(); hold.complete(Unit) }
        rule.waitForIdle()
        assertNull(model.forms.ready)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun file_names_are_safe_and_unknown_types_are_not_handed_over() {
        fun name(server: String?, bytes: String = "x", title: String? = null) = fileName(FormDocument(5, title, true, server, null), bytes.toByteArray())
        assertEquals("modulo.doc", name("..\\..\\cartella/modulo.doc"))
        assertEquals("modulo-5", name(".."))
        assertEquals("Privacy.pdf", name(null, "%PDF-1", "Privacy"))
        assertEquals("a b.pdf", name("a:b.pdf"))
        assertEquals("Modulo n.12.pdf", name(null, "%PDF-1", "Modulo n.12"))
        assertEquals(84, name("a".repeat(300) + ".pdf").length)
        assertEquals("application/pdf", mimeOf("A.PDF"))
        for (other in listOf("a.apk", "a.html", "a")) assertEquals(UNKNOWN_TYPE, mimeOf(other), other)
    }
}
