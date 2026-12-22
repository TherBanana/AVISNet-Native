package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LegacyDatesTest {
    @Test
    fun parseDate8_reads_yyyyMMdd() {
        assertEquals(LocalDate.of(2026, 12, 18), LegacyDates.parseDate8("20261218"))
        assertEquals(LocalDate.of(1980, 1, 31), LegacyDates.parseDate8(" 19800131 "))
    }

    @Test
    fun parseDate8_treats_sentinels_as_no_date() { // [RF3]
        for (text in listOf(null, "", " ", "00000000", "00010101", "18991231")) {
            assertNull(LegacyDates.parseDate8(text), "expected no date: $text")
        }
    }

    @Test
    fun parseDate8_rejects_malformed_and_impossible_dates() { // [RF3]
        for (text in listOf(
            "2026-12-18", "2026121", "202612181", "20261318", "20260230", "2026121a", "２０２６１２１８",
        )) {
            assertNull(LegacyDates.parseDate8(text), "expected no date: $text")
        }
    }

    @Test
    fun parseTime_accepts_H_mm_and_HH_mm() {
        assertEquals(LocalTime.of(10, 15), LegacyDates.parseTime("10:15"))
        assertEquals(LocalTime.of(9, 5), LegacyDates.parseTime("9:05"))
        assertEquals(LocalTime.MIDNIGHT, LegacyDates.parseTime("00:00"))
    }

    @Test
    fun parseTime_rejects_invalid_values() { // [RF3]
        for (text in listOf("24:00", "10:60", "10:15:00", "1015", "", null, "ab:cd")) {
            assertNull(LegacyDates.parseTime(text), "expected no time: $text")
        }
    }

    @Test
    fun parseMoment_reads_date_only_and_datetime14() {
        val dateOnly = assertNotNull(LegacyDates.parseMoment("20261218"))
        assertEquals(LocalDate.of(2026, 12, 18), dateOnly.date)
        assertNull(dateOnly.time)

        val full = assertNotNull(LegacyDates.parseMoment("20261218101530"))
        assertEquals(LocalDate.of(2026, 12, 18), full.date)
        assertEquals(LocalTime.of(10, 15, 30), full.time)
    }

    @Test
    fun parseMoment_keeps_the_date_when_the_time_is_invalid() {
        val moment = assertNotNull(LegacyDates.parseMoment("20261218999999"))
        assertEquals(LocalDate.of(2026, 12, 18), moment.date)
        assertNull(moment.time)
    }

    @Test
    fun parseMoment_is_null_for_no_date_or_other_lengths() { // [RF3]
        for (text in listOf(
            "00000000", "00000000000000", "00010101", "00010101000000", "18991231235959", "", null,
            "2026121810", "2026-12-18 10:15",
        )) {
            assertNull(LegacyDates.parseMoment(text), "expected no moment: $text")
        }
    }

    @Test
    fun formatDate8_round_trips() {
        assertEquals("20261218", LegacyDates.formatDate8(LocalDate.of(2026, 12, 18)))
        assertEquals("19800131", LegacyDates.formatDate8(LocalDate.of(1980, 1, 31)))
        assertEquals(LocalDate.of(1980, 1, 31), LegacyDates.parseDate8(LegacyDates.formatDate8(LocalDate.of(1980, 1, 31))))
    }
}
