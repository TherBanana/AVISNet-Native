package dev.avisnet.next.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AsmxTest {
    @Test
    fun d_object_is_returned_as_is() {
        val result = Asmx.unwrap("""{"d":{"a":1}}""")

        assertTrue(result is JsonObject)
        assertEquals(1, result.jsonObject.getValue("a").jsonPrimitive.int)
    }

    @Test
    fun d_string_with_nested_json_object_is_parsed() {
        val result = Asmx.unwrap("""{"d":"{\"OperationOK\":true}"}""")

        assertTrue(result is JsonObject)
        assertTrue(result.jsonObject.getValue("OperationOK").jsonPrimitive.boolean)
    }

    @Test
    fun d_string_with_nested_array_is_parsed() {
        val result = Asmx.unwrap("""{"d":"[1,2]"}""")

        assertTrue(result is JsonArray)
        assertEquals(2, result.jsonArray.size)
        assertEquals(2, result.jsonArray[1].jsonPrimitive.int)
    }

    @Test
    fun d_plain_string_stays_string() {
        val result = Asmx.unwrap("""{"d":"20261218101530123"}""")

        assertEquals(JsonPrimitive("20261218101530123"), result)
        assertTrue(result.jsonPrimitive.isString)
    }

    @Test
    fun d_number_is_primitive() {
        val result = Asmx.unwrap("""{"d":42}""")

        assertEquals(JsonPrimitive(42), result)
        assertFalse(result.jsonPrimitive.isString)
    }

    @Test
    fun unwrapString_accepts_string_and_number() {
        assertEquals("20261218101530123", Asmx.unwrapString("""{"d":"20261218101530123"}"""))
        assertEquals("20261218101530123", Asmx.unwrapString("""{"d":20261218101530123}"""))
    }

    @Test
    fun unwrapString_rejects_object() {
        assertFailsWith<MalformedResponseException> { Asmx.unwrapString("""{"d":{"a":1}}""") }
    }

    @Test
    fun missing_d_is_malformed() {
        assertFailsWith<MalformedResponseException> { Asmx.unwrap("""{"x":1}""") }
    }

    @Test
    fun null_d_is_malformed() {
        assertFailsWith<MalformedResponseException> { Asmx.unwrap("""{"d":null}""") }
    }

    @Test
    fun empty_body_is_malformed() {
        assertFailsWith<MalformedResponseException> { Asmx.unwrap("") }
    }

    @Test
    fun html_body_is_malformed() {
        assertFailsWith<MalformedResponseException> { Asmx.unwrap("<html>500</html>") }
    }

    @Test
    fun top_level_array_is_malformed() {
        assertFailsWith<MalformedResponseException> { Asmx.unwrap("[]") }
    }

    @Test
    fun truncated_json_is_malformed() {
        assertFailsWith<MalformedResponseException> { Asmx.unwrap("""{"d":{"a":""") }
    }

    @Test
    fun malformed_exception_never_contains_any_part_of_the_body_and_has_no_cause() {
        val secret = "FAKE-SALTED-PASSWORD-0123456789"
        val padding = "pppppppppp".repeat(10)
        val bodies = listOf(
            // secret at the very start
            "$secret not json",
            // secret in the middle of a truncated body
            """{"OperationOK":true,"Warning":"$padding|$secret|$padding""",
            // secret nested in a JSON string, with the outer envelope truncated
            """{"d":"{\"OperationOK\":true,\"Warning\":\"$padding|$secret""",
            // secret inside an HTML error page
            "<html><body><h1>500</h1><p>$secret</p></body></html>",
            // well-formed JSON of the wrong shape
            """{"Warning":"$secret"}""",
            """["$secret"]""",
            """{"d":null,"Warning":"$secret"}""",
        )

        for (body in bodies) {
            val e = assertFailsWith<MalformedResponseException> { Asmx.unwrap(body) }
            val text = "${e.message} | $e"

            assertFalse(secret in text, "secret leaked in: $text")
            assertFalse("pppppppppp" in text, "body leaked in: $text")
            assertNull(e.cause, text)
            assertTrue(e.message.orEmpty().startsWith("Malformed ASMX response ("), text)
        }
    }

    @Test
    fun d_string_with_invalid_nested_json_falls_back_to_the_string() {
        val result = Asmx.unwrap("""{"d":"{broken"}""")

        assertEquals(JsonPrimitive("{broken"), result)
    }

    @Test
    fun d_string_with_leading_whitespace_before_nested_json_is_parsed() {
        val result = Asmx.unwrap("""{"d":"  \n\t{\"a\":1}"}""")

        assertTrue(result is JsonObject)
        assertEquals(1, result.jsonObject.getValue("a").jsonPrimitive.int)
    }

    @Test
    fun valid_envelope_with_truncated_nested_reply_gives_fixed_Malformed_without_the_secret() {
        val secret = "SALTED-SECRET-VALUE"
        val d = Asmx.unwrap("""{"d":"{\"Warning\":\"12|3456|$secret"}""")

        // The nested text is not valid JSON, so it stays a string and is not an object reply.
        val e = assertFailsWith<ProtocolException> { Replies.simple(d) }

        assertTrue(e.error is ProtocolError.Malformed)
        assertEquals("Malformed reply: reply is not an object", e.message)
        assertFalse(secret in "${e.message} | $e")
        assertNull(e.cause)
    }

    @Test
    fun unwrapString_returns_text_of_boolean_primitive() {
        assertEquals("true", Asmx.unwrapString("""{"d":true}"""))
        assertEquals("false", Asmx.unwrapString("""{"d":false}"""))
    }
}
