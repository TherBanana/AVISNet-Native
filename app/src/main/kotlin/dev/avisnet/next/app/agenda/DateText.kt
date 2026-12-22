package dev.avisnet.next.app.agenda

import dev.avisnet.next.app.card.midSentence
import dev.avisnet.next.app.card.sentenceCased
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Il fuso in cui si decide che giorno e' oggi. */
internal val ROME: ZoneId = ZoneId.of("Europe/Rome")

private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.ITALY)
private val monthYear = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ITALY)
private val dayMonth = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ITALY)

internal fun weekdayText(date: LocalDate): String = date.format(weekday)

internal fun monthYearText(date: LocalDate): String = date.format(monthYear)

internal fun dayText(date: LocalDate): String = "%02d".format(Locale.ITALY, date.dayOfMonth)

internal fun timeText(time: LocalTime): String = "%d:%02d".format(Locale.ITALY, time.hour, time.minute)

/** "Ore 8:30, sangue intero", con quello che c'e'; `null` se non c'e' niente. */
internal fun timeAndActivity(time: LocalTime?, activity: String?): String? = when {
    time == null -> activity?.sentenceCased()
    activity == null -> "Ore ${timeText(time)}"
    else -> "Ore ${timeText(time)}, ${activity.midSentence()}"
}

/** "Donazione di sangue intero"; il server puo' non dire di che tipo, o dirlo gia' per intero. */
internal fun donationTitle(activity: String?): String = when {
    activity == null -> "Donazione"
    activity.startsWith("donazione", ignoreCase = true) -> activity.sentenceCased()
    else -> "Donazione di ${activity.midSentence()}"
}

/** Quando e' arrivato un avviso: "Oggi, 9:12", "Ieri, 11:00", "Venerdì 18 dicembre" (con l'anno se non e' questo). */
internal fun momentText(date: LocalDate?, time: LocalTime?, today: LocalDate): String? {
    if (date == null) return null
    val clock = time?.let { ", ${timeText(it)}" }.orEmpty()
    return when (date) {
        today -> "Oggi$clock"
        today.minusDays(1) -> "Ieri$clock"
        else -> {
            val day = date.format(dayMonth).replaceFirstChar { it.titlecase(Locale.ITALY) }
            if (date.year == today.year) day else "$day ${date.year}"
        }
    }
}
