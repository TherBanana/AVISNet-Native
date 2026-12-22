package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `TestSupport.kt` is the base of the privacy and write-safety tests: these tests make sure its
 * helpers fail when they must (a vacuous `assertNoLeak` would make every privacy test pass).
 */
class TestSupportTest {
    // ---- assertNoLeak ----

    private class SecretCause(message: String) : RuntimeException(message)

    @Test
    fun assertNoLeak_passes_on_a_clean_error() {
        assertNoLeak(malformedReply("fixed text"), listOf("SECRET-VALUE", "3456"))
        assertNoLeak(IllegalStateException("plain", IllegalArgumentException("also plain")), listOf("SECRET-VALUE"))
        assertNoLeak(RuntimeException("no secrets given"), emptyList())
    }

    @Test
    fun assertNoLeak_fails_when_the_secret_is_in_the_message() {
        assertFailsWith<AssertionError> { assertNoLeak(IllegalStateException("has SECRET-VALUE inside"), listOf("SECRET-VALUE")) }
    }

    @Test
    fun assertNoLeak_fails_when_the_secret_is_only_in_toString() {
        val error = object : RuntimeException("clean message") {
            override fun toString(): String = "Custom(SECRET-VALUE)"
        }

        assertFailsWith<AssertionError> { assertNoLeak(error, listOf("SECRET-VALUE")) }
    }

    @Test
    fun assertNoLeak_fails_when_the_secret_is_in_a_cause() {
        assertFailsWith<AssertionError> {
            assertNoLeak(IllegalStateException("clean", SecretCause("SECRET-VALUE")), listOf("SECRET-VALUE"))
        }
        // Two levels down.
        assertFailsWith<AssertionError> {
            assertNoLeak(
                IllegalStateException("clean", IllegalStateException("clean too", SecretCause("SECRET-VALUE"))),
                listOf("SECRET-VALUE"),
            )
        }
    }

    // ---- FakeHttp ----

    @Test
    fun FakeHttp_answers_each_url_from_its_own_FIFO_queue() = runTest {
        val http = FakeHttp()
        http.enqueue("https://example.test/a", "a1")
        http.enqueue("https://example.test/b", "b1")
        http.enqueue("https://example.test/a", "a2")

        assertEquals("a1", http.post("https://example.test/a", "{}"))
        assertEquals("b1", http.get("https://example.test/b"))
        assertEquals("a2", http.post("https://example.test/a", "{}"))
        assertEquals(listOf("POST", "GET", "POST"), http.calls.map { it.method })
        assertEquals(2, http.callsTo("https://example.test/a").size)
        assertEquals(1, http.callsTo("https://example.test/b").size)
    }

    @Test
    fun FakeHttp_url_with_nothing_queued_is_an_error_unless_there_is_a_fallback() = runTest {
        val http = FakeHttp()
        assertFailsWith<IllegalStateException> { http.get("https://example.test/none") }

        http.enqueue("https://example.test/a", "a1")
        http.post("https://example.test/a", "{}")
        // A drained queue is the same as nothing queued.
        assertFailsWith<IllegalStateException> { http.post("https://example.test/a", "{}") }

        http.fallback = { url -> "fallback for $url" }
        assertEquals("fallback for https://example.test/none", http.get("https://example.test/none"))
        // The queue still wins over the fallback.
        http.enqueue("https://example.test/a", "a2")
        assertEquals("a2", http.post("https://example.test/a", "{}"))
    }

    @Test
    fun FakeHttp_enqueueFailure_throws_the_given_error_once_in_order() = runTest {
        val http = FakeHttp()
        val failure = TransportException(500, "HTTP 500")
        http.enqueue("https://example.test/a", "first")
        http.enqueueFailure("https://example.test/a", failure)
        http.enqueue("https://example.test/a", "third")

        assertEquals("first", http.post("https://example.test/a", "{}"))
        val thrown = assertFailsWith<TransportException> { http.post("https://example.test/a", "{}") }
        assertTrue(thrown === failure)
        assertEquals("third", http.post("https://example.test/a", "{}"))
        // The failed call was recorded too.
        assertEquals(3, http.calls.size)
    }

    @Test
    fun FakeHttp_records_method_url_and_body() = runTest {
        val http = FakeHttp()
        http.enqueue("https://example.test/a", "x")
        http.enqueue("https://example.test/b", "y")

        http.post("https://example.test/a", """{"k":1}""")
        http.get("https://example.test/b")

        val (post, get) = http.calls
        assertEquals(Triple("POST", "https://example.test/a", """{"k":1}"""), Triple(post.method, post.url, post.body))
        assertEquals(Triple("GET", "https://example.test/b", ""), Triple(get.method, get.url, get.body))
    }

    // ---- sentCustom ----

    private fun customBody(inner: String): String = buildJsonObject { put("jsonString", inner) }.toString()

    @Test
    fun sentCustom_without_index_requires_exactly_one_request() = runTest {
        val env = ApiTestEnv()
        val url = env.server.serviceUrl("SvcWS", "Method")
        env.http.fallback = { "{}" }

        assertFailsWith<AssertionError> { env.sentCustom("SvcWS", "Method") } // none sent

        env.http.post(url, customBody("""{"a":1}"""))
        assertEquals("1", env.sentCustom("SvcWS", "Method").getValue("a").toString())

        env.http.post(url, customBody("""{"a":2}"""))
        assertFailsWith<AssertionError> { env.sentCustom("SvcWS", "Method") } // two sent
        // With an index each one is reachable, in order; one past the end is not.
        assertEquals("1", env.sentCustom("SvcWS", "Method", 0).getValue("a").toString())
        assertEquals("2", env.sentCustom("SvcWS", "Method", 1).getValue("a").toString())
        assertFailsWith<AssertionError> { env.sentCustom("SvcWS", "Method", 2) }
    }

    @Test
    fun sentCustom_only_looks_at_its_own_method() = runTest {
        val env = ApiTestEnv()
        env.http.fallback = { "{}" }
        env.http.post(env.server.serviceUrl("SvcWS", "Other"), customBody("""{"a":9}"""))
        env.http.post(env.server.serviceUrl("SvcWS", "Method"), customBody("""{"a":1}"""))

        assertEquals("1", env.sentCustom("SvcWS", "Method").getValue("a").toString())
    }
}
