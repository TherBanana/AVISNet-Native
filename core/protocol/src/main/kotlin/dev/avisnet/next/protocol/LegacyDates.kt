package dev.avisnet.next.protocol

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * A date with an optional time of day, read from a legacy `date8` or `datetime14` value.
 * [time] is `null` for a date-only value or an invalid time. Wall-clock values of the province
 * server (no zone). [toString] is redacted: appointment and donation dates are personal data.
 */
internal class LegacyMoment(val date: LocalDate, val time: LocalTime?) {
    override fun toString(): String = "LegacyMoment(***)"
}

/**
 * Date and time formats of the legacy protocol (docs/api/00-overview.md, sec. 6.1): `date8`
 * `yyyyMMdd`, `datetime14` `yyyyMMddHHmmss` and `time5` `H:mm`/`HH:mm`. Parsers never throw: a
 * value that is not a date is `null`. All values are server wall-clock time, never converted.
 *
 * "No date" includes any year before 1900: .NET's `DateTime.MinValue` formats as `00010101` (and
 * `00010101000000`), a plausible backend placeholder and not a real donation or appointment date.
 */
internal object LegacyDates {
    private const val MIN_YEAR = 1900
    private const val DATE_LENGTH = 8
    private const val DATETIME_LENGTH = 14

    /** `yyyyMMdd` (after `trim`) to a date; placeholders, bad shapes and impossible dates are `null`. */
    fun parseDate8(text: String?): LocalDate? {
        val t = text?.trim() ?: return null
        if (t.length != DATE_LENGTH || !t.all { it in '0'..'9' }) return null
        val date = try {
            LocalDate.of(t.substring(0, 4).toInt(), t.substring(4, 6).toInt(), t.substring(6).toInt())
        } catch (_: DateTimeException) {
            return null
        }
        return date.takeIf { it.year >= MIN_YEAR }
    }

    /** `H:mm` or `HH:mm` (hour 0-23, minutes 0-59); seconds or anything else is `null`. */
    fun parseTime(text: String?): LocalTime? {
        val parts = text?.trim()?.split(':') ?: return null
        if (parts.size != 2) return null
        val (hour, minute) = parts
        if (hour.length !in 1..2 || minute.length != 2) return null
        if (!hour.all { it in '0'..'9' } || !minute.all { it in '0'..'9' }) return null
        return try {
            LocalTime.of(hour.toInt(), minute.toInt())
        } catch (_: DateTimeException) {
            null
        }
    }

    /**
     * 8 digits (date only) or 14 digits (`yyyyMMddHHmmss`). The date follows [parseDate8], so a
     * placeholder or pre-1900 date is `null`; an invalid time on a valid date keeps the date and
     * has `time == null`. Any other length is `null`.
     */
    fun parseMoment(text: String?): LegacyMoment? {
        val t = text?.trim() ?: return null
        return when (t.length) {
            DATE_LENGTH -> parseDate8(t)?.let { LegacyMoment(it, null) }
            DATETIME_LENGTH -> parseDate8(t.substring(0, DATE_LENGTH))?.let { LegacyMoment(it, parseCompactTime(t.substring(DATE_LENGTH))) }
            else -> null
        }
    }

    /** `yyyyMMdd`, the format of date fields in requests. */
    fun formatDate8(date: LocalDate): String = DateTimeFormatter.BASIC_ISO_DATE.format(date)

    /** `HHmmss`, six digits. */
    private fun parseCompactTime(digits: String): LocalTime? {
        if (!digits.all { it in '0'..'9' }) return null
        return try {
            LocalTime.of(digits.substring(0, 2).toInt(), digits.substring(2, 4).toInt(), digits.substring(4).toInt())
        } catch (_: DateTimeException) {
            null
        }
    }
}
