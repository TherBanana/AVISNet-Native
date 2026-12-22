package dev.avisnet.next.protocol

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerClockTest {
    private val utc = ZoneId.of("UTC")

    private class FakeNow(var instant: Instant) {
        operator fun invoke(): Instant = instant
    }

    @Test
    fun uncalibrated_uses_device_local_time() {
        val clock = ServerClock(now = { Instant.parse("2026-12-18T09:30:05.007Z") }, zone = utc)

        assertFalse(clock.isCalibrated)
        assertEquals("20261218093005007", clock.timestamp())
    }

    @Test
    fun calibrated_adds_server_delta() {
        val now = FakeNow(Instant.parse("2026-12-18T09:30:05.007Z"))
        val clock = ServerClock(now = now::invoke, zone = utc)

        clock.calibrate("20261218093105007") // server is 60 s ahead

        assertTrue(clock.isCalibrated)
        assertEquals("20261218093105007", clock.timestamp())

        now.instant = now.instant.plusSeconds(10) // delta stays fixed while time flows
        assertEquals("20261218093115007", clock.timestamp())
    }

    @Test
    fun server_wall_clock_wins_over_device_timezone() {
        val tokyo = ZoneId.of("Asia/Tokyo") // UTC+9: device local time is 18:30:05.007
        val clock = ServerClock(now = { Instant.parse("2026-12-18T09:30:05.007Z") }, zone = tokyo)

        assertEquals("20261218183005007", clock.timestamp())

        clock.calibrate("20261218093005007") // server declares its own local wall clock

        assertEquals("20261218093005007", clock.timestamp())
    }

    @Test
    fun pads_zero_fields_to_17_chars() {
        val clock = ServerClock(now = { Instant.parse("2026-01-02T03:04:05.000Z") }, zone = utc)

        val timestamp = clock.timestamp()

        assertEquals("20260102030405000", timestamp)
        assertEquals(17, timestamp.length)
    }

    @Test
    fun rejects_malformed_server_timestamp() {
        val malformed = listOf(
            "",
            "abc",
            "2026121809300500", // 16 digits
            "202612180930050071", // 18 digits
            "20261318093005007", // month 13
            "20260230093005007", // Feb 30
            "20261218240000000", // hour 24
            "20261218093060007", // second 60
            "2026121809300500a", // non-digit
            " 0261218093005007", // leading space
            "+0261218093005007", // leading plus sign
            "2026121809300500\u0667", // Arabic-Indic digit seven
            "20270229093005007", // Feb 29 in a non-leap year
        )
        for (raw in malformed) {
            val clock = ServerClock(now = { Instant.parse("2026-12-18T09:30:05.007Z") }, zone = utc)

            val error = assertFailsWith<InvalidServerTimestampException>("input: '$raw'") {
                clock.calibrate(raw)
            }

            assertEquals(raw, error.raw)
            assertFalse(clock.isCalibrated, "input: '$raw'")
        }
    }

    @Test
    fun failed_calibration_keeps_previous_state() {
        val clock = ServerClock(now = { Instant.parse("2026-12-18T09:30:05.007Z") }, zone = utc)
        clock.calibrate("20261218093105007")

        assertFailsWith<InvalidServerTimestampException> { clock.calibrate("20261318093005007") }

        assertTrue(clock.isCalibrated)
        assertEquals("20261218093105007", clock.timestamp())
    }

    @Test
    fun reset_forgets_delta() {
        val clock = ServerClock(now = { Instant.parse("2026-12-18T09:30:05.007Z") }, zone = utc)
        clock.calibrate("20261218093105007")

        clock.reset()

        assertFalse(clock.isCalibrated)
        assertEquals("20261218093005007", clock.timestamp())
    }

    @Test
    fun second_calibrate_replaces_delta_instead_of_accumulating() {
        val clock = ServerClock(now = { Instant.parse("2026-12-18T09:30:05.007Z") }, zone = utc)

        clock.calibrate("20261218093105007") // +60 s
        clock.calibrate("20261218093025007") // +20 s

        assertEquals("20261218093025007", clock.timestamp())
    }

    @Test
    fun sub_millisecond_now_is_truncated_not_rounded() {
        val clock = ServerClock(now = { Instant.parse("2026-12-18T09:30:05.0079999Z") }, zone = utc)

        assertEquals("20261218093005007", clock.timestamp())
    }

    @Test
    fun negative_delta_across_midnight_and_year_rollover() {
        val now = FakeNow(Instant.parse("2027-01-01T00:00:30Z"))
        val clock = ServerClock(now = now::invoke, zone = utc)

        clock.calibrate("20261231235950000") // server is 40 s behind, still in the previous year

        assertEquals("20261231235950000", clock.timestamp())

        now.instant = now.instant.plusSeconds(1)
        assertEquals("20261231235951000", clock.timestamp())
    }
}
