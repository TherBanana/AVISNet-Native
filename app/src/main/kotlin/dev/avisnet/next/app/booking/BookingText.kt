package dev.avisnet.next.app.booking

import dev.avisnet.next.app.agenda.timeText
import dev.avisnet.next.app.card.dayAndMonth
import dev.avisnet.next.protocol.BookingDay
import dev.avisnet.next.protocol.BookingWeek
import dev.avisnet.next.protocol.TimeSlot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val shortWeekday = DateTimeFormatter.ofPattern("EEE", Locale.ITALY)
private val spokenDay = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ITALY)

internal fun shortWeekday(date: LocalDate): String = date.format(shortWeekday)

internal fun spokenDay(date: LocalDate): String = date.format(spokenDay)

/** "11–16 gennaio", "28 dicembre – 2 gennaio", da quello che si vede. */
internal fun rangeText(days: List<LocalDate>): String {
    val first = days.firstOrNull() ?: return ""
    val last = days.last()
    return when {
        first == last -> first.dayAndMonth()
        first.month == last.month -> "${first.dayOfMonth}–${last.dayAndMonth()}"
        else -> "${first.dayAndMonth()} – ${last.dayAndMonth()}"
    }
}

/** I giorni da disegnare: tutta la settimana, senza la domenica se non e' prenotabile; se non e' una settimana, solo quelli liberi. */
internal fun shownDays(week: BookingWeek, free: List<BookingDay>): List<LocalDate> {
    val open = free.map { it.date }.distinct().sorted()
    val length = ChronoUnit.DAYS.between(week.start, week.end)
    if (length !in 0..6) return open
    val all = (0..length).map { week.start.plusDays(it) }.filter { it.dayOfWeek != DayOfWeek.SUNDAY || it in open }
    return (all + open).distinct().sorted()
}

internal fun TimeSlot.shown(): String = time?.let(::timeText) ?: timeText
