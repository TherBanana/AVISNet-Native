package dev.avisnet.next.app

import android.app.Application
import android.content.Context
import dev.avisnet.next.app.about.AppLinks
import dev.avisnet.next.app.about.UpdateCheck
import dev.avisnet.next.app.booking.BookingMark
import dev.avisnet.next.app.booking.FavoritePlaces
import dev.avisnet.next.app.notices.AndroidAlerts
import dev.avisnet.next.app.notices.NoticeAlerts
import dev.avisnet.next.app.session.sessionStore
import dev.avisnet.next.data.DataConfig
import dev.avisnet.next.data.DataLayer
import dev.avisnet.next.data.OkHttpHttpPort
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** La radice di composizione: una sola [DataLayer] per processo, la prenotazione e' accesa solo se lo dice la build. */
class AvisApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val backend: Backend by lazy {
        val http = OkHttpHttpPort.create()
        DataLayerBackend(
            DataLayer(
                config = DataConfig(
                    trackerLocation = BuildConfig.TRACKER_URL,
                    installedAppVersion = BuildConfig.PROTOCOL_VERSION,
                    bookingWritesEnabled = BuildConfig.BOOKING_WRITES,
                    choiceWritesEnabled = BuildConfig.CHOICE_WRITES,
                ),
                http = http,
                sessionStore = sessionStore(this),
            ),
            bookingEnabled = BuildConfig.BOOKING_WRITES,
            choicesEnabled = BuildConfig.CHOICE_WRITES,
            bookingMark = BookingMark(File(noBackupFilesDir, "booking-unsure")),
            favorites = FavoritePlaces(File(noBackupFilesDir, "favorite-places")),
            alerts = NoticeAlerts(File(noBackupFilesDir, "notice-alerts"), AndroidAlerts(this)),
            updates = UpdateCheck(getSharedPreferences("updates", Context.MODE_PRIVATE), BuildConfig.VERSION_NAME) { http.get(AppLinks.LATEST_RELEASE) },
        )
    }
}
