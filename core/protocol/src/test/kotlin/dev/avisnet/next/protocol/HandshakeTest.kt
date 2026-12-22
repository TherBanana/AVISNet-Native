package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class HandshakeTest {
    private fun parse(text: String) = HandshakeParser.parse(Json.parseToJsonElement(text))

    private fun reply(payload: String) =
        """{"BaseOperationReply":{"OperationOK":true,"Error":null},"OperationReply":{"GenericPayload":$payload}}"""

    @Test
    fun reads_flat_payload() {
        val config = parse(reply("""{"provinceStatus":"1","provinceAllowsSMS":"0","name":"Avis Example"}"""))

        assertEquals(1, config.status)
        assertTrue(config.isEnabled)
        assertEquals("0", config.flag("provinceAllowsSMS"))
        assertEquals("Avis Example", config.flag("name"))
        assertNull(config.flag("absent"))
        assertEquals("1", config.flags["provinceStatus"])
    }

    @Test
    fun status_not_one_is_not_enabled() {
        val config = parse(reply("""{"provinceStatus":"0","provinceAllowsSMS":"1"}"""))

        assertEquals(0, config.status)
        assertFalse(config.isEnabled)
        assertEquals("1", config.flag("provinceAllowsSMS")) // still readable

        assertFalse(parse(reply("""{"provinceStatus":2}""")).isEnabled)
        assertFalse(parse(reply("""{"provinceStatus":"abc"}""")).isEnabled)
        assertFalse(parse(reply("""{"x":"y"}""")).isEnabled)
        assertTrue(parse(reply("""{"provinceStatus":1}""")).isEnabled) // number also accepted
    }

    @Test
    fun non_string_values_are_stringified() {
        val config = parse(
            reply("""{"provinceStatus":"1","n":5,"b":true,"list":[1,"a"],"obj":{"k":"v"},"nothing":null}"""),
        )

        assertEquals("5", config.flag("n"))
        assertEquals("true", config.flag("b"))
        assertEquals("""[1,"a"]""", config.flag("list"))
        assertEquals("""{"k":"v"}""", config.flag("obj"))
        assertNull(config.flag("nothing"))
        assertFalse("nothing" in config.flags)
    }

    @Test
    fun base_operation_failure_throws_Server() {
        val e = assertFailsWith<ProtocolException> {
            parse("""{"BaseOperationReply":{"OperationOK":false,"Error":"boom"},"OperationReply":null}""")
        }

        assertEquals(ProtocolError.Server("boom"), e.error)
        assertEquals("boom", e.message)
    }

    @Test
    fun base_operation_not_true_throws_Server() {
        val e = assertFailsWith<ProtocolException> {
            parse("""{"BaseOperationReply":{"OperationOK":"true"},"OperationReply":{"GenericPayload":{}}}""")
        }

        assertIs<ProtocolError.Server>(e.error)
    }

    @Test
    fun missing_payload_gives_empty_flags_and_disabled() {
        for (text in listOf(
            """{"BaseOperationReply":{"OperationOK":true}}""",
            """{"BaseOperationReply":{"OperationOK":true},"OperationReply":null}""",
            """{"BaseOperationReply":{"OperationOK":true},"OperationReply":{"GenericPayload":null}}""",
        )) {
            val config = parse(text)

            assertEquals(emptyMap(), config.flags)
            assertEquals(0, config.status)
            assertFalse(config.isEnabled)
        }
    }

    @Test
    fun malformed_shapes_throw_Malformed_with_fixed_message() {
        for (text in listOf(
            """[1]""",
            """"SENSITIVE-TEXT"""",
            """{"OperationReply":{"GenericPayload":{"provinceStatus":"1"}}}""",
            """{"BaseOperationReply":{"OperationOK":true},"OperationReply":{"GenericPayload":"SENSITIVE-TEXT"}}""",
        )) {
            val e = assertFailsWith<ProtocolException> { parse(text) }

            assertIs<ProtocolError.Malformed>(e.error)
            assertFalse(e.message.orEmpty().contains("SENSITIVE-TEXT"))
        }
    }

    @Test
    fun toString_does_not_dump_values() {
        val config = parse(reply("""{"provinceStatus":"1","contact":"SENSITIVE-TEXT"}"""))

        assertFalse(config.toString().contains("SENSITIVE-TEXT"))
    }

    @Test
    fun equality_is_by_status_and_flags() {
        val a = ProvinceConfig(1, mapOf("provinceStatus" to "1", "x" to "SENSITIVE-TEXT"))
        val same = ProvinceConfig(1, mapOf("x" to "SENSITIVE-TEXT", "provinceStatus" to "1"))

        assertEquals(a, same)
        assertEquals(a.hashCode(), same.hashCode())
        assertEquals(parse(reply("""{"provinceStatus":"1","x":"SENSITIVE-TEXT"}""")), a)
        assertNotEquals(a, ProvinceConfig(0, a.flags))
        assertNotEquals(a, ProvinceConfig(1, mapOf("provinceStatus" to "1", "x" to "other")))
        assertNotEquals<Any?>(a, "not a config")
        assertNotEquals<Any?>(a, null)
        assertFalse(a.toString().contains("SENSITIVE-TEXT")) // toString stays redacted
    }

    @Test
    fun base_failure_with_blank_error_has_null_message_and_fixed_fallback() {
        for (error in listOf("\"\"", "\"   \"", "null")) {
            val e = assertFailsWith<ProtocolException> {
                parse("""{"BaseOperationReply":{"OperationOK":false,"Error":$error}}""")
            }

            assertNull(e.error.message, error)
            assertEquals("Protocol error", e.message, error)
        }
    }
}
