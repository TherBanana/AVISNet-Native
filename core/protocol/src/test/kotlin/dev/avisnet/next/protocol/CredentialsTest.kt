package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CredentialsTest {
    private val identity = DonorIdentity("12", "3456")

    @Test
    fun salted_password_matches_documented_vector() {
        assertEquals(
            "ApenuLwaz67Lh7iC4U6XMZ8QrSvMNtG4z6Jy2BcdIO1n92fpeNFB3tz52QJmxNdxyWlXN/vwvYVn3hrxLxqv+A==",
            SaltedPassword.derive("1234", identity),
        )
    }

    @Test
    fun credentials_toString_hides_secret() {
        val text = Credentials(identity, "SECRET-SALTED").toString()

        assertFalse(text.contains("SECRET-SALTED"))
        assertFalse(text.contains("3456"))
        assertFalse(text.contains("12"))
    }

    @Test
    fun donor_identity_toString_hides_personal_data() {
        val text = identity.toString()

        assertFalse(text.contains("3456"))
        assertFalse(text.contains("12"))
    }

    @Test
    fun userName_joins_with_pipe() {
        assertEquals("12|3456", identity.userName)
    }
}
