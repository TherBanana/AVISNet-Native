package dev.avisnet.next.data

import dev.avisnet.next.protocol.Appointment
import dev.avisnet.next.protocol.AppointmentDirection
import dev.avisnet.next.protocol.AppointmentsApi
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * One page of the donor's appointments: the [items] downloaded (ordered by closeness to today, see
 * [AppointmentRepository.page]) and the [total] the server says there are. [remaining] is how many were not downloaded:
 * what a "load more" would add.
 *
 * Appointments hold dates, places and keys of the donor: [toString] is `"AppointmentPage(***)"`.
 */
class AppointmentPage(val items: List<Appointment>, val total: Int) {
    /** How many appointments of [total] are not in [items]; never negative (the count and the list are two requests). */
    val remaining: Int get() = (total - items.size).coerceAtLeast(0)

    override fun toString(): String = "AppointmentPage(***)"
}

/**
 * The donor's appointments (upcoming or past). Reading only: it uses the saved session through [SignedAccess] and never
 * logs in or touches the session. The constructor is `internal` (see [DonorRepository]). No cache, no "load more" of its
 * own: the UI asks for a bigger page.
 *
 * "Today" for the ordering is the date in [zone] (Europe/Rome by default) at the instant of [clock]: the dates of the server
 * are Italian wall-clock values (D8, unverified) and the app is used only in Italy, so a device set to another zone does not
 * move "today" by a day. Only the INSTANT of [clock] matters; its own zone is ignored.
 *
 * @param clock the source of "now", injectable for the tests; the app uses the system clock.
 * @param zone the zone of "today"; injectable for the tests.
 */
class AppointmentRepository internal constructor(
    private val access: SignedAccess,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = DataDefaults.SERVER_ZONE,
) {
    private fun today(): LocalDate = LocalDate.now(clock.withZone(zone))

    /**
     * A page of [direction]: `GetEntitiesCount` then `GetEntities` (sequential, never in parallel), the items sorted with
     * [sortedByProximity]. If the count works and the list fails the result is the failure: there is no partial page. The
     * list is asked even when the count is 0 (the count is not trusted to skip a request).
     *
     * **The sort reorders only the page that was downloaded.** The server answers `Data DESC`: for UPCOMING appointments
     * with `total > maxRows` the first page holds the FARTHEST ones, and sorting them does not make them the nearest.
     * **To show the "next appointment" (home) use [next], not this**: it asks for the whole list and picks the right one.
     * For PAST appointments the server's order is the right one already.
     *
     * @param maxRows how many rows to ask for, at most [MAX_PAGE_ROWS]; the legacy step of "load more" is
     * [AppointmentsApi.DEFAULT_PAGE_SIZE]. The UI stops offering "load more" when it has [MAX_PAGE_ROWS] rows.
     * @throws IllegalArgumentException if [maxRows] is not positive or above [MAX_PAGE_ROWS]; nothing is sent (a programming
     * error of the caller, not a [DataError]; the message is fixed, it never repeats the value).
     */
    suspend fun page(direction: AppointmentDirection, maxRows: Int = AppointmentsApi.DEFAULT_PAGE_SIZE): DataResult<AppointmentPage> {
        require(maxRows > 0) { "maxRows must be positive" }
        require(maxRows <= MAX_PAGE_ROWS) { "maxRows is above the maximum" }
        return access.run { signed ->
            val api = AppointmentsApi(signed.client)
            val total = api.count(signed.credentials, direction)
            val items = api.list(signed.credentials, direction, maxRows)
            AppointmentPage(items.sortedByProximity(today = today()), total)
        }
    }

    /**
     * The next appointment: the first upcoming one that has a date not before today, `Success(null)` if there is none. Two
     * requests: `GetEntitiesCount` of the upcoming ones, then `GetEntities` with `maxRows = max(total, 10)` capped at
     * [MAX_PAGE_ROWS] (the server answers `Data DESC`, so the nearest appointment is the LAST of the whole list: a short page
     * would not contain it). The list is sorted with [sortedByProximity]; entries without a date and entries before today
     * (which "upcoming" should not contain, but the server's day may differ from ours) are skipped. At the same day the
     * earliest time wins. If the count works and the list fails the result is the failure.
     *
     * Limit: with more than [MAX_PAGE_ROWS] upcoming appointments the list holds the FARTHEST [MAX_PAGE_ROWS] and the answer is
     * the nearest among those, not the real next one. A donor with that many future appointments is not a real case (the
     * legacy shows a handful); the cap exists so that a `total` from a third-party server cannot make a request of millions of rows.
     */
    suspend fun next(): DataResult<Appointment?> = access.run { signed ->
        val api = AppointmentsApi(signed.client)
        val total = api.count(signed.credentials, AppointmentDirection.UPCOMING)
        val maxRows = maxOf(total, AppointmentsApi.DEFAULT_PAGE_SIZE).coerceAtMost(MAX_PAGE_ROWS)
        val today = today()
        api.list(signed.credentials, AppointmentDirection.UPCOMING, maxRows)
            .sortedByProximity(today)
            .firstOrNull { appointment -> appointment.date?.let { date -> date >= today } == true }
    }
}

/**
 * The appointments ordered by how close their date is to [today]: a TOTAL and STABLE order.
 *
 * 1. entries without a date go last, in the order they came in (their time is not looked at: without a day it says nothing);
 * 2. the distance in days from [today], `|today - date|`, ascending;
 * 3. at the same distance, the future side (`date >= today`) before the past one;
 * 4. on the same day, the time ascending (on a PAST day descending: the most recent first), an entry without time last;
 * 5. anything else equal: the order of the input (the server's).
 *
 * For a list of upcoming appointments or of past ones (what the screens show, never both together) this is the order of the
 * legacy `OrdinaAppuntamenti`: upcoming from the closest to today, past from the most recent to the farthest. The legacy
 * comparator is not symmetric (only the sign of the first date decides), so for a mixed list it is not a valid order; this
 * one is, whatever the input.
 */
internal fun List<Appointment>.sortedByProximity(today: LocalDate): List<Appointment> = sortedWith(
    compareBy<Appointment> { it.date == null }
        .thenBy { it.date?.let { date -> abs(ChronoUnit.DAYS.between(today, date)) } ?: 0L }
        .thenBy { it.date?.let { date -> if (date >= today) 0 else 1 } ?: 0 }
        .thenComparator { a, b -> compareTimes(a, b, today) },
)

/**
 * Key 4 of [sortedByProximity]. Here both entries are on the same day (same distance and same side). A missing time (or a
 * missing date) is last; on a future day (or today) the earliest time first, on a past day the LATEST first, which is what
 * "most recent first" means inside a day.
 */
private fun compareTimes(a: Appointment, b: Appointment, today: LocalDate): Int {
    val dateA = a.date
    val dateB = b.date
    val timeA: LocalTime? = if (dateA != null) a.time else null
    val timeB: LocalTime? = if (dateB != null) b.time else null
    if (timeA == null || timeB == null) return if (timeA == timeB) 0 else if (timeA == null) 1 else -1
    val order = timeA.compareTo(timeB)
    return if (dateA!! < today) -order else order
}
