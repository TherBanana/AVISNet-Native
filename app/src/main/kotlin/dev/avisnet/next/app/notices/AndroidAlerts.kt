package dev.avisnet.next.app.notices

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.avisnet.next.app.AvisApplication
import dev.avisnet.next.app.MainActivity
import dev.avisnet.next.app.R
import dev.avisnet.next.app.agenda.ROME
import dev.avisnet.next.protocol.MobileNotification
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Il controllo periodico. Ha uno scope suo: l'avvio dell'app aspetta i lavori di quello del processo (accesso, invii). */
class NoticeJob : JobService() {
    private var scope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as AvisApplication
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also {
            it.launch {
                try {
                    app.backend.alerts.check(app.backend::notices)
                } finally {
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    /** Android lo ferma (rete persa, tempo finito): si riprova al prossimo giro. */
    override fun onStopJob(params: JobParameters): Boolean {
        scope?.cancel()
        return false
    }
}

class AndroidAlerts(private val context: Context) : AlertSystem {
    private val jobs get() = context.getSystemService(JobScheduler::class.java)
    private val notifications = NotificationManagerCompat.from(context)

    override val allowed: Boolean
        get() = notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannelCompat(CHANNEL)?.importance != NotificationManagerCompat.IMPORTANCE_NONE

    override fun schedule() {
        createChannel()
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(
            JobInfo.Builder(JOB, ComponentName(context, NoticeJob::class.java))
                .setPeriodic(TimeUnit.HOURS.toMillis(EVERY_HOURS))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build(),
        )
    }

    override fun cancel() = jobs.cancel(JOB)

    override fun show(id: String, notice: MobileNotification) =
        post(id, notice.title ?: context.getString(R.string.notices_untitled), notice.message)

    override fun showExpired() = post("expired", context.getString(R.string.alerts_expired_title), context.getString(R.string.alerts_expired_body))

    override fun clear() = notifications.cancelAll()

    private fun createChannel() = notifications.createNotificationChannel(
        NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName(context.getString(R.string.alerts_channel))
            .build(),
    )

    // Il permesso si controlla con `allowed`; se manca, Android scarta la notifica.
    @SuppressLint("MissingPermission")
    private fun post(tag: String, title: String, text: String?) {
        if (!allowed) return
        createChannel()
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).setAction(OPEN_NOTICES).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val base = {
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notice)
                .setColor(ACCENT)
                .setContentIntent(open)
                .setAutoCancel(true)
        }
        // Un avviso puo' parlare di salute: a telefono bloccato, se Android nasconde i contenuti, si vede solo che c'e'.
        val locked: Notification = base().setContentTitle(context.getString(R.string.alerts_locked)).build()
        val hour = LocalTime.now(ROME).hour
        notifications.notify(
            tag,
            1,
            base()
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(locked)
                // Il controllo puo' capitare di notte: l'avviso aspetta in silenzio.
                .setSilent(hour !in 8..21)
                .build(),
        )
    }

    companion object {
        const val OPEN_NOTICES = "dev.avisnet.next.OPEN_NOTICES"

        /** `POST_NOTIFICATIONS`: esiste da Android 13, prima non serve chiederlo. */
        const val PERMISSION = "android.permission.POST_NOTIFICATIONS"
        internal const val CHANNEL = "notices"
        internal const val JOB = 1
        internal const val EVERY_HOURS = 6L
        private const val ACCENT = 0xFF005C93.toInt()
    }
}
