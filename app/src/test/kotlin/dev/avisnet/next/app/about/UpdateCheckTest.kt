package dev.avisnet.next.app.about

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.release
import dev.avisnet.next.protocol.TransportException
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateCheckTest {
    private val saved = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("updates", Context.MODE_PRIVATE)
    private var now = TimeUnit.DAYS.toMillis(20_000)
    private var reads = 0
    private var answer: () -> String = { release("0.12.0", "Novità") }

    private fun updates(installed: String = "0.11.0") = UpdateCheck(saved, installed, { now }) { reads++; answer() }
    private fun UpdateCheck.due() = runBlocking { checkIfDue() }
    private fun UpdateCheck.now() = runBlocking { check() }

    @Test fun off_by_default_it_asks_nothing() {
        val updates = updates()
        updates.due()
        assertEquals(0, reads)
        assertFalse(updates.automatic)
    }

    @Test fun when_on_it_asks_once_a_day_even_after_a_restart() {
        updates().changeAutomatic(true)
        updates().due()
        updates().due()
        assertEquals(1, reads)
        now += TimeUnit.DAYS.toMillis(1)
        updates().due()
        assertEquals(2, reads)
        now -= TimeUnit.DAYS.toMillis(5)
        updates().due()
        assertEquals(3, reads)
    }

    @Test fun a_new_release_is_remembered_and_told_once_until_installed() {
        val updates = updates()
        updates.now()
        assertEquals(Release("0.12.0", "Novità"), updates.toTell)
        updates.markTold()
        assertNull(updates.toTell)
        val restarted = updates()
        assertEquals("0.12.0", restarted.available?.version)
        assertNull(restarted.toTell)
        answer = { release("0.13.0") }
        restarted.now()
        assertEquals("0.13.0", restarted.toTell?.version)
        assertNull(updates(installed = "0.13.0").available)
    }

    @Test fun the_same_or_an_older_release_is_not_news() {
        for (version in listOf("0.11.0", "0.9.9", "0.11")) {
            answer = { release(version) }
            val updates = updates()
            updates.now()
            assertNull(updates.available, version)
            assertEquals(true, updates.succeeded)
        }
    }

    @Test fun a_failure_keeps_what_was_known_and_is_tried_again() {
        val updates = updates()
        updates.changeAutomatic(true)
        val bad = listOf<() -> String>(
            { throw TransportException(403, "HTTP 403") },
            { "non json" },
            { "{}" },
            { release("9.0/../../altro") },
        )
        for (one in bad) {
            answer = one
            updates.due()
            assertEquals(false, updates.succeeded)
            assertNull(updates.available)
            assertFalse(updates.busy)
        }
        assertEquals(bad.size, reads)
    }

    @Test fun versions_compare_as_numbers() {
        assertTrue(isNewer("0.12.0", "0.9.0"))
        assertTrue(isNewer("1.0", "0.99.9"))
        assertTrue(isNewer("0.11.0.1", "0.11.0"))
        assertFalse(isNewer("0.11.0", "0.11"))
    }

    @Test fun the_notes_become_plain_text() {
        val notes = plainNotes("Una frase\r\nspezzata.\r\n\r\n### Novità\r\n- **Prima** voce\r\n  che continua.\r\n- Vedi [Stato](https://example.test/).\r\n")
        assertEquals("Una frase spezzata.\n\nNovità\n• Prima voce che continua.\n• Vedi Stato.", notes)
    }
}
