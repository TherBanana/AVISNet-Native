package dev.avisnet.next.data

import dev.avisnet.next.protocol.Appointment
import dev.avisnet.next.protocol.AppointmentDirection
import dev.avisnet.next.protocol.AppointmentType
import dev.avisnet.next.protocol.RecordKey
import dev.avisnet.next.protocol.TransportException
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/**
 * The appointments: `GetEntitiesCount` then `GetEntities`, sorted by closeness to "today" (the injected clock).
 *
 * Sorting reorders only the page that was downloaded (Ruling T7 of the plan, F20): the server returns `Data DESC`, so
 * for upcoming appointments with `total > maxRows` the first page holds the FARTHEST ones.
 */
class AppointmentRepositoryTest {
    private companion object {
        const val TRAP = "TRAP-8810-PLACE"
        const val SERVER_TEXT = "Testo del server"
        val TODAY: LocalDate = LocalDate.of(2026, 12, 19)
    }

    private class Env(
        today: LocalDate = TODAY,
        store: SessionStore = InMemorySessionStore(readSession()),
    ) {
        val read = ReadEnv(store)
        val repo = AppointmentRepository(read.access, fixedClock(today))
        val countUrl = read.entityUrl("DonatoreAppuntamento", "GetEntitiesCount")
        val listUrl = read.entityUrl("DonatoreAppuntamento", "GetEntities")

        fun enqueue(count: Int, vararg rows: JsonObject) {
            read.http.enqueue(countUrl, entityOk("$count"))
            read.http.enqueue(listUrl, entityOk(resultOf(*rows)))
        }
    }

    private fun DataResult<AppointmentPage>.page(): AppointmentPage =
        (this as? DataResult.Success)?.value ?: error("expected a page, got $this")

    private fun DataResult<*>.error(): DataError = (this as? DataResult.Failure)?.error ?: error("expected a failure, got $this")

    /** The numbers of the rows of a page, in order: a row is identified by its `Numero`. */
    private fun AppointmentPage.numbers(): List<Int> = items.map { it.key!!.number }

    private fun appt(date: LocalDate?, time: LocalTime? = null, number: Int = 1): Appointment = Appointment(
        key = RecordKey(12, number),
        type = AppointmentType.SCHEDULED,
        isPast = false,
        date = date,
        time = time,
        place = null,
        activity = null,
        isMobile = false,
        hasExam = false,
        hasDonation = false,
        examKey = null,
        donationKey = null,
    )

    private fun List<Appointment>.numbers(): List<Int> = map { it.key!!.number }

    // ======================================================================================
    // The calls
    // ======================================================================================

    @Test
    fun page_returns_count_and_items_with_remaining() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(25, *Array(10) { appointmentRow(date = "202612${20 + it}", number = it + 1) })

        val page = env.repo.page(AppointmentDirection.UPCOMING, maxRows = 10).page()

        assertEquals(25, page.total)
        assertEquals(10, page.items.size)
        assertEquals(15, page.remaining)
    }

    @Test
    fun calls_are_count_then_list_with_the_documented_arguments() = guarded {
        for ((direction, prossimi) in listOf(AppointmentDirection.UPCOMING to 1, AppointmentDirection.PAST to -1)) {
            val env = Env()
            env.read.warmUp()
            env.enqueue(3, appointmentRow())

            env.repo.page(direction, maxRows = 30)

            val calls = env.read.requestsSinceWarmUp
            assertEquals(listOf(env.countUrl, env.listUrl), calls.map { it.url }, "count first, then the list: sequential")
            for (call in calls) {
                val argument = sentArgument(call)
                assertEquals(prossimi, argument.getValue("Prossimi").jsonPrimitive.int, "$direction")
                assertEquals("Data DESC", argument.getValue("OrderByExpression").jsonPrimitive.content)
                assertEquals(0, argument.getValue("StartPage").jsonPrimitive.int)
                assertEquals(12, argument.getValue("IDSezioneDonatore").jsonPrimitive.int)
                assertEquals(3456, argument.getValue("NumeroDonatore").jsonPrimitive.int)
            }
            assertEquals(30, sentArgument(calls[1]).getValue("MaxRows").jsonPrimitive.int, "the list asks for maxRows")
        }
    }

    @Test
    fun the_default_page_is_ten_rows() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(0)

        env.repo.page(AppointmentDirection.UPCOMING)

        assertEquals(10, sentArgument(env.read.requestsSinceWarmUp[1]).getValue("MaxRows").jsonPrimitive.int)
    }

    @Test
    fun rows_are_mapped_by_the_protocol_parser() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(1, appointmentRow(date = "20261225", time = "08:30", number = 77, place = "Centro", activity = "Donazione"))

        val item = env.repo.page(AppointmentDirection.UPCOMING).page().items.single()

        assertEquals(LocalDate.of(2026, 12, 25), item.date)
        assertEquals(LocalTime.of(8, 30), item.time)
        assertEquals(RecordKey(12, 77), item.key)
        assertEquals("Centro", item.place)
        assertEquals("Donazione", item.activity)
    }

    @Test
    fun empty_list_is_Success_with_zero_total() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(0)

        val page = env.repo.page(AppointmentDirection.UPCOMING).page()

        assertEquals(emptyList(), page.items)
        assertEquals(0, page.total)
        assertEquals(0, page.remaining)
        assertEquals(2, env.read.requestsSinceWarmUp.size, "count and list are always both asked: the count is not trusted to skip the list")
    }

    @Test
    fun an_absent_count_and_an_absent_list_is_an_empty_page() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.countUrl, entityOk(null))
        env.read.http.enqueue(env.listUrl, entityOk("null"))

        val page = env.repo.page(AppointmentDirection.PAST).page()

        assertEquals(0, page.total)
        assertEquals(emptyList(), page.items)
    }

    @Test
    fun remaining_is_never_negative() {
        assertEquals(0, AppointmentPage(listOf(appt(TODAY), appt(TODAY), appt(TODAY)), total = 1).remaining)
        assertEquals(0, AppointmentPage(emptyList(), total = 0).remaining)
        assertEquals(2, AppointmentPage(listOf(appt(TODAY)), total = 3).remaining)
    }

    // ======================================================================================
    // Order
    // ======================================================================================

    @Test
    fun upcoming_are_sorted_nearest_first() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(
            3,
            appointmentRow(date = "20270120", number = 1),
            appointmentRow(date = "20261225", number = 2),
            appointmentRow(date = "20270105", number = 3),
        )

        val page = env.repo.page(AppointmentDirection.UPCOMING).page()

        assertEquals(listOf(2, 3, 1), page.numbers(), "25/12, 05/01, 20/01")
        assertEquals(listOf(LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 5), LocalDate.of(2027, 1, 20)), page.items.map { it.date })
    }

    @Test
    fun past_are_sorted_most_recent_first() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(
            3,
            appointmentRow(date = "20261001", number = 1, past = true),
            appointmentRow(date = "20261210", number = 2, past = true),
            appointmentRow(date = "20260601", number = 3, past = true),
        )

        val page = env.repo.page(AppointmentDirection.PAST).page()

        assertEquals(listOf(2, 1, 3), page.numbers())
    }

    @Test
    fun appointment_today_comes_first() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(
            4,
            appointmentRow(date = "20261218", number = 1),
            appointmentRow(date = "20261220", number = 2),
            appointmentRow(date = "20261219", number = 3),
            appointmentRow(date = "20261201", number = 4),
        )

        val page = env.repo.page(AppointmentDirection.UPCOMING).page()

        assertEquals(listOf(3, 2, 1, 4), page.numbers(), "today (0 days), tomorrow and yesterday (1 day, future first), then 18 days back")
    }

    @Test
    fun sort_uses_the_injected_clock_not_the_system_one() = guarded {
        val rows = arrayOf(
            appointmentRow(date = "20300601", number = 1),
            appointmentRow(date = "20200601", number = 2),
        )
        val early = Env(today = LocalDate.of(2020, 5, 30))
        early.read.warmUp()
        early.enqueue(2, *rows)
        val late = Env(today = LocalDate.of(2030, 5, 30))
        late.read.warmUp()
        late.enqueue(2, *rows)

        assertEquals(listOf(2, 1), early.repo.page(AppointmentDirection.UPCOMING).page().numbers())
        assertEquals(listOf(1, 2), late.repo.page(AppointmentDirection.UPCOMING).page().numbers())
    }

    @Test
    fun mixed_list_is_a_total_order() {
        val today = LocalDate.of(2026, 12, 19)
        // Future and past at the same distance: the future first. All different (date, time) keys.
        val items = listOf(
            appt(today.minusDays(3), LocalTime.of(9, 0), number = 1),
            appt(today.plusDays(3), LocalTime.of(9, 0), number = 2),
            appt(today.minusDays(1), null, number = 3),
            appt(today.plusDays(3), LocalTime.of(8, 0), number = 4),
            appt(today, LocalTime.of(10, 0), number = 5),
            appt(today.plusDays(10), null, number = 6),
        )
        val expected = listOf(5, 3, 4, 2, 1, 6)

        assertEquals(expected, items.sortedByProximity(today).numbers())
        // Total: whatever the order the server sends them in, the result is the same.
        val seen = mutableSetOf<List<Int>>()
        permute(items) { permutation ->
            seen += permutation.numbers()
            assertEquals(expected, permutation.sortedByProximity(today).numbers())
        }
        assertEquals(720, seen.size, "every one of the 720 orders of the six entries was tried")
    }

    @Test
    fun same_distance_future_before_past_and_identical_entries_keep_the_server_order() {
        val today = LocalDate.of(2026, 12, 19)
        val sameMoment = listOf(
            appt(today.minusDays(2), LocalTime.of(9, 0), number = 10),
            appt(today.plusDays(2), LocalTime.of(9, 0), number = 11),
            appt(today.plusDays(2), LocalTime.of(9, 0), number = 12),
            appt(today.minusDays(2), LocalTime.of(9, 0), number = 13),
        )

        assertEquals(listOf(11, 12, 10, 13), sameMoment.sortedByProximity(today).numbers(), "stable: 11 before 12, 10 before 13")
        assertEquals(listOf(12, 11, 13, 10), sameMoment.reversed().sortedByProximity(today).numbers(), "stable on the reversed input too")
    }

    @Test
    fun null_dates_go_last_and_are_kept() {
        val today = LocalDate.of(2026, 12, 19)
        val items = listOf(
            appt(null, null, number = 1),
            appt(today.plusDays(30), null, number = 2),
            appt(null, LocalTime.of(8, 0), number = 3),
            appt(today.minusDays(30), null, number = 4),
            appt(null, null, number = 5),
        )

        val sorted = items.sortedByProximity(today)

        assertEquals(listOf(2, 4, 1, 3, 5), sorted.numbers(), "dated first (tie: future first), then the undated in the server's order")
        assertEquals(items.size, sorted.size, "nothing is dropped")
    }

    @Test
    fun null_dates_go_last_through_the_repository() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(3, appointmentRow(date = null, number = 1), appointmentRow(date = "20261220", number = 2), appointmentRow(date = "garbage", number = 3))

        val page = env.repo.page(AppointmentDirection.UPCOMING).page()

        assertEquals(listOf(2, 1, 3), page.numbers())
        assertEquals(3, page.items.size)
    }

    @Test
    fun same_day_sorted_by_time_nulls_last() {
        val today = LocalDate.of(2026, 12, 19)
        val day = today.plusDays(2)
        val items = listOf(
            appt(day, null, number = 1),
            appt(day, LocalTime.of(14, 0), number = 2),
            appt(day, LocalTime.of(8, 30), number = 3),
            appt(day, null, number = 4),
        )

        assertEquals(listOf(3, 2, 1, 4), items.sortedByProximity(today).numbers())
    }

    @Test
    fun an_empty_OraXCG_is_a_null_time_and_comes_last_in_its_day() = guarded {
        // Real server: OraXCG can be an empty string (J of the real verification).
        val env = Env()
        env.read.warmUp()
        env.enqueue(
            3,
            appointmentRow(date = "20261222", time = "", number = 1),
            appointmentRow(date = "20261222", time = "07:45", number = 2),
            appointmentRow(date = "20261222", time = null, number = 3),
        )

        val page = env.repo.page(AppointmentDirection.UPCOMING).page()

        assertEquals(listOf(2, 1, 3), page.numbers())
        assertNull(page.items[1].time)
    }

    @Test
    fun sorting_reorders_only_the_downloaded_page() = guarded {
        // The server answers `Data DESC`: with 25 upcoming appointments and a page of 10 it sends the 10 FARTHEST.
        val env = Env()
        env.read.warmUp()
        val farthest = (0 until 10).map { appointmentRow(date = "2027%02d%02d".format(3 + it / 5, 20 - it % 5), number = 100 + it) }
        env.enqueue(25, *farthest.toTypedArray())

        val first = env.repo.page(AppointmentDirection.UPCOMING, maxRows = 10).page()

        assertEquals(25, first.total)
        assertEquals(15, first.remaining, "the UI knows the page is partial")
        assertEquals(10, first.items.size)
        val dates = first.items.map { it.date!! }
        assertEquals(dates.sorted(), dates, "sorted among themselves, nearest first")
        assertTrue(dates.all { it >= LocalDate.of(2027, 3, 16) }, "the nearer ones were not downloaded: the sort cannot invent them")

        // The way to get the real next appointment: maxRows = total.
        val all = (0 until 24).map { appointmentRow(date = "202703%02d".format(1 + it), number = it + 1) } + appointmentRow(date = "20261221", number = 99)
        env.enqueue(25, *all.toTypedArray())

        val second = env.repo.page(AppointmentDirection.UPCOMING, maxRows = first.total).page()

        assertEquals(99, second.numbers().first(), "with the whole list the nearest one is first")
        assertEquals(0, second.remaining)
        val lastList = env.read.requestsSinceWarmUp.last { it.url == env.listUrl }
        assertEquals(25, sentArgument(lastList).getValue("MaxRows").jsonPrimitive.int)
    }

    // ======================================================================================
    // next(): the real "next appointment"
    // ======================================================================================

    /** What the server sends for [count] upcoming appointments: `Data DESC`, so the nearest one (number 99) is the LAST. */
    private fun farthestFirst(count: Int): Array<JsonObject> =
        (0 until count - 1).map { appointmentRow(date = "202703%02d".format(24 - it % 24), number = it + 1) }.toTypedArray() +
            appointmentRow(date = "20261221", number = 99)

    @Test
    fun next_asks_count_then_the_whole_list_and_returns_the_nearest() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(25, *farthestFirst(25))

        val next = env.repo.next()

        assertEquals(99, (next as DataResult.Success).value?.key?.number, "the nearest, though the server sends it last")
        val calls = env.read.requestsSinceWarmUp
        assertEquals(listOf(env.countUrl, env.listUrl), calls.map { it.url }, "two requests, count then list")
        for (call in calls) assertEquals(1, sentArgument(call).getValue("Prossimi").jsonPrimitive.int, "always the upcoming ones")
        assertEquals(25, sentArgument(calls[1]).getValue("MaxRows").jsonPrimitive.int, "maxRows = total")
    }

    @Test
    fun next_with_few_appointments_asks_for_at_least_a_page_of_ten() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(3, appointmentRow(date = "20261230", number = 1), appointmentRow(date = "20261221", number = 2), appointmentRow(date = "20270105", number = 3))

        val next = env.repo.next() as DataResult.Success

        assertEquals(2, next.value?.key?.number)
        assertEquals(10, sentArgument(env.read.requestsSinceWarmUp[1]).getValue("MaxRows").jsonPrimitive.int)
    }

    @Test
    fun next_without_upcoming_appointments_is_Success_null() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(0)

        assertEquals(DataResult.Success(null), env.repo.next())
        assertEquals(2, env.read.requestsSinceWarmUp.size)
    }

    @Test
    fun next_never_asks_for_more_than_the_cap() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(500, *farthestFirst(100))

        val next = env.repo.next()

        assertIs<DataResult.Success<*>>(next)
        assertEquals(MAX_PAGE_ROWS, sentArgument(env.read.requestsSinceWarmUp[1]).getValue("MaxRows").jsonPrimitive.int)
        assertEquals(100, MAX_PAGE_ROWS)
    }

    @Test
    fun next_skips_entries_without_a_date_and_entries_before_today() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(
            4,
            appointmentRow(date = null, number = 1),
            appointmentRow(date = "20261201", number = 2),
            appointmentRow(date = "20261220", number = 3),
            appointmentRow(date = "20261218", number = 4),
        )
        env.enqueue(2, appointmentRow(date = null, number = 1), appointmentRow(date = "20261201", number = 2))

        assertEquals(3, (env.repo.next() as DataResult.Success).value?.key?.number, "the first VALID one: dated and not before today")
        assertEquals(DataResult.Success(null), env.repo.next(), "nothing valid left: no next appointment")
    }

    @Test
    fun next_takes_the_earliest_time_of_the_nearest_day() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(
            3,
            appointmentRow(date = "20261219", time = "14:00", number = 1),
            appointmentRow(date = "20261219", time = "09:00", number = 2),
            appointmentRow(date = "20261219", time = null, number = 3),
        )

        assertEquals(2, (env.repo.next() as DataResult.Success).value?.key?.number)
    }

    @Test
    fun next_failures_are_failures_and_the_list_is_not_asked_when_the_count_fails() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueueFailure(env.countUrl, TransportException(null, "https://example.test/avis/x"))
        env.read.http.enqueue(env.countUrl, entityOk("5"))
        env.read.http.enqueueFailure(env.listUrl, TransportException(500, "https://example.test/avis/x"))
        env.read.http.enqueue(env.countUrl, entityOk("5"))
        env.read.http.enqueue(env.listUrl, entityApplicationError(SERVER_TEXT))
        env.read.http.enqueue(env.countUrl, entityOk("5"))
        env.read.http.enqueue(env.listUrl, entityOk("7"))

        assertEquals(DataResult.Failure(DataError.Offline), env.repo.next())
        assertEquals(0, env.read.http.callsTo(env.listUrl).size)
        assertEquals(DataResult.Failure(DataError.ServerUnavailable(500)), env.repo.next(), "count worked, list failed: no partial answer")
        assertEquals(DataResult.Failure(DataError.ServerMessage(SERVER_TEXT)), env.repo.next())
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.repo.next())
    }

    @Test
    fun next_without_a_session_is_NotLoggedIn_without_requests_and_never_logs_in() = guarded {
        val none = Env(store = InMemorySessionStore())
        assertEquals(DataResult.Failure(DataError.NotLoggedIn), none.repo.next())
        assertEquals(0, none.read.http.calls.size)

        val store = InMemorySessionStore(readSession())
        val env = Env(store = store)
        env.read.warmUp()
        env.enqueue(1, appointmentRow())
        env.repo.next()
        assertEquals(emptyList(), env.read.loginRequests)
        assertEquals(0, store.saveCount + store.clearCount)
    }

    @Test
    fun next_does_not_print_and_uses_the_redacted_types() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(1, appointmentRow(place = "Luogo $TRAP"))

        val result = env.repo.next()

        assertEquals("DataResult.Success(***)", result.toString())
        assertFalse(TRAP in result.toString() + (result as DataResult.Success).value)
    }

    // ======================================================================================
    // "Today" is Italian time, whatever the zone of the device
    // ======================================================================================

    private fun repoAt(env: ReadEnv, instant: String, zone: String, serverZone: java.time.ZoneId? = null): AppointmentRepository {
        val clock = java.time.Clock.fixed(java.time.Instant.parse(instant), java.time.ZoneId.of(zone))
        return if (serverZone == null) AppointmentRepository(env.access, clock) else AppointmentRepository(env.access, clock, serverZone)
    }

    @Test
    fun today_is_the_date_in_Rome_not_the_one_of_the_device_zone() = guarded {
        // 2026-12-19 21:00 in Rome; a device set to Auckland already says 2026-12-20.
        val env = ReadEnv()
        env.warmUp()
        val repo = repoAt(env, "2026-12-19T20:00:00Z", "Pacific/Auckland")
        val countUrl = env.entityUrl("DonatoreAppuntamento", "GetEntitiesCount")
        val listUrl = env.entityUrl("DonatoreAppuntamento", "GetEntities")
        val rows = arrayOf(appointmentRow(date = "20261220", number = 2), appointmentRow(date = "20261219", number = 1))
        repeat(2) {
            env.http.enqueue(countUrl, entityOk("2"))
            env.http.enqueue(listUrl, entityOk(resultOf(*rows)))
        }

        val page = repo.page(AppointmentDirection.UPCOMING) as DataResult.Success
        val next = repo.next() as DataResult.Success

        assertEquals(listOf(1, 2), page.value.numbers(), "today is the 19th: the 19th is first (with the device's date it would be 'past', last)")
        assertEquals(1, next.value?.key?.number)
    }

    @Test
    fun today_in_Rome_can_be_ahead_of_the_device() = guarded {
        // 2026-12-19 23:30 UTC: Rome is already on the 20th (00:30), a device on Honolulu time says the 19th.
        val env = ReadEnv()
        env.warmUp()
        val repo = repoAt(env, "2026-12-19T23:30:00Z", "Pacific/Honolulu")
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntitiesCount"), entityOk("2"))
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntities"), entityOk(resultOf(appointmentRow(date = "20261219", number = 1), appointmentRow(date = "20261220", number = 2))))

        val next = repo.next() as DataResult.Success

        assertEquals(2, next.value?.key?.number, "the 19th is yesterday in Rome")
    }

    @Test
    fun the_zone_of_today_can_be_injected() = guarded {
        val env = ReadEnv()
        env.warmUp()
        val repo = repoAt(env, "2026-12-19T20:00:00Z", "Pacific/Auckland", serverZone = java.time.ZoneOffset.UTC)
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntitiesCount"), entityOk("2"))
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntities"), entityOk(resultOf(appointmentRow(date = "20261220", number = 2), appointmentRow(date = "20261219", number = 1))))

        assertEquals(listOf(1, 2), (repo.page(AppointmentDirection.UPCOMING) as DataResult.Success).value.numbers())
    }

    // ======================================================================================
    // The cap of maxRows
    // ======================================================================================

    @Test
    fun maxRows_above_the_cap_throws_with_a_fixed_message_before_any_request() = guarded {
        val env = Env()
        for (maxRows in listOf(MAX_PAGE_ROWS + 1, 12345, Int.MAX_VALUE)) {
            val error = assertFailsWith<IllegalArgumentException>("maxRows = $maxRows") { env.repo.page(AppointmentDirection.UPCOMING, maxRows) }
            assertEquals("maxRows is above the maximum", error.message, "the message never repeats the value")
        }
        assertEquals(0, env.read.http.calls.size)
    }

    @Test
    fun maxRows_at_the_cap_is_sent() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(0)

        env.repo.page(AppointmentDirection.UPCOMING, MAX_PAGE_ROWS)

        assertEquals(MAX_PAGE_ROWS, sentArgument(env.read.requestsSinceWarmUp[1]).getValue("MaxRows").jsonPrimitive.int)
    }

    // ======================================================================================
    // Same day, past side
    // ======================================================================================

    @Test
    fun on_a_past_day_the_latest_time_comes_first_and_on_a_future_day_the_earliest() {
        val today = LocalDate.of(2026, 12, 19)
        val past = today.minusDays(3)
        val items = listOf(
            appt(past, LocalTime.of(9, 0), number = 1),
            appt(past, LocalTime.of(14, 0), number = 2),
            appt(past, null, number = 3),
            appt(past, LocalTime.of(11, 0), number = 4),
        )

        assertEquals(listOf(2, 4, 1, 3), items.sortedByProximity(today).numbers(), "most recent first, also within the day; no time last")
        val future = items.map { appt(today.plusDays(3), it.time, it.key!!.number) }
        assertEquals(listOf(1, 4, 2, 3), future.sortedByProximity(today).numbers(), "the future side keeps the earliest time first")
    }

    // ======================================================================================
    // Failures
    // ======================================================================================

    @Test
    fun list_failure_after_count_is_Failure() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.countUrl, entityOk("5"))
        env.read.http.enqueueFailure(env.listUrl, TransportException(500, "https://example.test/avis/x"))
        env.read.http.enqueue(env.countUrl, entityOk("5"))
        env.read.http.enqueue(env.listUrl, entityApplicationError(SERVER_TEXT))
        env.read.http.enqueue(env.countUrl, entityOk("5"))
        env.read.http.enqueue(env.listUrl, entityOk("7"))

        assertEquals(DataResult.Failure(DataError.ServerUnavailable(500)), env.repo.page(AppointmentDirection.UPCOMING), "no partial page")
        assertEquals(DataResult.Failure(DataError.ServerMessage(SERVER_TEXT)), env.repo.page(AppointmentDirection.UPCOMING))
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.repo.page(AppointmentDirection.UPCOMING))
    }

    @Test
    fun count_failure_is_Failure_and_the_list_is_not_asked() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueueFailure(env.countUrl, TransportException(null, "https://example.test/avis/x"))
        env.read.http.enqueue(env.countUrl, entityOk("many"))

        assertEquals(DataResult.Failure(DataError.Offline), env.repo.page(AppointmentDirection.UPCOMING))
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.repo.page(AppointmentDirection.UPCOMING))
        assertEquals(0, env.read.http.callsTo(env.listUrl).size)
    }

    @Test
    fun session_expired_is_reported_and_the_session_is_kept() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = Env(store = store)
        env.read.warmUp()
        env.read.http.enqueue(env.countUrl, entityLoginRejected(SERVER_TEXT))
        env.read.enqueueTimestamp()
        env.read.http.enqueue(env.countUrl, entityLoginRejected(SERVER_TEXT))

        val error = env.repo.page(AppointmentDirection.UPCOMING).error()

        assertEquals(DataError.SessionExpired(SERVER_TEXT), error)
        assertEquals(0, env.read.http.callsTo(env.listUrl).size)
        assertEquals(0, store.clearCount)
        assertEquals(0, store.saveCount)
        assertEquals(emptyList(), env.read.loginRequests)
    }

    @Test
    fun no_session_is_NotLoggedIn_without_requests() = guarded {
        val env = Env(store = InMemorySessionStore())

        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.repo.page(AppointmentDirection.UPCOMING))
        assertEquals(0, env.read.http.calls.size)
    }

    @Test
    fun non_positive_maxRows_throws_IllegalArgumentException_before_any_request() = guarded {
        val env = Env()
        for (maxRows in listOf(0, -1, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("maxRows = $maxRows") { env.repo.page(AppointmentDirection.UPCOMING, maxRows) }
        }
        assertEquals(0, env.read.http.calls.size, "not even the handshake, and no count")
    }

    // ======================================================================================
    // Privacy and surface
    // ======================================================================================

    @Test
    fun toString_is_redacted() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue(1, appointmentRow(place = "Luogo $TRAP", activity = "Attivita $TRAP"))

        val result = env.repo.page(AppointmentDirection.UPCOMING)
        val page = result.page()

        assertEquals("AppointmentPage(***)", page.toString())
        assertEquals("DataResult.Success(***)", result.toString())
        assertEquals("Appointment(***)", page.items.single().toString())
        assertEquals("Luogo $TRAP", page.items.single().place, "the text is there for the screen")
        assertFalse(TRAP in page.toString() + result + page.items)
    }

    @Test
    fun failures_do_not_print_the_text_of_the_server() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.countUrl, entityApplicationError("Donatore 12|3456 $TRAP"))

        val result = env.repo.page(AppointmentDirection.UPCOMING)

        assertEquals("Failure(error=ServerMessage(***))", result.toString())
        assertIs<DataError.ServerMessage>(result.error())
    }

    @Test
    fun the_repository_only_reads_and_never_logs_in() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = Env(store = store)
        env.read.warmUp()
        env.enqueue(2, appointmentRow(number = 1), appointmentRow(number = 2))
        env.read.http.enqueue(env.countUrl, entityApplicationError(SERVER_TEXT))

        env.repo.page(AppointmentDirection.UPCOMING)
        env.repo.page(AppointmentDirection.PAST)

        val allowed = setOf(env.countUrl, env.listUrl)
        assertTrue(env.read.requestsSinceWarmUp.all { it.url in allowed })
        assertEquals(emptyList(), env.read.loginRequests)
        assertEquals(0, store.saveCount + store.clearCount)
    }

    @Test
    fun the_surface_is_one_suspend_function_returning_DataResult_and_the_repository_keeps_the_access_and_the_clock() {
        val methods = publicApiMethods(AppointmentRepository::class.java)
        assertEquals(listOf("next", "page"), methods.map { it.name })
        assertTrue(methods.all { isSuspend(it) })
        assertTrue(methods.all { rawClass(suspendResultType(it)) == DataResult::class.java })
        assertEquals(
            setOf(SignedAccess::class.java, java.time.Clock::class.java, java.time.ZoneId::class.java),
            instanceFields(AppointmentRepository::class.java).map { it.type }.toSet(),
        )
        assertEquals(setOf("items", "total"), instanceFields(AppointmentPage::class.java).map { it.name }.toSet())
    }

    /** Calls [action] with every permutation of [items] (Heap's algorithm). */
    private fun <T> permute(items: List<T>, action: (List<T>) -> Unit) {
        val work = items.toMutableList()
        fun heap(size: Int) {
            if (size == 1) {
                action(work.toList())
                return
            }
            for (i in 0 until size) {
                heap(size - 1)
                val swap = if (size % 2 == 0) i else 0
                val t = work[swap]
                work[swap] = work[size - 1]
                work[size - 1] = t
            }
        }
        heap(work.size)
    }
}
