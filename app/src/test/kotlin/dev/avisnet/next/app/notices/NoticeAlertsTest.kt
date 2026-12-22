package dev.avisnet.next.app.notices

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.AppModel
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.FakePhone
import dev.avisnet.next.app.Samples
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.MobileNotification
import dev.avisnet.next.protocol.NotificationType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(AndroidJUnit4::class)
class NoticeAlertsTest {
    @get:Rule val folder = TemporaryFolder()

    private val phone = FakePhone()
    private val file by lazy { folder.root.resolve("alerts") }
    private val alerts by lazy { NoticeAlerts(file, phone) }
    private var reads = 0

    private fun notice(title: String) = MobileNotification(title, "testo riservato", LocalDate.of(2026, 12, 22), null, NotificationType.GENERIC)
    private fun check(vararg titles: String, on: NoticeAlerts = alerts) = answer(DataResult.Success(titles.map(::notice)), on)
    private fun answer(result: DataResult<List<MobileNotification>>, on: NoticeAlerts = alerts) = runBlocking { on.check { reads++; result } }

    @Test fun off_reads_nothing() {
        check("a")
        assertEquals(0, reads)
        assertFalse(alerts.on || file.exists())
    }

    @Test fun only_new_notices_are_shown_and_once() {
        alerts.turnOn(listOf(notice("a")))
        check("b", "a")
        check("b", "a")
        assertEquals(listOf<String?>("b"), phone.shown)
        // Dopo un riavvio la memoria e' quella.
        check("c", "b", on = NoticeAlerts(file, phone))
        assertEquals(listOf<String?>("b", "c"), phone.shown)
        assertFalse("riservato" in file.readText())
    }

    @Test fun without_a_starting_point_the_first_list_is_silent() {
        alerts.turnOn(null)
        check("a", "b")
        assertTrue(phone.shown.isEmpty())
        check("c", "a", "b")
        assertEquals(listOf<String?>("c"), phone.shown)
    }

    @Test fun an_empty_answer_does_not_show_the_old_ones_again() {
        alerts.turnOn(listOf(notice("a")))
        check()
        check("a")
        assertTrue(phone.shown.isEmpty())
    }

    @Test fun what_is_on_the_screen_is_not_shown_again() {
        alerts.turnOn(emptyList())
        check("a")
        alerts.seen(listOf(notice("a"), notice("b")))
        assertTrue(phone.shown.isEmpty())
        check("b", "a")
        assertTrue(phone.shown.isEmpty())
    }

    @Test fun an_expired_session_stops_the_checks_and_says_so_once() {
        alerts.turnOn(emptyList())
        answer(DataResult.Failure(DataError.Offline))
        assertTrue(phone.scheduled)
        answer(DataResult.Failure(DataError.NotLoggedIn))
        assertFalse(phone.scheduled)
        assertEquals(1, phone.expired)
        alerts.resume()
        assertTrue(phone.scheduled)
    }

    @Test fun switched_off_during_a_check_shows_nothing() {
        alerts.turnOn(emptyList())
        runBlocking { alerts.check { alerts.turnOff(); DataResult.Success(listOf(notice("a"))) } }
        assertTrue(phone.shown.isEmpty())
        assertFalse(alerts.on || file.exists())
    }

    @Test fun blocked_notifications_read_nothing() {
        alerts.turnOn(emptyList())
        phone.allowed = false
        check("a")
        assertEquals(0, reads)
    }

    @Test fun signing_out_switches_them_off() {
        val backend = FakeBackend().apply { onCurrentProvince = { DataResult.Success(Samples.province) } }
        backend.alerts.turnOn(null)
        backend.phone.scheduled = false
        val model = AppModel(backend, CoroutineScope(Dispatchers.Unconfined), { false })
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(backend.phone.scheduled, "all'ingresso riprendono")
        model.logout()
        assertFalse(backend.phone.scheduled || backend.alerts.on)
    }

    @Test fun the_phone_gets_one_job_and_a_private_notification() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(AndroidAlerts.PERMISSION)
        val android = AndroidAlerts(app)
        android.schedule()
        android.schedule()
        val job = app.getSystemService(JobScheduler::class.java).allPendingJobs.single()
        assertEquals(6 * 60 * 60 * 1000L, job.intervalMillis)
        assertTrue(job.isPersisted)
        android.show("x", notice("Sospensione"))
        val posted = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertEquals("Un avviso dalla tua Avis", assertNotNull(posted.publicVersion).extras.getString(Notification.EXTRA_TITLE))
        assertEquals(AndroidAlerts.OPEN_NOTICES, shadowOf(posted.contentIntent).savedIntent.action)
        android.clear()
        android.cancel()
        assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.isEmpty())
    }
}
