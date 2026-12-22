package dev.avisnet.next.data

import dev.avisnet.next.protocol.MobileNotification
import dev.avisnet.next.protocol.NotificationsApi
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/**
 * The donor's recent notifications. Reading only: it uses the saved session through [SignedAccess] and never logs in or
 * touches the session; it does not register the device (that is a write, of another repository). The constructor is
 * `internal` (see [DonorRepository]). No cache.
 *
 * There is no "read / unread": the server has no such state (the badge and the "seen" marks are for the UI, `:app`).
 *
 * "Today" for the look-back window is the date in [zone] (Europe/Rome by default) at the instant of [clock]; the zone of the
 * device does not matter (see [AppointmentRepository]).
 *
 * @param clock the source of "now", injectable for the tests; the app uses the system clock.
 * @param zone the zone of "today"; injectable for the tests.
 */
class NotificationRepository internal constructor(
    private val access: SignedAccess,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = DataDefaults.SERVER_ZONE,
) {
    /**
     * The notifications sent in the last [NotificationsApi.DEFAULT_LOOKBACK_DAYS] days (the legacy window: `since` is today
     * minus those days), at most [maxRows], in the order of the server (`DataOraInvio DESC`, the most recent first). One
     * request. An empty answer is an empty list.
     *
     * @param maxRows at most [MAX_PAGE_ROWS].
     * @throws IllegalArgumentException if [maxRows] is not positive or above [MAX_PAGE_ROWS]; nothing is sent (a programming
     * error of the caller, not a [DataError]; the message is fixed, it never repeats the value).
     */
    suspend fun recent(maxRows: Int = NotificationsApi.DEFAULT_MAX_ROWS): DataResult<List<MobileNotification>> {
        require(maxRows > 0) { "maxRows must be positive" }
        require(maxRows <= MAX_PAGE_ROWS) { "maxRows is above the maximum" }
        // Computed before the request: `since` is an argument of it.
        val since = LocalDate.now(clock.withZone(zone)).minusDays(NotificationsApi.DEFAULT_LOOKBACK_DAYS.toLong())
        return access.run { signed ->
            NotificationsApi(signed.client).list(signed.credentials, since, maxRows)
        }
    }
}
