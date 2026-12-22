package dev.avisnet.next.protocol

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

/** Pins the seam between [ServerClock] and [PinSigner] with the vectors of docs/api/00-overview.md 4.2-4.3. */
class ComposedSignatureTest {
    @Test
    fun clock_timestamp_feeds_pin_signature() {
        val clock = ServerClock(now = { Instant.parse("2026-12-18T10:15:30.123Z") }, zone = ZoneId.of("UTC"))
        val timestamp = clock.timestamp()
        assertEquals("20261218101530123", timestamp)

        val saltedPassword = "ApenuLwaz67Lh7iC4U6XMZ8QrSvMNtG4z6Jy2BcdIO1n92fpeNFB3tz52QJmxNdxyWlXN/vwvYVn3hrxLxqv+A=="
        assertEquals(
            "9aOXmTVr83X3A+elvNKmgZnT+C2CGjs2eudABoj+7cjPr8Qrcj5hf1Aq87Oo0Qkm7eBMSrOTwrYc7J1/2i0LRA==",
            PinSigner.sign(saltedPassword, timestamp),
        )
    }
}
