package dev.avisnet.next.data

import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.TransportException
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect

// --- Shared helpers of the port tests (the only tests allowed to open sockets: OkHttpHttpPort*Test.kt) ---

/** A server on the loopback interface only, ephemeral port. Never a real host. */
internal fun startLoopbackServer(): MockWebServer {
    val server = MockWebServer()
    server.start(InetAddress.getByName("127.0.0.1"), 0)
    return server
}

/** Built by hand: `MockWebServer.url()` may answer with the machine name, which is not loopback. */
internal fun MockWebServer.loopbackUrl(path: String): String = "http://127.0.0.1:$port$path"

/** A port that was open a moment ago and is closed now: connecting to it is refused. */
internal fun closedLoopbackPort(): Int {
    val server = startLoopbackServer()
    val port = server.port
    server.close()
    return port
}

/** Real time (OkHttp timeouts are real): `runBlocking` with a guard, never `runTest`. */
internal fun runNet(block: suspend CoroutineScope.() -> Unit) {
    runBlocking { withTimeout(GUARD_MILLIS) { block() } }
}

internal const val GUARD_MILLIS = 10_000L

internal fun shortTimeoutsPort(
    read: Duration = Duration.ofMillis(400),
    call: Duration = Duration.ofMillis(1500),
    maxResponseBytes: Int = OkHttpHttpPort.DEFAULT_MAX_RESPONSE_BYTES,
): OkHttpHttpPort = OkHttpHttpPort.createForLoopbackTests(
    HttpTimeouts(connect = Duration.ofSeconds(2), read = read, write = Duration.ofSeconds(2), call = call),
    maxResponseBytes,
)

internal fun okBody(text: String): MockResponse = MockResponse.Builder().body(text).build()

internal fun TransportException.failure(): TransportFailure = assertIs<TransportFailure>(cause)

internal fun TransportException.kind(): TransportFailureKind = failure().kind

/** Neither the message, nor `toString()`, nor any cause of [error] may contain one of [secrets]. */
internal fun assertNoLeak(error: Throwable, vararg secrets: String) {
    var current: Throwable? = error
    var depth = 0
    while (current != null) {
        assertTrue(depth++ < 3, "the cause chain of a transport error is TransportException -> TransportFailure")
        assertTrue(current.suppressed.isEmpty(), "a transport error suppresses nothing")
        val texts = listOf(
            current.message.orEmpty(),
            current.toString(),
            current.localizedMessage.orEmpty(),
            current.stackTrace.joinToString("\n"),
        )
        for (secret in secrets) {
            for (text in texts) {
                assertFalse(secret in text, "a transport error leaks '$secret' in its text")
            }
        }
        current = current.cause
    }
    assertNull(assertIs<TransportFailure>(error.cause).cause, "TransportFailure carries no cause")
}

class OkHttpHttpPortTest {
    private val path = "/avis/Server/WebServices/X.asmx/Op"

    @Test
    fun get_sends_Accept_json_and_no_body() = runNet {
        val server = startLoopbackServer()
        server.use {
            it.enqueue(okBody("ok"))
            val port = shortTimeoutsPort()

            port.get(it.loopbackUrl("$path?ts=1"))

            val request = assertNotNull(it.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("GET", request.method)
            assertEquals("application/json", request.headers["Accept"])
            assertEquals(OkHttpHttpPort.DEFAULT_USER_AGENT, request.headers["User-Agent"])
            assertNull(request.headers["Cookie"])
            assertNull(request.headers["Authorization"])
            assertEquals(0, request.body?.size ?: 0)
        }
    }

    @Test
    fun post_sends_json_body_with_utf8_content_type() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(okBody("{}"))
            val port = shortTimeoutsPort()

            port.post(server.loopbackUrl(path), "{\"a\":\"è\"}")

            val request = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            val contentType = assertNotNull(request.headers["Content-Type"]).lowercase()
            assertTrue(contentType.startsWith("application/json"), contentType)
            assertTrue("charset=utf-8" in contentType, contentType)
            assertEquals("application/json", request.headers["Accept"])
            assertEquals("{\"a\":\"è\"}", assertNotNull(request.body).utf8())
        }
    }

    @Test
    fun the_post_has_a_content_length_and_is_never_chunked() = runNet {
        // `OneShotBody` must pass on the length of the body: with `-1` OkHttp sends `Transfer-Encoding: chunked`, which an
        // old IIS/ASMX or a WAF in front of it may refuse. The length is the number of BYTES of the UTF-8 text.
        startLoopbackServer().use { server ->
            val port = shortTimeoutsPort()
            for (body in listOf("{}", "{\"a\":\"è€\"}", "{\"t\":\"" + "è".repeat(50_000) + "\"}")) {
                server.enqueue(okBody("{}"))

                port.post(server.loopbackUrl(path), body)

                val request = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                val bytes = body.toByteArray(Charsets.UTF_8).size
                assertEquals(bytes.toString(), request.headers["Content-Length"], "Content-Length of ${body.length} characters")
                assertNull(request.headers["Transfer-Encoding"], "the POST is not chunked")
                assertEquals(bytes.toLong(), request.bodySize)
                assertEquals(body, assertNotNull(request.body).utf8())
            }
        }
    }

    @Test
    fun returns_the_body_of_a_2xx() = runNet {
        startLoopbackServer().use { server ->
            val port = shortTimeoutsPort()
            for (code in listOf(200, 201, 202)) {
                server.enqueue(MockResponse.Builder().code(code).body("body-$code").build())
                assertEquals("body-$code", port.get(server.loopbackUrl(path)))
                server.enqueue(MockResponse.Builder().code(code).body("post-$code").build())
                assertEquals("post-$code", port.post(server.loopbackUrl(path), "{}"))
            }
        }
    }

    // [RF1]
    @Test
    fun non_2xx_throws_TransportException_with_status_and_fixed_message() = runNet {
        startLoopbackServer().use { server ->
            val port = shortTimeoutsPort()
            for (code in listOf(404, 500, 503, 429)) {
                server.enqueue(MockResponse.Builder().code(code).body("server-text-$code").build())
                val getError = assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }
                assertEquals(code, getError.httpStatus)
                assertEquals("HTTP $code from 127.0.0.1$path", getError.message)
                assertEquals(TransportFailureKind.HTTP_STATUS, getError.kind())
                assertNull(getError.failure().exceptionType)

                server.enqueue(MockResponse.Builder().code(code).body("server-text-$code").build())
                val postError = assertFailsWith<TransportException> { port.post(server.loopbackUrl(path), "{}") }
                assertEquals(code, postError.httpStatus)
                assertEquals("HTTP $code from 127.0.0.1$path", postError.message)
            }
        }
    }

    // [RF1] If the port read the body of an error it would wait for the delayed body and time out instead.
    @Test
    fun non_2xx_body_is_not_read() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().code(500).body("late-body").bodyDelay(3, TimeUnit.SECONDS).build())
            val port = shortTimeoutsPort()

            val error = assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }

            assertEquals(500, error.httpStatus)
            assertEquals(TransportFailureKind.HTTP_STATUS, error.kind())
        }
    }

    @Test
    fun error_messages_never_contain_query_body_or_headers() = runNet {
        val secrets = arrayOf("SECRET-Q", "SECRET-P", "SECRET-REQ", "SECRET-RESP", "SECRET-H")
        val query = "?ts=SECRET-Q&PIN=SECRET-P"
        val limited = shortTimeoutsPort(maxResponseBytes = 16)
        val production = OkHttpHttpPort.create(HttpTimeouts(connect = Duration.ofSeconds(1)))
        val errors = mutableListOf<TransportException>()

        startLoopbackServer().use { server ->
            val port = shortTimeoutsPort()
            // HTTP status, with the secret echoed in the body and in a header.
            server.enqueue(
                MockResponse.Builder().code(500).addHeader("X-Secret", "SECRET-H").body("SECRET-RESP").build(),
            )
            errors += assertFailsWith<TransportException> { port.post(server.loopbackUrl("$path$query"), "SECRET-REQ") }
            // Redirect (a 3xx is a non-2xx response).
            server.enqueue(
                MockResponse.Builder().code(302).addHeader("Location", "/x?PIN=SECRET-P").addHeader("X-Secret", "SECRET-H")
                    .body("SECRET-RESP").build(),
            )
            errors += assertFailsWith<TransportException> { port.post(server.loopbackUrl("$path$query"), "SECRET-REQ") }
            // Timeout.
            server.enqueue(MockResponse.Builder().body("SECRET-RESP").onResponseStart(SocketEffect.Stall).build())
            errors += assertFailsWith<TransportException> { port.post(server.loopbackUrl("$path$query"), "SECRET-REQ") }
            // Too large.
            server.enqueue(okBody("SECRET-RESP-SECRET-RESP-SECRET-RESP"))
            errors += assertFailsWith<TransportException> { limited.get(server.loopbackUrl("$path$query")) }
            // Production port: refuses http.
            errors += assertFailsWith<TransportException> { production.post(server.loopbackUrl("$path$query"), "SECRET-REQ") }
        }
        // Connection refused.
        errors += assertFailsWith<TransportException> {
            shortTimeoutsPort().post("http://127.0.0.1:${closedLoopbackPort()}$path$query", "SECRET-REQ")
        }
        // Invalid URLs (userInfo with a secret, secret query on a garbage string).
        errors += assertFailsWith<TransportException> {
            production.get("https://" + "user:SECRET-P@example.test$path$query")
        }
        errors += assertFailsWith<TransportException> { production.get("not a url$query") }

        assertEquals(8, errors.size)
        for (error in errors) {
            assertNoLeak(error, *secrets, "ts=", "PIN=")
        }
        // The fixed messages hold host and path, never the port.
        assertEquals(
            listOf(
                TransportFailureKind.HTTP_STATUS,
                TransportFailureKind.HTTP_STATUS,
                TransportFailureKind.TIMEOUT,
                TransportFailureKind.RESPONSE_TOO_LARGE,
                TransportFailureKind.INSECURE_URL,
                TransportFailureKind.NETWORK,
                TransportFailureKind.INVALID_URL,
                TransportFailureKind.INVALID_URL,
            ),
            errors.map { it.kind() },
        )
        assertEquals("HTTP 500 from 127.0.0.1$path", errors[0].message)
        assertEquals("HTTP 302 from 127.0.0.1$path", errors[1].message)
        assertEquals("Timeout from 127.0.0.1$path", errors[2].message)
        assertEquals("Response too large from 127.0.0.1$path", errors[3].message)
        assertEquals("Refused URL (HTTPS required)", errors[4].message)
        assertEquals("Network failure with 127.0.0.1$path", errors[5].message)
        assertEquals("Refused URL (invalid)", errors[6].message)
        assertEquals("Refused URL (invalid)", errors[7].message)
    }

    // [RF1]
    @Test
    fun redirect_is_not_followed() = runNet {
        startLoopbackServer().use { first ->
            startLoopbackServer().use { second ->
                second.enqueue(okBody("followed"))
                first.enqueue(MockResponse.Builder().code(302).addHeader("Location", second.loopbackUrl("/target")).build())
                val port = shortTimeoutsPort()

                val error = assertFailsWith<TransportException> { port.get(first.loopbackUrl(path)) }

                assertEquals(302, error.httpStatus)
                assertEquals(TransportFailureKind.HTTP_STATUS, error.kind())
                assertEquals(1, first.requestCount)
                assertEquals(0, second.requestCount)
            }
        }
    }

    // [RF1] A 307 asks the client to repeat the POST, body included, somewhere else: never.
    @Test
    fun redirect_307_keeps_the_post_body_off_the_wire_of_the_target() = runNet {
        startLoopbackServer().use { first ->
            startLoopbackServer().use { second ->
                second.enqueue(okBody("followed"))
                first.enqueue(MockResponse.Builder().code(307).addHeader("Location", second.loopbackUrl("/target")).build())
                val port = shortTimeoutsPort()

                val error = assertFailsWith<TransportException> { port.post(first.loopbackUrl(path), "SECRET-REQ") }

                assertEquals(307, error.httpStatus)
                assertEquals(1, first.requestCount)
                assertEquals(0, second.requestCount)
            }
        }
    }

    // [RF1]
    @Test
    fun connection_refused_is_NETWORK() = runNet {
        val port = shortTimeoutsPort()

        val error = assertFailsWith<TransportException> { port.get("http://127.0.0.1:${closedLoopbackPort()}$path") }

        assertNull(error.httpStatus)
        assertEquals(TransportFailureKind.NETWORK, error.kind())
        assertEquals("Network failure with 127.0.0.1$path", error.message)
        assertEquals("ConnectException", error.failure().exceptionType)
    }

    // [RF1]
    @Test
    fun read_timeout_is_TIMEOUT() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body("never").onResponseStart(SocketEffect.Stall).build())
            val port = shortTimeoutsPort()
            val started = System.nanoTime()

            val error = assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }

            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue(elapsedMillis < 5_000, "took $elapsedMillis ms")
            assertNull(error.httpStatus)
            assertEquals(TransportFailureKind.TIMEOUT, error.kind())
            assertEquals("Timeout from 127.0.0.1$path", error.message)
        }
    }

    // The body arrives in small pieces, each one inside the read timeout, but the whole takes longer
    // than the call timeout: only the overall timeout can stop it. The control port proves the setup:
    // with a generous call timeout the very same response is delivered.
    @Test
    fun call_timeout_bounds_a_slow_body() = runNet {
        startLoopbackServer().use { server ->
            val slow = MockResponse.Builder().body("x".repeat(300)).throttleBody(10, 50, TimeUnit.MILLISECONDS).build()
            server.enqueue(slow)
            server.enqueue(slow)

            val control = shortTimeoutsPort(read = Duration.ofMillis(400), call = Duration.ofSeconds(8))
            assertEquals("x".repeat(300), control.get(server.loopbackUrl(path)))

            val bounded = shortTimeoutsPort(read = Duration.ofMillis(400), call = Duration.ofMillis(800))
            val error = assertFailsWith<TransportException> { bounded.get(server.loopbackUrl(path)) }
            assertEquals(TransportFailureKind.TIMEOUT, error.kind())
        }
    }

    // [RF6] Mandatory scenario (pre-flight F1): OkHttp only retries on a connection that is already in
    // the pool. The server closes the reused connection after receiving the second POST. With
    // `retryOnConnectionFailure(true)` OkHttp would send it again (3 requests, 2nd call succeeds).
    @Test
    fun pooled_connection_closed_by_the_server_is_NETWORK_and_the_post_is_not_replayed() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(okBody("first"))
            server.enqueue(MockResponse.Builder().body("second").onResponseStart(SocketEffect.CloseSocket()).build())
            server.enqueue(okBody("replayed"))
            val port = shortTimeoutsPort()

            assertEquals("first", port.post(server.loopbackUrl(path), "{\"n\":1}"))
            val error = assertFailsWith<TransportException> { port.post(server.loopbackUrl(path), "{\"n\":2}") }

            assertNull(error.httpStatus)
            assertEquals(TransportFailureKind.NETWORK, error.kind())
            assertEquals(2, server.requestCount)
        }
    }

    // [RF4]
    @Test
    fun cancelling_the_coroutine_cancels_the_call() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body("never").onResponseStart(SocketEffect.Stall).build())
            val port = OkHttpHttpPort.createForLoopbackTests()
            val observed = AtomicReference<TransportException?>(null)

            val job = launch(Dispatchers.Default) {
                try {
                    port.get(server.loopbackUrl(path))
                } catch (failure: TransportException) {
                    observed.set(failure)
                }
            }
            withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            assertEquals(1, port.runningCalls())

            job.cancel()
            withTimeout(5_000) { job.join() }

            assertTrue(job.isCancelled)
            assertNull(observed.get(), "a cancellation must not surface as a TransportException")
            withTimeout(2_000) {
                while (port.runningCalls() != 0) delay(20)
            }
        }
    }

    // [RF4] What this proves is that the port stays usable and holds no call after a cancellation while the
    // answer is on its way. That the late response itself is closed is proved without sockets by
    // `the_late_response_of_a_cancelled_call_is_closed_unread` and, for the pool, by `mixed_failures_do_not_leak_connections`.
    @Test
    fun a_port_cancelled_while_the_answer_is_on_its_way_stays_usable() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body("late").headersDelay(300, TimeUnit.MILLISECONDS).build())
            server.enqueue(okBody("second"))
            val port = OkHttpHttpPort.createForLoopbackTests()

            val job = launch(Dispatchers.Default) { port.post(server.loopbackUrl(path), "{}") }
            withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            job.cancel()
            withTimeout(5_000) { job.join() }
            withTimeout(2_000) {
                while (port.runningCalls() != 0) delay(20)
            }
            assertEquals("second", port.post(server.loopbackUrl(path), "{}"))
        }
    }

    // [RF4]
    @Test
    fun cancellation_exception_is_not_wrapped() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body("never").onResponseStart(SocketEffect.Stall).build())
            server.enqueue(MockResponse.Builder().body("never").onResponseStart(SocketEffect.Stall).build())
            val port = OkHttpHttpPort.createForLoopbackTests()

            // Cancelled from the outside.
            val deferred = async(Dispatchers.Default) { port.get(server.loopbackUrl(path)) }
            withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            deferred.cancel()
            assertFailsWith<CancellationException> { deferred.await() }
            assertTrue(deferred.isCancelled)

            // Cancelled by a timeout of the caller: still a CancellationException, not a TransportException.
            assertFailsWith<TimeoutCancellationException> {
                withTimeout(300) { port.get(server.loopbackUrl(path)) }
            }
            withTimeout(2_000) {
                while (port.runningCalls() != 0) delay(20)
            }
        }
    }

    @Test
    fun concurrent_calls_all_succeed() = runNet {
        startLoopbackServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = okBody("reply:" + request.target)
            }
            val port = OkHttpHttpPort.createForLoopbackTests()

            val replies = (1..10).map { n -> async(Dispatchers.Default) { port.get(server.loopbackUrl("/n$n")) } }.awaitAll()

            assertEquals((1..10).map { "reply:/n$it" }, replies)
            assertEquals(10, server.requestCount)
        }
    }

    @Test
    fun production_port_refuses_http_even_on_loopback() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(okBody("must not be fetched"))
            val port: HttpPort = OkHttpHttpPort.create()

            val getError = assertFailsWith<TransportException> { port.get(server.loopbackUrl("/x")) }
            val postError = assertFailsWith<TransportException> { port.post(server.loopbackUrl("/x"), "{}") }

            for (error in listOf(getError, postError)) {
                assertNull(error.httpStatus)
                assertEquals("Refused URL (HTTPS required)", error.message)
                assertEquals(TransportFailureKind.INSECURE_URL, error.kind())
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun loopback_port_refuses_http_to_other_hosts() = runNet {
        startLoopbackServer().use { server ->
            val port = shortTimeoutsPort()

            val error = assertFailsWith<TransportException> { port.get("http://example.test/x?ts=SECRET-Q") }

            assertNull(error.httpStatus)
            assertEquals("Refused URL (HTTPS required)", error.message)
            assertEquals(TransportFailureKind.INSECURE_URL, error.kind())
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun loopback_port_lets_every_loopback_host_name_through_the_url_check() = runNet {
        val closed = closedLoopbackPort()
        val port = shortTimeoutsPort()
        for (host in listOf("127.0.0.1", "localhost", "[::1]")) {
            val error = assertFailsWith<TransportException> { port.get("http://$host:$closed/x") }
            // The check let it through: the failure is the (refused) connection, not the URL.
            assertEquals(TransportFailureKind.NETWORK, error.kind(), host)
        }
    }

    @Test
    fun refuses_invalid_urls_and_userinfo() = runNet {
        val port = OkHttpHttpPort.create()
        val urls = listOf(
            "not a url",
            "",
            "https://" + "SECRETU:SECRETPW@example.test/x",
            "https://" + "SECRETU@example.test/x",
            "https:///x",
            "https:////x",
            "https:/example.test/x",
            "https:example.test/x",
            "https:\\\\example.test/x",
            "https://",
            "https:/h.invalid/x?a=://b",
            "https:h.invalid/x?a=://b",
            "https:\\\\h.invalid/x?a=://b",
            "  https:/h.invalid/x?a=://b",
            "ftp://example.test/x",
        )
        for (url in urls) {
            val error = assertFailsWith<TransportException> { port.get(url) }
            assertNull(error.httpStatus, url)
            assertEquals("Refused URL (invalid)", error.message, url)
            assertEquals(TransportFailureKind.INVALID_URL, error.kind(), url)
            assertNoLeak(error, "SECRETPW", "SECRETU")
        }
        val postError = assertFailsWith<TransportException> { port.post("https://" + "SECRETU:SECRETPW@example.test/x", "{}") }
        assertEquals(TransportFailureKind.INVALID_URL, postError.kind())
    }

    @Test
    fun https_scheme_is_accepted_by_the_url_check() = runNet {
        val port = OkHttpHttpPort.create(HttpTimeouts(connect = Duration.ofSeconds(2)))

        val error = assertFailsWith<TransportException> { port.get("https://127.0.0.1:1/x") }

        // Fails on the network (or the handshake), never because of the URL check.
        assertTrue(error.kind() == TransportFailureKind.NETWORK || error.kind() == TransportFailureKind.TLS, "${error.kind()}")
    }
}
