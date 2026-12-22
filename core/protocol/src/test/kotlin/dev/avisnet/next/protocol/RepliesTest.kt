package dev.avisnet.next.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RepliesTest {
    private fun json(text: String) = Json.parseToJsonElement(text)

    // --- simple (dialect B) ---

    @Test
    fun simple_reads_ok_error_warning() {
        val reply = Replies.simple(json("""{"OperationOK":true,"Error":"e","Warning":"w"}"""))

        assertEquals(SimpleReply(ok = true, error = "e", warning = "w"), reply)
    }

    @Test
    fun simple_missing_fields_are_null_and_not_ok() {
        val reply = Replies.simple(json("""{"Error":null}"""))

        assertFalse(reply.ok)
        assertNull(reply.error)
        assertNull(reply.warning)
    }

    @Test
    fun simple_toString_never_prints_the_warning() {
        val secret = "FAKE-SALTED-PASSWORD-123"
        val reply = Replies.simple(json("""{"OperationOK":true,"Error":null,"Warning":"$secret"}"""))

        val text = reply.toString()

        assertFalse(secret in text, text)
        assertTrue("ok=true" in text, text)
    }

    @Test
    fun simple_non_object_is_Malformed_without_echoing_the_input() {
        val ex = assertFailsWith<ProtocolException> { Replies.simple(json("\"FAKE-SECRET-VALUE\"")) }

        assertIs<ProtocolError.Malformed>(ex.error)
        assertFalse("FAKE-SECRET-VALUE" in ex.message.orEmpty(), ex.message)
    }

    // --- custom (dialect C) ---

    @Test
    fun custom_all_ok_returns_object() {
        val d = json(
            """{"BaseOR":{"OperationOK":true,"Error":null},"LoginOR":{"OperationOK":true},""" +
                """"MethodOR":{"OperationOK":true},"Items":[1,2]}""",
        )

        val result = Replies.custom(d)

        assertEquals(d, result)
        assertEquals(2, result.getValue("Items").jsonArray.size)
    }

    @Test
    fun custom_base_failure_is_Server_with_message() {
        val d = json("""{"BaseOR":{"OperationOK":false,"Error":"boom"},"MethodOR":{"OperationOK":true}}""")

        val ex = assertFailsWith<ProtocolException> { Replies.custom(d) }

        assertEquals(ProtocolError.Server("boom"), ex.error)
        assertEquals("boom", ex.message)
    }

    @Test
    fun custom_login_failure_is_CredentialsRejected() {
        val d = json("""{"BaseOR":{"OperationOK":true},"LoginOR":{"OperationOK":false,"Error":"pin"}}""")

        val ex = assertFailsWith<ProtocolException> { Replies.custom(d) }

        assertEquals(ProtocolError.CredentialsRejected("pin"), ex.error)
    }

    @Test
    fun custom_method_failure_is_Application_and_keeps_pipe_text() {
        val d = json("""{"BaseOR":{"OperationOK":true},"MethodOR":{"OperationOK":false,"Error":"EXISTS|testo"}}""")

        val ex = assertFailsWith<ProtocolException> { Replies.custom(d) }

        assertEquals(ProtocolError.Application("EXISTS|testo"), ex.error)
        assertEquals("EXISTS|testo", ex.message)
    }

    @Test
    fun custom_without_any_or_is_Malformed() {
        val ex = assertFailsWith<ProtocolException> { Replies.custom(json("""{"Items":[]}""")) }

        assertIs<ProtocolError.Malformed>(ex.error)
    }

    @Test
    fun custom_base_failure_wins_over_login_failure() {
        val d = json("""{"LoginOR":{"OperationOK":false,"Error":"l"},"BaseOR":{"OperationOK":false,"Error":"b"}}""")

        val ex = assertFailsWith<ProtocolException> { Replies.custom(d) }

        assertEquals(ProtocolError.Server("b"), ex.error)
    }

    @Test
    fun custom_failure_without_Error_uses_fixed_fallback_message() {
        val ex = assertFailsWith<ProtocolException> {
            Replies.custom(json("""{"MethodOR":{"OperationOK":false}}"""))
        }

        assertNull(ex.error.message)
        assertTrue(ex.message.orEmpty().isNotBlank())
    }

    @Test
    fun blank_Error_is_normalized_to_null_and_the_message_is_the_fixed_fallback() {
        for (blank in listOf("\"\"", "\"  \"", "\"\\t\"")) {
            val custom = assertFailsWith<ProtocolException> {
                Replies.custom(json("""{"MethodOR":{"OperationOK":false,"Error":$blank}}"""))
            }
            val entity = assertFailsWith<ProtocolException> {
                Replies.entity(json("""{"BaseOperationReply":{"OperationOK":false,"Error":$blank}}"""))
            }

            for (ex in listOf(custom, entity)) {
                assertNull(ex.error.message, blank)
                assertEquals("Protocol error", ex.message, blank)
            }
            assertNull(Replies.simple(json("""{"OperationOK":false,"Error":$blank}""")).error, blank)
        }
    }

    @Test
    fun non_blank_Error_is_kept_verbatim() {
        val ex = assertFailsWith<ProtocolException> {
            Replies.custom(json("""{"MethodOR":{"OperationOK":false,"Error":" spaced text "}}"""))
        }

        assertEquals(" spaced text ", ex.message)
    }

    // --- entity (dialect D) ---

    private fun entityReply(
        base: String = """{"OperationOK":true,"Error":null}""",
        login: String = """{"OperationOK":true,"Error":null}""",
        inner: String = "",
        result: String = "",
    ) = json(
        """{"BaseOperationReply":$base,"LoginOperationReply":$login,"OperationReply":{$inner$result}}""",
    )

    @Test
    fun entity_returns_Result_array() {
        val d = entityReply(inner = """"OperationReply":{"OperationOK":true},""", result = """"Result":[{"a":1},{"a":2}]""")

        val result = Replies.entity(d)

        assertIs<JsonArray>(result)
        assertEquals(2, result.size)
    }

    @Test
    fun entity_login_failure_is_CredentialsRejected() {
        val d = entityReply(login = """{"OperationOK":false,"Error":"bad pin"}""", result = """"Result":1""")

        val ex = assertFailsWith<ProtocolException> { Replies.entity(d) }

        assertEquals(ProtocolError.CredentialsRejected("bad pin"), ex.error)
    }

    @Test
    fun entity_base_failure_is_Server() {
        val d = entityReply(base = """{"OperationOK":false,"Error":"srv"}""")

        val ex = assertFailsWith<ProtocolException> { Replies.entity(d) }

        assertEquals(ProtocolError.Server("srv"), ex.error)
    }

    @Test
    fun entity_inner_operation_failure_is_Application() {
        val d = entityReply(inner = """"OperationReply":{"OperationOK":false,"Error":"app"}""")

        val ex = assertFailsWith<ProtocolException> { Replies.entity(d) }

        assertEquals(ProtocolError.Application("app"), ex.error)
    }

    @Test
    fun entity_missing_Result_yields_JsonNull() {
        val d = entityReply(inner = """"OperationReply":{"OperationOK":true}""")

        assertEquals(JsonNull, Replies.entity(d))
    }

    @Test
    fun entity_non_object_is_Malformed() {
        val ex = assertFailsWith<ProtocolException> { Replies.entity(json("[1,2]")) }

        assertIs<ProtocolError.Malformed>(ex.error)
    }

    @Test
    fun entity_missing_envelope_parts_is_Malformed() {
        val ex = assertFailsWith<ProtocolException> {
            Replies.entity(json("""{"BaseOperationReply":{"OperationOK":true}}"""))
        }

        assertIs<ProtocolError.Malformed>(ex.error)
    }

    @Test
    fun entity_base_failure_with_later_parts_null_or_absent_is_Server_with_message() {
        val withNulls = """{"BaseOperationReply":{"OperationOK":false,"Error":"srv"},""" +
            """"LoginOperationReply":null,"OperationReply":null}"""
        val onlyBase = """{"BaseOperationReply":{"OperationOK":false,"Error":"srv"}}"""

        for (text in listOf(withNulls, onlyBase)) {
            val ex = assertFailsWith<ProtocolException> { Replies.entity(json(text)) }

            assertEquals(ProtocolError.Server("srv"), ex.error, text)
        }
    }

    @Test
    fun entity_login_failure_with_OperationReply_null_is_CredentialsRejected() {
        val d = json(
            """{"BaseOperationReply":{"OperationOK":true},""" +
                """"LoginOperationReply":{"OperationOK":false,"Error":"bad pin"},"OperationReply":null}""",
        )

        val ex = assertFailsWith<ProtocolException> { Replies.entity(d) }

        assertEquals(ProtocolError.CredentialsRejected("bad pin"), ex.error)
    }

    @Test
    fun entity_inner_reply_absent_or_null_returns_Result() {
        for (inner in listOf("", """"OperationReply":null,""")) {
            val d = entityReply(inner = inner, result = """"Result":[7]""")

            val result = Replies.entity(d)

            assertEquals(7, result.jsonArray[0].jsonPrimitive.int, inner)
        }
    }

    @Test
    fun entity_ok_levels_but_OperationReply_null_is_Malformed() {
        val d = json(
            """{"BaseOperationReply":{"OperationOK":true},"LoginOperationReply":{"OperationOK":true},""" +
                """"OperationReply":null}""",
        )

        val ex = assertFailsWith<ProtocolException> { Replies.entity(d) }

        assertIs<ProtocolError.Malformed>(ex.error)
    }

    @Test
    fun custom_null_level_is_skipped_like_absent() {
        val d = json("""{"BaseOR":{"OperationOK":true},"LoginOR":null,"MethodOR":{"OperationOK":true},"X":1}""")

        assertEquals(d, Replies.custom(d))
    }

    @Test
    fun custom_all_levels_null_or_absent_is_Malformed() {
        for (text in listOf("""{"BaseOR":null,"LoginOR":null,"MethodOR":null}""", """{"BaseOR":null}""")) {
            val ex = assertFailsWith<ProtocolException> { Replies.custom(json(text)) }

            assertIs<ProtocolError.Malformed>(ex.error, text)
        }
    }

    @Test
    fun custom_non_object_level_is_Malformed() {
        val ex = assertFailsWith<ProtocolException> { Replies.custom(json("""{"BaseOR":"x"}""")) }

        assertIs<ProtocolError.Malformed>(ex.error)
    }

    // --- privacy ---

    private val secret = "FAKE-SALTED-PASSWORD-123"

    private fun assertMalformedWithoutSecret(label: String, call: () -> Any?) {
        val ex = assertFailsWith<ProtocolException>(label) { call() }
        assertIs<ProtocolError.Malformed>(ex.error, label)
        assertFalse(secret in ex.message.orEmpty(), "message leaks for $label")
        assertFalse(secret in ex.toString(), "toString leaks for $label")
        assertNull(ex.cause, label)
    }

    @Test
    fun malformed_messages_never_contain_the_response_text() {
        val customInputs = listOf(
            """{"Warning":"$secret"}""",
            """{"BaseOR":"$secret"}""",
            """"$secret"""",
            """[ "$secret" ]""",
        )
        val entityInputs = listOf(
            """{"Warning":"$secret"}""",
            """{"BaseOperationReply":"$secret","Warning":"$secret"}""",
            """{"BaseOperationReply":{"OperationOK":true},"LoginOperationReply":"$secret"}""",
            """"$secret"""",
            """[ "$secret" ]""",
        )
        val simpleInputs = listOf(""""$secret"""", """[ "$secret" ]""")

        customInputs.forEach { text -> assertMalformedWithoutSecret("custom $text") { Replies.custom(json(text)) } }
        entityInputs.forEach { text -> assertMalformedWithoutSecret("entity $text") { Replies.entity(json(text)) } }
        simpleInputs.forEach { text -> assertMalformedWithoutSecret("simple $text") { Replies.simple(json(text)) } }
    }

    // Application `Error` messages intentionally pass through to the exception (they are meant to be
    // shown to the user); only Malformed messages and SimpleReply.toString() must never carry response text.
    @Test
    fun server_error_text_passes_through_but_a_sibling_warning_does_not() {
        val d = json(
            """{"BaseOR":{"OperationOK":false,"Error":"visible $secret"},"LoginOR":{"OperationOK":true,"Warning":"$secret"}}""",
        )

        val ex = assertFailsWith<ProtocolException> { Replies.custom(d) }

        assertEquals("visible $secret", ex.message)
        assertEquals(ProtocolError.Server("visible $secret"), ex.error)
    }
}
