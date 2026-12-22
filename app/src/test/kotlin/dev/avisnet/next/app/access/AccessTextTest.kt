package dev.avisnet.next.app.access

import androidx.compose.ui.text.AnnotatedString
import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceConfig
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class AccessTextTest {
    private fun provinces(vararg names: String) = names.map { Province(it, it, emptyMap(), "https://example.test", 1) }

    @Test fun search_ignores_case_and_accents_and_sorts_in_italian() {
        val all = provinces("Ùdine", "Forlì", "Aosta", "Urbino", "L'Aquila")
        assertEquals(listOf("Aosta", "Forlì", "L'Aquila", "Ùdine", "Urbino"), searchProvinces(all, "").map { it.name })
        assertEquals(listOf("Forlì"), searchProvinces(all, " FORLI ").map { it.name })
        assertEquals(listOf("L'Aquila"), searchProvinces(all, "l’aq").map { it.name })
        assertEquals(emptyList(), searchProvinces(all, "zz"))
    }

    @Test fun the_contact_is_an_email_with_an_at_and_a_cleaned_phone_otherwise() {
        assertEquals(Contact.Email("mario@example.test"), toContact("  mario@example.test "))
        assertEquals(Contact.Phone("+395550142"), toContact("+39 (555) 01-4.2"))
    }

    @Test fun contacts_are_validated_against_what_the_province_allows() {
        val both = Channels(sms = true, email = true)
        assertEquals(FieldError.CONTACT_MISSING, contactError("  ", both))
        assertEquals(FieldError.PHONE_INVALID, contactError("abc", both))
        assertEquals(FieldError.EMAIL_INVALID, contactError("mario@x", both))
        assertNull(contactError("555 0142", both))
        assertNull(contactError("mario@example.test", both))
        assertEquals(FieldError.USE_PHONE, contactError("mario@example.test", Channels(sms = true, email = false)))
        assertEquals(FieldError.USE_EMAIL, contactError("555 0142", Channels(sms = false, email = true)))
    }

    @Test fun a_channel_is_forbidden_only_by_a_zero() {
        fun of(sms: String?, email: String?) = channels(
            ProvinceConfig(1, listOfNotNull(sms?.let { "provinceAllowsSMS" to it }, email?.let { "provinceAllowsEMail" to it }).toMap()),
        ).let { it.sms to it.email }
        assertEquals(true to true, of(null, null))
        assertEquals(false to true, of("0", "1"))
        assertEquals(true to false, of(null, "0"))
        assertEquals(true to true, of("0", "0"))
    }

    @Test fun the_birth_date_must_exist_and_be_plausible() {
        val today = LocalDate.of(2026, 12, 22)
        assertEquals(LocalDate.of(1980, 1, 31), birthDate("31011980", today))
        assertEquals(today, birthDate("22122026", today))
        assertEquals(LocalDate.of(2000, 2, 29), birthDate("29022000", today))
        for (bad in listOf("", "3101198", "29022001", "31041980", "00011980", "01131980", "23122026", "31121899", "310119x0")) {
            assertNull(birthDate(bad, today), bad)
        }
    }

    @Test fun the_slashes_are_shown_without_moving_the_cursor_wrong() {
        for (length in 0..8) {
            val digits = "31011980".take(length)
            val shown = DateSlashes.filter(AnnotatedString(digits))
            assertEquals(digits, shown.text.text.replace("/", ""))
            for (i in 0..length) {
                val out = shown.offsetMapping.originalToTransformed(i)
                assertEquals(true, out in 0..shown.text.length)
                assertEquals(i, shown.offsetMapping.transformedToOriginal(out))
            }
            for (i in 0..shown.text.length) assertEquals(true, shown.offsetMapping.transformedToOriginal(i) in 0..length)
        }
        assertEquals("31/01/1980", DateSlashes.filter(AnnotatedString("31011980")).text.text)
    }

    @Test fun the_privacy_statement_becomes_plain_text() {
        val raw = "%3Cstyle%3Ep%7B%7D%3C%2Fstyle%3E%3Cp%3ETitolare%3A%20l%27Avis%20%C3%A8%20qui%3C%2Fp%3E%0A" +
            "%3Cul%3E%3Cli%3Euno%3C%2Fli%3E%3Cli%3Edue%3C%2Fli%3E%3C%2Ful%3E%3Cp%3Ea+b%20%26amp%3B%20c%20%26egrave%3B%20%26%2339%3B%3Cbr%3E%3Cb%3Efine%3C%2Fb%3E%3C%2Fp%3E"
        assertEquals("Titolare: l'Avis è qui\n\n• uno\n• due\n\na+b & c è '\nfine", privacyText(raw))
    }

    @Test fun bad_encoding_is_tolerated() {
        assertEquals("100% sicuro %zz %4", privacyText("100% sicuro %zz %4"))
        assertEquals("città", privacyText("citt%E0"))
        assertEquals("se a < b &boh; &#99999999;", privacyText("se a < b &boh; &#99999999;"))
        assertEquals("<b>", privacyText("&lt;b&gt;"))
        assertEquals("", privacyText("%3Cp%3E%20%3C%2Fp%3E"))
    }
}
