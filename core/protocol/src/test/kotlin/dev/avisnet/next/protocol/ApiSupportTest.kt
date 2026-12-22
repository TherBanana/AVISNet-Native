package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

class ApiSupportTest {
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun obj(text: String): JsonObject = json(text).jsonObject

    private fun assertMalformed(block: () -> Unit): ProtocolException {
        val e = assertFailsWith<ProtocolException>(block = block)
        assertIs<ProtocolError.Malformed>(e.error)
        assertNull(e.cause)
        return e
    }

    // ---- idJson ----

    @Test
    fun idJson_sends_integers_for_numeric_ids() {
        for (text in listOf("12", " 12 ", "012")) {
            val value = idJson(text)
            assertFalse(value.isString, "expected a JSON number for '$text'")
            assertEquals(12, value.int)
        }
    }

    @Test
    fun idJson_keeps_non_numeric_ids_as_strings() {
        for (text in listOf("A12", "", "99999999999")) {
            val value = idJson(text)
            assertTrue(value.isString, "expected a string for '$text'")
            assertEquals(text, value.content)
        }
    }

    // ---- donor key ----

    @Test
    fun putDonorKey_uses_default_and_custom_field_names() {
        val identity = DonorIdentity("12", "3456")

        val defaults = buildJsonObject { putDonorKey(identity) }
        assertEquals(obj("""{"IDSezioneDonatore":12,"NumeroDonatore":3456}"""), defaults)

        val custom = buildJsonObject { putDonorKey(identity, "IDSezione", "Numero") }
        assertEquals(obj("""{"IDSezione":12,"Numero":3456}"""), custom)
    }

    @Test
    fun keyObject_has_integer_IDSezione_and_Numero() {
        assertEquals(obj("""{"IDSezione":12,"Numero":3456}"""), DonorIdentity("12", "3456").keyObject())
    }

    // ---- list argument ----

    @Test
    fun listArgument_sets_paging_defaults() {
        val argument = listArgument(10, "Data DESC")

        assertEquals(obj("""{"MaxRows":10,"OrderByExpression":"Data DESC","StartPage":0,"StartRow":null}"""), argument)
        assertEquals(JsonNull, argument["StartRow"])

        val extended = listArgument(5, "Id") { put("Prossimi", 1) }
        assertEquals(1, (extended["Prossimi"] as JsonPrimitive).int)
    }

    @Test
    fun listArgument_rejects_non_positive_max_rows() {
        assertFailsWith<IllegalArgumentException> { listArgument(0, "Data") }
        assertFailsWith<IllegalArgumentException> { listArgument(-1, "Data") }
    }

    // ---- results ----

    @Test
    fun resultObjects_reads_array_of_objects() {
        val result = json("""[{"A":1},{"B":"x"}]""").resultObjects()

        assertEquals(listOf(obj("""{"A":1}"""), obj("""{"B":"x"}""")), result)
    }

    @Test
    fun resultObjects_null_and_empty_array_are_empty_list() { // [RF1]
        assertEquals(emptyList(), JsonNull.resultObjects())
        assertEquals(emptyList(), JsonArray(emptyList()).resultObjects())
    }

    @Test
    fun resultObjects_not_valued_string_is_empty_list() { // M2
        for (text in listOf("\"\"", "\"   \"", "\"null\"", "\"undefined\"", "\"Nessun valore\"")) {
            assertEquals(emptyList(), json(text).resultObjects(), text)
        }
    }

    @Test
    fun resultObjects_rejects_non_array_and_non_object_items() {
        for (element in listOf(json("{}"), json("\"SENSITIVE-TEXT\""), json("[1]"), json("""["SENSITIVE-TEXT"]"""), json("[null]"))) {
            val e = assertMalformed { element.resultObjects() }
            assertFalse("SENSITIVE-TEXT" in e.message.orEmpty())
            assertFalse("SENSITIVE-TEXT" in e.toString())
        }
    }

    @Test
    fun resultCount_accepts_number_numeric_string_and_null() { // [RF1]
        assertEquals(3, json("3").resultCount())
        assertEquals(3, json("\"3\"").resultCount())
        assertEquals(3, json("\" 3 \"").resultCount())
        assertEquals(0, JsonNull.resultCount())
        assertEquals(0, json("-2").resultCount())
    }

    @Test
    fun resultCount_not_valued_string_is_zero() { // M2
        for (text in listOf("\"\"", "\"   \"", "\"null\"", "\"undefined\"", "\"Nessun valore\"")) {
            assertEquals(0, json(text).resultCount(), text)
        }
    }

    @Test
    fun resultCount_rejects_garbage() {
        for (element in listOf(json("\"abc\""), json("{}"), json("[]"))) {
            assertMalformed { element.resultCount() }
        }
    }

    // ---- record key ----

    @Test
    fun recordKey_reads_ints_and_numeric_strings() {
        assertEquals(RecordKey(12, 3456), obj("""{"IDSezione":12,"Numero":"3456"}""").recordKey())
        assertEquals(RecordKey(7, 8), obj("""{"S":7,"N":8}""").recordKey("S", "N"))
    }

    @Test
    fun recordKey_is_null_when_a_part_is_missing_or_not_numeric() {
        assertNull(obj("""{"IDSezione":12}""").recordKey())
        assertNull(obj("""{"Numero":3}""").recordKey())
        assertNull(obj("""{"IDSezione":"x","Numero":3}""").recordKey())
        assertNull(obj("""{"IDSezione":12,"Numero":"Nessun valore"}""").recordKey())
    }

    @Test
    fun RecordKey_toString_is_redacted() {
        assertEquals("RecordKey(***)", RecordKey(12, 3456).toString())
    }
}
