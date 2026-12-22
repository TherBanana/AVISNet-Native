package dev.avisnet.next.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonSupportTest {
    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun isValued_rejects_legacy_placeholders() { // [RF2]
        for (text in listOf(
            null, "", "   ", "null", "NULL", "undefined", "Nessun valore", "NESSUN VALORE", "Dato: Nessun valore",
        )) {
            assertFalse(isValued(text), "expected not valued: $text")
        }
    }

    @Test
    fun isValued_accepts_ordinary_text() {
        for (text in listOf("Mario", "0", "N.D.", "Müller", "Bozen/Bolzano")) {
            assertTrue(isValued(text), "expected valued: $text")
        }
    }

    @Test
    fun valued_trims_and_hides_placeholders() { // [RF2]
        val o = obj("""{"a":"  Rossi ","b":"Nessun valore","c":"","d":null}""")
        assertEquals("Rossi", o.valued("a"))
        assertNull(o.valued("b"))
        assertNull(o.valued("c"))
        assertNull(o.valued("d"))
        assertNull(o.valued("missing"))
    }

    @Test
    fun valued_reads_numbers_and_booleans_as_text() {
        val o = obj("""{"n":42,"t":true}""")
        assertEquals("42", o.valued("n"))
        assertEquals("true", o.valued("t"))
    }

    @Test
    fun text_is_null_for_objects_arrays_and_json_null() {
        val o = obj("""{"o":{"x":1},"a":[1],"z":null}""")
        for (key in listOf("o", "a", "z", "missing")) {
            assertNull(o.text(key), key)
            assertNull(o.valued(key), key)
        }
    }

    @Test
    fun text_is_raw_and_untrimmed() {
        val o = obj("""{"a":"  x ","b":"Nessun valore"}""")
        assertEquals("  x ", o.text("a"))
        assertEquals("Nessun valore", o.text("b"))
    }

    @Test
    fun int_accepts_number_and_numeric_string() {
        val o = obj("""{"a":12,"b":"12","c":" 12 ","d":"012"}""")
        for (key in listOf("a", "b", "c", "d")) assertEquals(12, o.int(key), key)
    }

    @Test
    fun int_is_null_for_non_numeric_values() {
        val o = obj(
            """{"a":"abc","b":"","c":"Nessun valore","d":"12.5","e":"99999999999","f":true,"g":null}""",
        )
        for (key in listOf("a", "b", "c", "d", "e", "f", "g", "missing")) assertNull(o.int(key), key)
    }

    @Test
    fun int_accepts_a_sign_and_non_ascii_digits_but_not_other_numeric_notations() { // M5: documented, not changed
        val o = obj("""{"a":"+5","b":"-3","c":"٣","d":"12.0","e":"1e3","f":"0x1F"}""")
        assertEquals(5, o.int("a"))
        assertEquals(-3, o.int("b"))
        assertEquals(3, o.int("c"))
        for (key in listOf("d", "e", "f")) assertNull(o.int(key), key)
        // The same reading is behind idJson: a signed text becomes a JSON number, a decimal stays text.
        assertEquals(5, idJson("+5").content.toInt())
        assertFalse(idJson("+5").isString)
        assertTrue(idJson("12.0").isString)
    }

    @Test
    fun bool_accepts_json_boolean_numeric_and_text_forms() {
        val o = obj("""{"a":true,"b":false,"c":"true","d":"FALSE","e":1,"f":0,"g":"1","h":"0"}""")
        assertEquals(true, o.bool("a"))
        assertEquals(false, o.bool("b"))
        assertEquals(true, o.bool("c"))
        assertEquals(false, o.bool("d"))
        assertEquals(true, o.bool("e"))
        assertEquals(false, o.bool("f"))
        assertEquals(true, o.bool("g"))
        assertEquals(false, o.bool("h"))
    }

    @Test
    fun bool_is_null_for_unknown_values() {
        val o = obj("""{"a":"yes","b":"","c":"Nessun valore","d":2,"e":null,"f":{}}""")
        for (key in listOf("a", "b", "c", "d", "e", "f", "missing")) assertNull(o.bool(key), key)
    }

    @Test
    fun isOperationOk_requires_json_true() {
        assertTrue(obj("""{"OperationOK":true}""").isOperationOk())
        assertFalse(obj("""{"OperationOK":"true"}""").isOperationOk())
        assertFalse(obj("""{"OperationOK":1}""").isOperationOk())
        assertFalse(obj("""{"OperationOK":null}""").isOperationOk())
        assertFalse(obj("""{"OperationOK":false}""").isOperationOk())
        assertFalse(obj("""{}""").isOperationOk())
    }

    @Test
    fun errorText_blank_is_null() {
        assertNull(obj("""{"Error":""}""").errorText())
        assertNull(obj("""{"Error":"  "}""").errorText())
        assertNull(obj("""{"Error":null}""").errorText())
        assertNull(obj("""{}""").errorText())
        assertEquals("boom", obj("""{"Error":"boom"}""").errorText())
    }

    @Test
    fun primitiveText_reads_primitives_only() {
        val o = obj("""{"s":"x","n":1,"z":null,"o":{}}""")
        assertEquals("x", o["s"].primitiveText())
        assertEquals("1", o["n"].primitiveText())
        assertNull(o["z"].primitiveText())
        assertNull(o["o"].primitiveText())
        assertNull(o["missing"].primitiveText())
    }

    @Test
    fun malformedReply_has_fixed_message_and_no_cause() {
        val e = malformedReply("x")
        assertIs<ProtocolError.Malformed>(e.error)
        assertEquals("Malformed reply: x", e.error.message)
        assertEquals("Malformed reply: x", e.message)
        assertNull(e.cause)
    }
}
