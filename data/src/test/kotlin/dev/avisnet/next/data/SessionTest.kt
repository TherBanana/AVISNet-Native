package dev.avisnet.next.data

import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import dev.avisnet.next.protocol.Province
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SessionTest {
    private val root = "https://example.test/avis"

    private fun session(
        province: SelectedProvince = SelectedProvince("12", root),
        sectionId: String = "12",
        donorNumber: String = "3456",
        salted: String = TEST_SALTED,
    ) = Session(province, Credentials(DonorIdentity(sectionId, donorNumber), salted))

    // ---- Session ----

    @Test
    fun equals_hashCode_compare_province_identity_and_salted_password() {
        val base = session()
        assertEquals(base, session())
        assertEquals(base.hashCode(), session().hashCode())
        assertEquals(base, base)
        assertNotEquals<Any?>(base, null)
        assertNotEquals<Any?>(base, "Session")
        // Each of the four values counts, one at a time.
        assertNotEquals(base, session(province = SelectedProvince("13", root)))
        assertNotEquals(base, session(province = SelectedProvince("12", "https://example.test/other")))
        assertNotEquals(base, session(sectionId = "13"))
        assertNotEquals(base, session(donorNumber = "3457"))
        assertNotEquals(base, session(salted = TEST_SALTED + "x"))
        // Equal sessions have equal hash codes; the hash is sensitive to the salted password too.
        assertNotEquals(base.hashCode(), session(salted = TEST_SALTED + "x").hashCode())
    }

    @Test
    fun toString_is_redacted() {
        val text = session(sectionId = "98765", donorNumber = "43210", salted = "SALTED-SECRET").toString()
        assertEquals("Session(***)", text)
        for (secret in listOf("98765", "43210", "SALTED-SECRET", "example.test", "12")) {
            assertFalse(secret in text, "toString prints $secret")
        }
    }

    @Test
    fun session_holds_no_pin_field() {
        // Exactly these fields, and everything they hold (SelectedProvince, Credentials, DonorIdentity): a PIN,
        // a contact, a name or a birth date added anywhere in the chain breaks this test.
        assertEquals(
            setOf(
                "Session.province",
                "Session.credentials",
                "SelectedProvince.id",
                "SelectedProvince.webServiceRoot",
                "Credentials.identity",
                "Credentials.saltedPassword",
                "DonorIdentity.sectionId",
                "DonorIdentity.donorNumber",
            ),
            reachableFieldNames(Session::class.java),
        )
        // The declared fields of Session itself, private ones included.
        assertEquals(listOf("credentials", "province"), instanceFields(Session::class.java).map { it.name }.sorted())
        assertEquals(listOf("id", "webServiceRoot"), instanceFields(SelectedProvince::class.java).map { it.name }.sorted())
    }

    @Test
    fun the_field_guard_fails_on_a_fake_session_with_a_pin_or_a_contact() {
        // The same guard, over fake classes: it must see a PIN or a contact held directly or in a nested type.
        class FakeContact(val phone: String)
        class FakeSession(val pin: String, val contact: FakeContact)
        val names = reachableFieldNames(FakeSession::class.java)
        assertTrue("FakeSession.pin" in names)
        assertTrue("FakeContact.phone" in names)
        // So the exact-set assertion of the real guard cannot pass on such a class.
        assertNotEquals(setOf("FakeSession.pin", "FakeSession.contact"), names)
    }

    @Test
    fun the_public_surface_of_the_session_types_takes_no_pin() {
        assertEquals(
            setOf(listOf(SelectedProvince::class.java, Credentials::class.java)),
            Session::class.java.declaredConstructors.map { it.parameterTypes.toList() }.toSet(),
        )
        // No function of Session takes a String (a PIN could only travel as one): equals(Object) is the only one with a parameter.
        for (method in publicApiMethods(Session::class.java)) {
            assertFalse(
                method.parameterTypes.any { it == String::class.java },
                "Session.${method.name} takes a String",
            )
        }
        assertEquals(
            listOf("equals", "getCredentials", "getProvince", "hashCode", "toString"),
            publicApiMethods(Session::class.java).map { it.name },
        )
    }

    // ---- SelectedProvince ----

    @Test
    fun selected_province_rejects_blank_values_and_non_https() {
        assertFailsWith<IllegalArgumentException> { SelectedProvince("", root) }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("  ", root) }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "   ") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "http://example.test/avis") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "ftp://example.test/avis") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "example.test/avis") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "https://") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "https:///avis") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "https://user:pw@example.test/avis") }
        assertFailsWith<IllegalArgumentException> { SelectedProvince("12", "https://example.test/a b") }
        // https is accepted, in any letter case and with the trailing slash.
        SelectedProvince("12", root)
        SelectedProvince("12", "$root/")
        SelectedProvince("12", "HTTPS://example.test/avis")
    }

    @Test
    fun the_rejection_messages_never_repeat_the_value() {
        val secret = "secret-province-root"
        for (build in listOf<() -> Any>(
            { SelectedProvince("12", "http://example.test/$secret") },
            { SelectedProvince("12", "ftp://$secret") },
        )) {
            val error = assertFailsWith<IllegalArgumentException> { build() }
            assertNotNull(error.message)
            assertFalse(secret in error.message.orEmpty())
        }
        val blankId = assertFailsWith<IllegalArgumentException> { SelectedProvince(" ", root) }
        assertFalse("example.test" in blankId.message.orEmpty())
    }

    @Test
    fun selected_province_toString_is_redacted() {
        val province = SelectedProvince("77", "https://example.test/secret-root")
        assertEquals("SelectedProvince(***)", province.toString())
        assertFalse("secret-root" in province.toString())
        assertFalse("77" in province.toString())
        // Still a value type.
        assertEquals(province, SelectedProvince("77", "https://example.test/secret-root"))
        assertEquals(province.hashCode(), SelectedProvince("77", "https://example.test/secret-root").hashCode())
    }

    @Test
    fun Province_toSelected_copies_id_and_root() {
        val province = Province("12", "Name", mapOf("it" to "Nome"), root, 1)
        assertEquals(SelectedProvince("12", root), province.toSelected())
        // A tracker entry with a clear-text root cannot become a selection.
        assertFailsWith<IllegalArgumentException> {
            Province("12", "Name", emptyMap(), "http://example.test/avis", 1).toSelected()
        }
        assertFailsWith<IllegalArgumentException> { Province("", "Name", emptyMap(), root, 1).toSelected() }
    }
}
