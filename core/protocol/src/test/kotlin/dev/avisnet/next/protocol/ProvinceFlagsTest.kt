package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProvinceFlagsTest {
    private fun config(vararg flags: Pair<String, String>) = ProvinceConfig(1, mapOf(*flags))

    @Test
    fun isFlagOn_accepts_1_and_true_in_any_case() {
        for (on in listOf("1", " 1 ", "true", "TRUE", "True", " true\n")) {
            assertTrue(config("F" to on).isFlagOn("F"), "'$on' must be on")
        }
        for (off in listOf("0", "", " ", "2", "no", "false", "11", "yes", "01")) {
            assertFalse(config("F" to off).isFlagOn("F"), "'$off' must be off")
        }
        assertFalse(config().isFlagOn("F"))
        // The name is case-sensitive, like the server's keys.
        assertFalse(config("F" to "1").isFlagOn("f"))
    }

    @Test
    fun intFlag_reads_numbers_and_numeric_strings() {
        assertEquals(5, config("N" to "5").intFlag("N"))
        assertEquals(5, config("N" to " 5 ").intFlag("N"))
        assertEquals(0, config("N" to "0").intFlag("N"))
        assertEquals(-2, config("N" to "-2").intFlag("N"))
        assertNull(config("N" to "abc").intFlag("N"))
        assertNull(config("N" to "").intFlag("N"))
        assertNull(config("N" to "5.5").intFlag("N"))
        assertNull(config("N" to "99999999999").intFlag("N"))
        assertNull(config().intFlag("N"))
    }

    @Test
    fun textFlag_hides_placeholders() {
        assertEquals("Troppo tardi", config("T" to "Troppo tardi").textFlag("T"))
        assertEquals("Troppo tardi", config("T" to "  Troppo tardi ").textFlag("T"))
        // Not normalized beyond the trim; non-ASCII passes unchanged.
        assertEquals("Bolzano/Bozen, Mühlbach ß", config("T" to "Bolzano/Bozen, Mühlbach ß").textFlag("T"))
        for (placeholder in listOf("", "  ", "null", "NULL", "undefined", "Nessun valore", " nessun valore ", "Nessun valore.")) {
            assertNull(config("T" to placeholder).textFlag("T"), "'$placeholder' must be hidden")
        }
        assertNull(config().textFlag("T"))
    }
}
