package dev.avisnet.next.data

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DataConfigTest {
    private val tracker = "https://example.test/tracker.json"

    @Test
    fun tracker_location_must_be_https() {
        assertFailsWith<IllegalArgumentException> { DataConfig("http://example.test/tracker.json", 1) }
        assertFailsWith<IllegalArgumentException> { DataConfig("", 1) }
        assertFailsWith<IllegalArgumentException> { DataConfig("example.test/tracker.json", 1) }
        assertFailsWith<IllegalArgumentException> { DataConfig("https://", 1) }
        assertFailsWith<IllegalArgumentException> { DataConfig("https://user:pw@example.test/t", 1) }
        assertEquals(tracker, DataConfig(tracker, 1).trackerLocation)
        // The message is fixed: it does not repeat the URL.
        val error = assertFailsWith<IllegalArgumentException> { DataConfig("http://example.test/secret-tracker", 1) }
        assertFalse("secret-tracker" in error.message.orEmpty())
    }

    @Test
    fun negative_version_rejected() {
        assertFailsWith<IllegalArgumentException> { DataConfig(tracker, -1) }
        assertEquals(0, DataConfig(tracker, 0).installedAppVersion)
        assertEquals(77, DataConfig(tracker, 77).installedAppVersion)
    }

    @Test
    fun handshake_max_age_must_be_positive_and_defaults_to_one_hour() {
        assertEquals(Duration.ofHours(1), DataConfig(tracker, 1).handshakeMaxAge)
        assertFailsWith<IllegalArgumentException> { DataConfig(tracker, 1, handshakeMaxAge = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { DataConfig(tracker, 1, handshakeMaxAge = Duration.ofSeconds(-1)) }
        assertEquals(Duration.ofMillis(1), DataConfig(tracker, 1, handshakeMaxAge = Duration.ofMillis(1)).handshakeMaxAge)
    }

    @Test
    fun both_write_switches_are_disabled_by_default() {
        val config = DataConfig(tracker, 1)
        assertFalse(config.bookingWritesEnabled)
        assertFalse(config.deviceRegistrationEnabled)
    }

    @Test
    fun switches_are_independent() {
        val booking = DataConfig(tracker, 1, bookingWritesEnabled = true)
        assertTrue(booking.bookingWritesEnabled)
        assertFalse(booking.deviceRegistrationEnabled)
        val device = DataConfig(tracker, 1, deviceRegistrationEnabled = true)
        assertFalse(device.bookingWritesEnabled)
        assertTrue(device.deviceRegistrationEnabled)
        val both = DataConfig(tracker, 1, bookingWritesEnabled = true, deviceRegistrationEnabled = true)
        assertTrue(both.bookingWritesEnabled && both.deviceRegistrationEnabled)
    }

    @Test
    fun a_stray_positional_argument_cannot_switch_a_write_on() {
        // Review of Task 8, M6 (Ruling T8-R16): `DataConfig(url, version, true)` must not compile as "bookings on". The first
        // optional parameter is the handshake lifetime (a `Duration`, which a Boolean cannot be mistaken for); the write
        // switches come after it, so enabling one by position takes a deliberate `Duration` first.
        val full = DataConfig::class.java.declaredConstructors.single { !it.isSynthetic && it.parameterCount == 6 }

        assertEquals(listOf(String::class.java, Int::class.javaPrimitiveType, Duration::class.java), full.parameterTypes.take(3))
        assertEquals(List(3) { Boolean::class.javaPrimitiveType }, full.parameterTypes.drop(3))
    }

    @Test
    fun toString_is_redacted() {
        val text = DataConfig("https://example.test/secret-tracker.json", 4242).toString()
        assertEquals("DataConfig(***)", text)
        assertFalse("secret-tracker" in text)
        assertFalse("4242" in text)
    }
}
