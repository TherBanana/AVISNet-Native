package dev.avisnet.next.protocol

import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField

/** Raised when a server timestamp is not a valid `yyyyMMddHHmmssSSS` date-time. */
class InvalidServerTimestampException(val raw: String, cause: Throwable? = null) :
    Exception("Invalid server timestamp: '${raw.take(40)}'", cause)

/**
 * Produces the request `Timestamp` the server expects: its own local wall-clock time as
 * `yyyyMMddHHmmssSSS` (17 digits), computed as `device now + delta`.
 *
 * The delta is `server timestamp (read as a local date-time in [zone]) - device now`, computed
 * once by [calibrate] and reused. Signed calls must calibrate first: the delta-0 fallback in
 * [timestamp] exists only for parity with the legacy client's dialect D and is a wrong-clock
 * hazard whenever the device clock or zone differ from the server's.
 * The delta is wall-clock based, so a device DST transition between [calibrate] and [timestamp]
 * can shift the result by one hour, as in the legacy client.
 *
 * Reads and writes of the delta are atomic and visible across threads; concurrent [calibrate]
 * calls are last-writer-wins. Use one clock per session / province server; serializing the
 * "calibrate once" step is the caller's job.
 */
class ServerClock(
    private val now: () -> Instant = { Instant.now() },
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    @Volatile
    private var delta: Duration? = null

    val isCalibrated: Boolean get() = delta != null

    /**
     * Sets the delta from the timestamp the server returned.
     * On failure throws [InvalidServerTimestampException] and leaves the previous state untouched.
     */
    fun calibrate(serverTimestamp: String) {
        val server = parse(serverTimestamp)
        delta = Duration.between(deviceLocalNow(), server)
    }

    /** Forgets the delta (new session or server change). */
    fun reset() {
        delta = null
    }

    /** The current server-side wall-clock time, always 17 characters. */
    fun timestamp(): String = FORMAT.format(deviceLocalNow().plus(delta ?: Duration.ZERO))

    private fun deviceLocalNow(): LocalDateTime = LocalDateTime.ofInstant(now(), zone)

    private fun parse(raw: String): LocalDateTime {
        if (raw.length != TIMESTAMP_LENGTH || !raw.all { it in '0'..'9' }) {
            throw InvalidServerTimestampException(raw)
        }
        return try {
            LocalDateTime.parse(raw, FORMAT)
        } catch (e: DateTimeException) {
            throw InvalidServerTimestampException(raw, e)
        }
    }

    private companion object {
        const val TIMESTAMP_LENGTH = 17

        // Every field has a fixed width (no adjacent-value inference), so it behaves the same on
        // Android's older java.time; STRICT rejects month 13, Feb 30, hour 24, ...
        val FORMAT: DateTimeFormatter = DateTimeFormatterBuilder()
            .appendValue(ChronoField.YEAR, 4)
            .appendValue(ChronoField.MONTH_OF_YEAR, 2)
            .appendValue(ChronoField.DAY_OF_MONTH, 2)
            .appendValue(ChronoField.HOUR_OF_DAY, 2)
            .appendValue(ChronoField.MINUTE_OF_HOUR, 2)
            .appendValue(ChronoField.SECOND_OF_MINUTE, 2)
            .appendValue(ChronoField.MILLI_OF_SECOND, 3)
            .toFormatter()
            .withResolverStyle(ResolverStyle.STRICT)
    }
}
