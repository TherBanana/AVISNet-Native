package dev.avisnet.next.data

import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

/** The reduced view of the session that `:app` gets (review of Task 8, I2): the province and nothing else. */
class SessionInfoTest {
    private val root = "https://example.test/avis"

    private fun session(province: SelectedProvince = SelectedProvince("12", root), salted: String = TEST_SALTED, donor: String = "3456") =
        Session(province, Credentials(DonorIdentity("12", donor), salted))

    @Test
    fun it_holds_the_province_only() {
        val info = session().toInfo()

        assertEquals(SelectedProvince("12", root), info.province)
        // The shape is the guarantee: one field, the province. A second one (credentials, identity, password) must be a decision.
        assertEquals(listOf("province" to SelectedProvince::class.java), instanceFields(SessionInfo::class.java).map { it.name to it.type })
    }

    @Test
    fun the_credentials_do_not_change_it() {
        assertEquals(session().toInfo(), session(salted = "OTHER-SALTED", donor = "9999").toInfo())
        assertEquals(session().toInfo().hashCode(), session(salted = "OTHER-SALTED", donor = "9999").toInfo().hashCode())
    }

    @Test
    fun another_province_is_another_info() {
        val info = session().toInfo()

        assertNotEquals(info, session(SelectedProvince("13", root)).toInfo())
        assertNotEquals(info, session(SelectedProvince("12", "https://example.test/other")).toInfo())
        assertNotEquals<Any?>(info, null)
        assertNotEquals<Any?>(info, "SessionInfo")
        assertEquals(info, info)
    }

    @Test
    fun toString_is_redacted() {
        val text = session(SelectedProvince("98765", root), salted = "SALTED-SECRET", donor = "43210").toInfo().toString()

        assertEquals("SessionInfo(***)", text)
        for (secret in listOf("98765", "43210", "SALTED-SECRET", "example.test")) assertFalse(secret in text, "toString prints $secret")
    }
}
