package dev.avisnet.next.data

import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import dev.avisnet.next.protocol.TransportException
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.suspendCancellableCoroutine
import mockwebserver3.MockResponse
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource

/**
 * Silent retries, leaked connections, and the bookkeeping of the callback of the port: the failures
 * that do not show up in a single-request test.
 */
class OkHttpHttpPortResilienceTest {
    private val path = "/avis/Server/WebServices/X.asmx/Op"

    private class CustomError : Error("custom")

    // --- No request is ever sent twice (the contract of HttpPort for writes) --------------------

    /** A status and the headers that could make an HTTP client send the same request again. */
    private data class Trigger(val label: String, val code: Int, val headers: List<Pair<String, String>> = emptyList())

    private val triggers = listOf(
        Trigger("408", 408),
        Trigger("408 Retry-After 0", 408, listOf("Retry-After" to "0")),
        Trigger("421", 421),
        Trigger("503", 503),
        Trigger("503 Retry-After 0", 503, listOf("Retry-After" to "0")),
        Trigger("503 Retry-After 1", 503, listOf("Retry-After" to "1")),
        Trigger("503 Retry-After date", 503, listOf("Retry-After" to "Wed, 21 Oct 2015 07:28:00 GMT")),
        Trigger("429 Retry-After 0", 429, listOf("Retry-After" to "0")),
        Trigger("401", 401, listOf("WWW-Authenticate" to "Basic realm=\"x\"")),
        Trigger("407", 407, listOf("Proxy-Authenticate" to "Basic realm=\"x\"")),
        Trigger("300", 300, listOf("Location" to "/other")),
        Trigger("301", 301, listOf("Location" to "/other")),
        Trigger("302", 302, listOf("Location" to "/other")),
        Trigger("303", 303, listOf("Location" to "/other")),
        Trigger("307", 307, listOf("Location" to "/other")),
        Trigger("308", 308, listOf("Location" to "/other")),
    )

    private fun triggered(trigger: Trigger): MockResponse {
        val builder = MockResponse.Builder().code(trigger.code).body("trigger")
        for ((name, value) in trigger.headers) builder.addHeader(name, value)
        return builder.build()
    }

    // A 407 can only come from a proxy: with no proxy OkHttp itself refuses it as a protocol error
    // (a network failure, no status). Every other answer is reported with its status.
    private fun assertStatusReported(trigger: Trigger, error: TransportException) {
        if (trigger.code == 407) {
            assertNull(error.httpStatus, trigger.label)
            assertEquals(TransportFailureKind.NETWORK, error.kind(), trigger.label)
        } else {
            assertEquals(trigger.code, error.httpStatus, trigger.label)
            assertEquals(TransportFailureKind.HTTP_STATUS, error.kind(), trigger.label)
        }
    }

    // [RF6] A POST that gets any of these answers is sent exactly once and the status goes up. Found by
    // the review of the task: OkHttp repeats a request after `503` + `Retry-After: 0` by itself,
    // whatever `retryOnConnectionFailure` says.
    @Test
    fun a_post_is_never_sent_twice_whatever_the_server_answers() = runNet {
        for (trigger in triggers) {
            startLoopbackServer().use { server ->
                server.enqueue(triggered(trigger))
                server.enqueue(okBody("second answer"))
                server.enqueue(okBody("third answer"))

                val error = assertFailsWith<TransportException>(trigger.label) {
                    shortTimeoutsPort().post(server.loopbackUrl(path), "{\"book\":1}")
                }

                assertStatusReported(trigger, error)
                assertEquals(1, server.requestCount, "requests for ${trigger.label}")
            }
        }
    }

    // [RF6] The reviewer's measurement, spelled out: 503 + Retry-After: 0, then a 200.
    @Test
    fun post_after_503_with_Retry_After_zero_is_sent_once_and_reports_503() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").body("busy").build())
            server.enqueue(okBody("second answer"))

            val error = assertFailsWith<TransportException> {
                shortTimeoutsPort().post(server.loopbackUrl(path), "{\"book\":1}")
            }

            assertEquals(503, error.httpStatus)
            assertEquals("HTTP 503 from 127.0.0.1$path", error.message)
            assertEquals(1, server.requestCount)
        }
    }

    // The tracker is read with GET, which has no body to protect and is a read. Measured on OkHttp
    // 5.5.1: it repeats a GET once after `503` + `Retry-After: 0`, and never after the other answers
    // of the table. It is harmless (a read) and documented in the KDoc of the port; the test pins the
    // measurement so that a change of OkHttp is noticed.
    @Test
    fun a_get_is_repeated_at_most_once_and_only_after_503_with_Retry_After_zero() = runNet {
        for (trigger in triggers) {
            startLoopbackServer().use { server ->
                server.enqueue(triggered(trigger))
                server.enqueue(okBody("second answer"))
                server.enqueue(okBody("third answer"))

                val outcome = runCatching { shortTimeoutsPort().get(server.loopbackUrl(path)) }

                val repeated = trigger.label == "503 Retry-After 0"
                if (repeated) {
                    assertEquals("second answer", outcome.getOrNull(), trigger.label)
                    assertEquals(2, server.requestCount, trigger.label)
                } else {
                    assertStatusReported(trigger, assertIs<TransportException>(outcome.exceptionOrNull(), trigger.label))
                    assertEquals(1, server.requestCount, trigger.label)
                }
            }
        }
    }

    // A server that closes the connection after answering is not a reason to send anything again.
    @Test
    fun connection_close_after_a_response_does_not_replay_the_next_post() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body("first").addHeader("Connection", "close").build())
            server.enqueue(okBody("second"))
            val port = shortTimeoutsPort()

            assertEquals("first", port.post(server.loopbackUrl(path), "{\"n\":1}"))
            assertEquals("second", port.post(server.loopbackUrl(path), "{\"n\":2}"))

            assertEquals(2, server.requestCount)
            assertEquals("{\"n\":1}", assertNotNull(assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body).utf8())
            assertEquals("{\"n\":2}", assertNotNull(assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body).utf8())
        }
    }

    // --- No leaked connections ------------------------------------------------------------------

    // A response that is not closed keeps its socket: errors, bodies over the cap and redirects must
    // all release the connection. Without the `use` of the port the pool ends with one connection per
    // such request.
    @Test
    fun mixed_failures_do_not_leak_connections() = runNet {
        startLoopbackServer().use { server ->
            val port = shortTimeoutsPort(maxResponseBytes = 1024)
            var sent = 0
            repeat(20) {
                server.enqueue(MockResponse.Builder().code(500).body("e".repeat(5000)).build())
                server.enqueue(okBody("ok"))
                server.enqueue(MockResponse.Builder().chunkedBody("c".repeat(5000), 500).build())
                server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/x").body("moved".repeat(500)).build())
                server.enqueue(okBody("ok"))
                assertEquals(500, assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }.httpStatus)
                assertEquals("ok", port.get(server.loopbackUrl(path)))
                assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }.kind())
                assertEquals(302, assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }.httpStatus)
                assertEquals("ok", port.get(server.loopbackUrl(path)))
                sent += 5
            }

            assertEquals(sent, server.requestCount)
            // OkHttp toglie la chiamata dal conteggio subito dopo aver consegnato la risposta: si aspetta.
            withTimeout(2_000) {
                while (port.runningCalls() != 0) delay(20)
            }
            val open = port.clientForTests.connectionPool.connectionCount()
            assertTrue(open <= 1, "$open connections left in the pool after $sent requests")
        }
    }

    // --- The reading of a response, without sockets -----------------------------------------------

    private class TrackedBody(text: String, private val declared: Long? = null) : ResponseBody() {
        val buffer = Buffer().writeUtf8(text)
        val initialSize = buffer.size
        var closed = false
            private set

        override fun contentType(): MediaType? = null

        override fun contentLength(): Long = declared ?: -1L

        override fun source(): BufferedSource = buffer

        override fun close() {
            closed = true
            super.close()
        }
    }

    private fun responseOf(code: Int, body: TrackedBody): Response = Response.Builder()
        .request(Request.Builder().url("https://example.test/x").build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("m")
        .body(body)
        .build()

    private val smallPort = OkHttpHttpPort.create(maxResponseBytes = 100)

    @Test
    fun a_response_is_always_closed_and_an_error_body_is_never_read() {
        // 2xx: read and closed.
        val ok = TrackedBody("hello")
        assertEquals("hello", smallPort.readResponse(responseOf(200, ok), "h/p") { true })
        assertTrue(ok.closed)

        // Not 2xx: closed, not read.
        for (code in listOf(302, 404, 500)) {
            val error = TrackedBody("secret error text")
            val failure = assertFailsWith<TransportException> { smallPort.readResponse(responseOf(code, error), "h/p") { true } }
            assertEquals(code, failure.httpStatus)
            assertTrue(error.closed, "closed after $code")
            assertEquals(error.initialSize, error.buffer.size, "the body of $code was read")
        }

        // Declared over the cap: closed, not read.
        val declared = TrackedBody("x".repeat(500), declared = 500)
        assertEquals(
            TransportFailureKind.RESPONSE_TOO_LARGE,
            assertFailsWith<TransportException> { smallPort.readResponse(responseOf(200, declared), "h/p") { true } }.kind(),
        )
        assertTrue(declared.closed)
        assertEquals(declared.initialSize, declared.buffer.size)

        // Over the cap without a declared length: closed.
        val undeclared = TrackedBody("x".repeat(500))
        assertEquals(
            TransportFailureKind.RESPONSE_TOO_LARGE,
            assertFailsWith<TransportException> { smallPort.readResponse(responseOf(200, undeclared), "h/p") { true } }.kind(),
        )
        assertTrue(undeclared.closed)
    }

    // The late answer of a call whose coroutine was cancelled meanwhile: closed, not even read.
    @Test
    fun the_late_response_of_a_cancelled_call_is_closed_unread() {
        val late = TrackedBody("late answer")

        smallPort.readResponse(responseOf(200, late), "h/p") { false }

        assertTrue(late.closed)
        assertEquals(late.initialSize, late.buffer.size)
    }

    // --- The callback always resumes the coroutine, exactly once ----------------------------------

    private suspend fun resume(compute: () -> String): String =
        suspendCancellableCoroutine { continuation -> continuation.resumeOnce("h/p", compute) }

    @Test
    fun a_value_resumes_the_coroutine_once() = runNet {
        // A second resume (a lost `delivered = true`) would throw "Already resumed" out of resumeOnce.
        assertEquals("text", resume { "text" })
    }

    @Test
    fun a_transport_exception_is_delivered_as_it_is() = runNet {
        val expected = TransportException(404, "HTTP 404 from h/p", TransportFailure(TransportFailureKind.HTTP_STATUS))
        val thrown = assertFailsWith<TransportException> { resume { throw expected } }
        assertSame(expected, thrown)
    }

    @Test
    fun an_io_exception_is_classified_and_a_runtime_exception_is_unexpected() = runNet {
        val io = assertFailsWith<TransportException> { resume { throw java.net.SocketTimeoutException("SECRET-TEXT") } }
        assertEquals("Timeout from h/p", io.message)
        assertEquals(TransportFailureKind.TIMEOUT, io.kind())
        assertEquals("SocketTimeoutException", io.failure().exceptionType)
        assertNoLeak(io, "SECRET-TEXT")

        val unexpected = assertFailsWith<TransportException> { resume { throw IllegalStateException("SECRET-TEXT") } }
        assertEquals("Unexpected failure with h/p", unexpected.message)
        assertEquals(TransportFailureKind.UNEXPECTED, unexpected.kind())
        assertEquals("IllegalStateException", unexpected.failure().exceptionType)
        assertNoLeak(unexpected, "SECRET-TEXT")
    }

    // F14a: an `Error` (an out of memory while reading the body) must not leave the caller suspended
    // forever: the caller is resumed with a fixed "unexpected failure" and the `Error` goes on.
    @Test
    fun an_Error_resumes_the_caller_with_a_fixed_failure_and_escapes() = runNet {
        var escaped: Throwable? = null
        val outcome = runCatching {
            suspendCancellableCoroutine<String> { continuation ->
                try {
                    continuation.resumeOnce("h/p") { throw CustomError() }
                } catch (error: CustomError) {
                    escaped = error
                }
            }
        }

        assertIs<CustomError>(escaped)
        val failure = assertIs<TransportException>(outcome.exceptionOrNull())
        assertNull(failure.httpStatus)
        assertEquals("Unexpected failure with h/p", failure.message)
        assertEquals(TransportFailureKind.UNEXPECTED, failure.kind())
        assertNull(failure.failure().exceptionType)
        assertNoLeak(failure, "custom")
    }

    @Test
    fun an_io_exception_text_never_reaches_the_failure() = runNet {
        // The classification is by type: an IOException whose text names a secret does not leak it.
        val failure = assertFailsWith<TransportException> { resume { throw IOException("https://example.test/x?PIN=SECRET-P") } }
        assertNoLeak(failure, "SECRET-P", "PIN=")
    }
}
