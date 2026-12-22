package dev.avisnet.next.app.agenda

import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DateTextTest {
    private val today = LocalDate.of(2026, 12, 22)

    @Test fun parts_of_a_date_are_in_italian() {
        val date = LocalDate.of(2027, 1, 7)
        assertEquals("giovedì", weekdayText(date))
        assertEquals("gennaio 2027", monthYearText(date))
        assertEquals("07", dayText(date))
        assertEquals("8:05", timeText(LocalTime.of(8, 5)))
    }

    @Test fun time_and_activity_use_what_is_there() {
        val time = LocalTime.of(8, 30)
        assertEquals("Ore 8:30, sangue intero", timeAndActivity(time, "Sangue intero"))
        assertEquals("Ore 8:30", timeAndActivity(time, null))
        assertEquals("Plasma", timeAndActivity(null, "Plasma"))
        assertNull(timeAndActivity(null, null))
        assertEquals("Ore 8:30, plasma", timeAndActivity(time, "PLASMA"))
    }

    @Test fun donation_titles() {
        assertEquals("Donazione di sangue intero", donationTitle("Sangue intero"))
        assertEquals("Donazione di sangue intero", donationTitle("SANGUE INTERO"))
        assertEquals("Donazione", donationTitle(null))
        assertEquals("Donazione di plasma", donationTitle("Donazione di plasma"))
    }

    @Test fun moments_are_relative_for_two_days_then_dated() {
        assertEquals("Oggi, 9:12", momentText(today, LocalTime.of(9, 12), today))
        assertEquals("Ieri, 11:00", momentText(today.minusDays(1), LocalTime.of(11, 0), today))
        assertEquals("Ieri", momentText(today.minusDays(1), null, today))
        assertEquals("Venerdì 18 dicembre", momentText(LocalDate.of(2026, 12, 18), LocalTime.NOON, today))
        assertEquals("Ieri", momentText(LocalDate.of(2026, 12, 31), null, LocalDate.of(2027, 1, 1)))
        assertEquals("Lunedì 28 dicembre 2026", momentText(LocalDate.of(2026, 12, 28), null, LocalDate.of(2027, 1, 5)))
        assertNull(momentText(null, LocalTime.NOON, today))
    }
}
