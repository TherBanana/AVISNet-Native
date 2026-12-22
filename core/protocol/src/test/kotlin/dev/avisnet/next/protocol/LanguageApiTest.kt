package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive

@OptIn(ServerStateChange::class)
class LanguageApiTest {
    private val service = "LanguageWS"
    private val getMethod = "GetLanguageDonatore"
    private val setMethod = "SetLanguageDonatore"

    /** Occurrences of [needle] in [text] (non-overlapping). */
    private fun count(text: String, needle: String): Int = text.windowed(needle.length).count { it == needle }

    private fun secrets(env: ApiTestEnv): List<String> =
        listOf(env.credentials.saltedPassword, "3456", "FAKE-LANGUAGE-TAG")

    // ---- get ----

    @Test
    fun get_sends_integer_keys_once_in_the_signed_request() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, getMethod, """{"Language":"it-IT"}""")

        LanguageApi(env.client).get(env.credentials)

        assertEquals(
            "https://example.test/avis/Server/WebServices/LanguageWS.asmx/GetLanguageDonatore",
            env.http.calls.single().url,
        )
        val sent = env.sentCustom(service, getMethod)
        assertEquals(JsonPrimitive(12), sent["IDSezioneDonatore"])
        assertEquals(JsonPrimitive(3456), sent["NumeroDonatore"])
        assertFalse(sent.getValue("IDSezioneDonatore").let { (it as JsonPrimitive).isString })
        assertFalse(sent.getValue("NumeroDonatore").let { (it as JsonPrimitive).isString })
        assertTrue("PIN" in sent)
        assertTrue("Timestamp" in sent)
        assertEquals(JsonPrimitive("it-IT"), sent["Locale"])
        // The key set is exactly the base fields: no `Language`, nothing else.
        assertEquals(setOf("IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale"), sent.keys)
        // A parsed JsonObject collapses duplicates: count on the raw inner JSON instead.
        val raw = env.sentCustomText(service, getMethod)
        assertEquals(1, count(raw, "\"IDSezioneDonatore\""))
        assertEquals(1, count(raw, "\"NumeroDonatore\""))
        // The integers replaced the string defaults in their own position.
        assertTrue(raw.startsWith("{\"IDSezioneDonatore\":12,\"NumeroDonatore\":3456,\"PIN\":"), "unexpected body shape")
    }

    @Test
    fun get_returns_the_language_text() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, getMethod, """{"Language":"de-DE"}""")

        assertEquals("de-DE", LanguageApi(env.client).get(env.credentials))
        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun get_trims_the_language_text() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, getMethod, """{"Language":"  de-DE "}""")

        assertEquals("de-DE", LanguageApi(env.client).get(env.credentials))
    }

    @Test
    fun get_is_null_for_missing_blank_or_placeholder_language() = runTest { // [RF1] [RF2]
        val bodies = listOf(
            "{}",
            """{"Language":null}""",
            """{"Language":""}""",
            """{"Language":"   "}""",
            """{"Language":"Nessun valore"}""",
            """{"Language":" nessun valore "}""",
            """{"Language":"null"}""",
            """{"Language":"undefined"}""",
            """{"Language":{"x":"it-IT"}}""",
            """{"Language":["it-IT"]}""",
            """{"Other":"it-IT"}""",
        )
        for (body in bodies) {
            val env = ApiTestEnv()
            env.enqueueCustom(service, getMethod, body)
            assertNull(LanguageApi(env.client).get(env.credentials), "for $body")
        }
    }

    @Test
    fun get_keeps_unknown_language_tags_untouched() = runTest { // [RF4]
        val tags = listOf("it-LA", "it-IT", "de-DE", "fr-FR", "de-DE-1996", "IT-it")
        for (tag in tags) {
            val env = ApiTestEnv()
            env.enqueueCustom(service, getMethod, """{"Language":"$tag"}""")
            assertEquals(tag, LanguageApi(env.client).get(env.credentials))
        }
    }

    @Test
    fun get_propagates_transport_and_protocol_failures() = runTest {
        // Non-blocking by contract (9.1): the protocol lets every failure through; the caller falls back.
        val transport = TransportException(500, "HTTP 500")
        val envTransport = ApiTestEnv()
        envTransport.http.enqueueFailure(envTransport.server.serviceUrl(service, getMethod), transport)
        val thrown = assertFailsWith<TransportException> { LanguageApi(envTransport.client).get(envTransport.credentials) }
        assertSame(transport, thrown)
        assertEquals(1, envTransport.http.calls.size)

        val envMethod = ApiTestEnv()
        envMethod.enqueueCustomMethodError(service, getMethod, "Metodo non disponibile")
        val application = assertFailsWith<ProtocolException> { LanguageApi(envMethod.client).get(envMethod.credentials) }
        assertEquals(ProtocolError.Application("Metodo non disponibile"), application.error)
        assertNull(application.cause)
        assertNoLeak(application, secrets(envMethod).filter { it != "FAKE-LANGUAGE-TAG" })
    }

    @Test
    fun get_malformed_reply_is_Malformed_without_content() = runTest {
        val env = ApiTestEnv()
        env.http.enqueue(env.server.serviceUrl(service, getMethod), """{"d":"${env.credentials.saltedPassword}"}""")

        val e = assertFailsWith<ProtocolException> { LanguageApi(env.client).get(env.credentials) }

        assertIs<ProtocolError.Malformed>(e.error)
        assertNull(e.cause)
        assertNoLeak(e, secrets(env))
    }

    @Test
    fun get_retries_once_on_rejected_credentials_through_the_client() = runTest {
        // The retry belongs to AvisClient; here only that LanguageApi does not interfere with it.
        val env = ApiTestEnv()
        env.enqueueCustomLoginRejected(service, getMethod)
        env.enqueueTimestamp()
        env.enqueueCustom(service, getMethod, """{"Language":"de-DE"}""")

        assertEquals("de-DE", LanguageApi(env.client).get(env.credentials))
        assertEquals(2, env.http.callsTo(env.server.serviceUrl(service, getMethod)).size)
    }

    @Test
    fun get_locale_follows_the_client() = runTest {
        val env = ApiTestEnv(locale = "de-DE")
        env.enqueueCustom(service, getMethod, """{"Language":"de-DE"}""")

        LanguageApi(env.client).get(env.credentials)

        assertEquals(JsonPrimitive("de-DE"), env.sentCustom(service, getMethod)["Locale"])
    }

    // ---- set ----

    @Test
    fun set_sends_language_with_integer_keys() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, setMethod)

        LanguageApi(env.client).set(env.credentials, "de-DE")

        assertEquals(
            "https://example.test/avis/Server/WebServices/LanguageWS.asmx/SetLanguageDonatore",
            env.http.calls.single().url,
        )
        val sent = env.sentCustom(service, setMethod)
        assertEquals(JsonPrimitive(12), sent["IDSezioneDonatore"])
        assertEquals(JsonPrimitive(3456), sent["NumeroDonatore"])
        assertEquals(JsonPrimitive("de-DE"), sent["Language"])
        assertTrue("PIN" in sent)
        assertTrue("Timestamp" in sent)
        assertEquals(setOf("IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale", "Language"), sent.keys)
        val raw = env.sentCustomText(service, setMethod)
        assertEquals(1, count(raw, "\"IDSezioneDonatore\""))
        assertEquals(1, count(raw, "\"NumeroDonatore\""))
        assertEquals(1, count(raw, "\"Language\""))
        assertTrue(raw.startsWith("{\"IDSezioneDonatore\":12,\"NumeroDonatore\":3456,\"PIN\":"), "unexpected body shape")
    }

    @Test
    fun set_sends_the_tag_unchanged() = runTest { // [RF4]
        val env = ApiTestEnv()
        env.enqueueCustom(service, setMethod)
        env.enqueueCustom(service, setMethod)

        val api = LanguageApi(env.client)
        api.set(env.credentials, "it-LA")
        api.set(env.credentials, " de-DE ")

        assertEquals(JsonPrimitive("it-LA"), env.sentCustom(service, setMethod, 0)["Language"])
        // Not validated and not normalized beyond the non-blank check.
        assertEquals(JsonPrimitive(" de-DE "), env.sentCustom(service, setMethod, 1)["Language"])
    }

    @Test
    fun set_returns_unit_when_all_levels_are_ok() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, setMethod)

        val result: Unit = LanguageApi(env.client).set(env.credentials, "it-IT")

        assertEquals(Unit, result)
        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun set_application_error_throws_ProtocolException() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, setMethod, "Lingua non supportata")
        env.enqueueCustomMethodError(service, setMethod, null)

        val api = LanguageApi(env.client)
        val withText = assertFailsWith<ProtocolException> { api.set(env.credentials, "de-DE") }
        val withoutText = assertFailsWith<ProtocolException> { api.set(env.credentials, "de-DE") }

        assertEquals(ProtocolError.Application("Lingua non supportata"), withText.error)
        assertIs<ProtocolError.Application>(withoutText.error)
        assertNull(withoutText.error.message)
        assertNotNull(withoutText.message)
        assertNull(withText.cause)
        assertNull(withoutText.cause)
        assertNoLeak(withoutText, secrets(env))
        // A refusal is not retried.
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun set_transport_failure_propagates_unchanged_and_is_not_retried() = runTest {
        val env = ApiTestEnv()
        val failure = TransportException(null, "timeout")
        env.http.enqueueFailure(env.server.serviceUrl(service, setMethod), failure)
        // A second reply is available: it must stay unused (ambiguous write, never retried).
        env.enqueueCustom(service, setMethod)

        val e = assertFailsWith<TransportException> { LanguageApi(env.client).set(env.credentials, "de-DE") }

        assertSame(failure, e)
        assertEquals(1, env.http.calls.size)
        assertNoLeak(e, secrets(env))
    }

    @Test
    fun set_rejects_blank_language() = runTest {
        val env = ApiTestEnv()
        val api = LanguageApi(env.client)

        for (blank in listOf("", " ", "   ", "\t", "\n")) {
            val e = assertFailsWith<IllegalArgumentException> { api.set(env.credentials, blank) }
            assertEquals("language must not be blank", e.message, "'$blank'")
            assertNoLeak(e, secrets(env))
        }

        // Nothing is sent for a rejected argument.
        assertEquals(0, env.http.calls.size)
    }

    @Test
    fun set_does_not_change_the_Locale_field() = runTest { // [RF4]
        val env = ApiTestEnv()
        env.enqueueCustom(service, setMethod)

        LanguageApi(env.client).set(env.credentials, "de-DE")

        // Still the client's locale; the new language only goes in `Language`.
        assertEquals(JsonPrimitive("it-IT"), env.sentCustom(service, setMethod)["Locale"])
        assertEquals(JsonPrimitive("de-DE"), env.sentCustom(service, setMethod)["Language"])
    }

    @Test
    fun set_does_not_leak_the_requested_tag_when_the_server_fails() = runTest {
        val env = ApiTestEnv()
        env.http.enqueue(env.server.serviceUrl(service, setMethod), """{"d":"FAKE-LANGUAGE-TAG"}""")

        val e = assertFailsWith<ProtocolException> { LanguageApi(env.client).set(env.credentials, "FAKE-LANGUAGE-TAG") }

        assertIs<ProtocolError.Malformed>(e.error)
        assertNoLeak(e, secrets(env))
    }

    @Test
    fun set_is_marked_as_a_server_state_change_and_get_is_not() {
        val methods = LanguageApi::class.java.declaredMethods
        val set = methods.filter { it.name == "set" }
        val get = methods.filter { it.name == "get" }

        assertTrue(set.isNotEmpty())
        assertTrue(set.all { it.isAnnotationPresent(ServerStateChange::class.java) })
        assertTrue(get.isNotEmpty())
        assertTrue(get.none { it.isAnnotationPresent(ServerStateChange::class.java) })
    }
}
