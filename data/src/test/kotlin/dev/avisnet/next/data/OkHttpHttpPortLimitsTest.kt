package dev.avisnet.next.data

import dev.avisnet.next.protocol.TrackerParser
import dev.avisnet.next.protocol.TransportException
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import okio.Buffer

/** Body handling of the port: size cap, framing, compression, charset. Limit 1024 bytes unless stated. */
class OkHttpHttpPortLimitsTest {
    private val path = "/avis/Server/WebServices/X.asmx/Op"
    private val limit = 1024

    private fun limitedPort() = shortTimeoutsPort(maxResponseBytes = limit)

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun bytesResponse(bytes: ByteArray): MockResponse.Builder =
        MockResponse.Builder().body(Buffer().write(bytes))

    // [RF3]
    @Test
    fun body_at_the_limit_is_returned_and_one_byte_more_is_refused() = runNet {
        startLoopbackServer().use { server ->
            val port = limitedPort()
            server.enqueue(okBody("a".repeat(limit)))
            assertEquals("a".repeat(limit), port.get(server.loopbackUrl(path)))

            server.enqueue(okBody("a".repeat(limit + 1)))
            val error = assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }

            assertNull(error.httpStatus)
            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, error.kind())
            assertEquals("Response too large from 127.0.0.1$path", error.message)
        }
    }

    // [RF3] The body is delayed: reading it would end in a timeout, not in "too large".
    @Test
    fun content_length_over_the_limit_is_refused_without_reading_it() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body("a".repeat(100_000)).bodyDelay(3, TimeUnit.SECONDS).build())
            val started = System.nanoTime()

            val error = assertFailsWith<TransportException> { limitedPort().get(server.loopbackUrl(path)) }

            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, error.kind())
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
        }
    }

    // [RF3] Declared 1000, sent 100, then the server closes: OkHttp reports an unexpected end of stream.
    @Test
    fun content_length_larger_than_the_real_body_is_NETWORK() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(
                MockResponse.Builder().body("x".repeat(100)).setHeader("Content-Length", "1000")
                    .onResponseEnd(SocketEffect.CloseSocket()).build(),
            )

            val error = assertFailsWith<TransportException> { limitedPort().get(server.loopbackUrl(path)) }

            assertNull(error.httpStatus)
            assertEquals(TransportFailureKind.NETWORK, error.kind())
            assertEquals("Network failure with 127.0.0.1$path", error.message)
        }
    }

    // [RF3] Documented in the KDoc of the port: OkHttp stops at the declared length without an error;
    // the caller sees a truncated text and its parser rejects it as malformed. No extra defence.
    @Test
    fun content_length_smaller_than_the_real_body_returns_the_truncated_text() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body("0123456789").setHeader("Content-Length", "5").build())

            assertEquals("01234", limitedPort().get(server.loopbackUrl(path)))
        }
    }

    // [RF3]
    @Test
    fun chunked_body_over_the_limit_is_refused() = runNet {
        startLoopbackServer().use { server ->
            val port = limitedPort()
            server.enqueue(MockResponse.Builder().chunkedBody("a".repeat(limit), 200).build())
            assertEquals("a".repeat(limit), port.get(server.loopbackUrl(path)))

            // One byte over, with no Content-Length to stop it early: only the cap after the read can.
            server.enqueue(MockResponse.Builder().chunkedBody("a".repeat(limit + 1), 200).build())
            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }.kind())

            server.enqueue(MockResponse.Builder().chunkedBody("a".repeat(5 * limit), 200).build())
            val error = assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }

            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, error.kind())
        }
    }

    // [RF3] ~64 KiB of zeros compress to well under the limit: only a cap applied after the
    // decompression can refuse it.
    @Test
    fun gzip_bomb_is_capped_after_decompression() = runNet {
        startLoopbackServer().use { server ->
            val compressed = gzip(ByteArray(64 * 1024))
            assertTrue(compressed.size < limit / 2, "the compressed bomb is ${compressed.size} bytes")
            server.enqueue(bytesResponse(compressed).addHeader("Content-Encoding", "gzip").build())

            val error = assertFailsWith<TransportException> { limitedPort().get(server.loopbackUrl(path)) }

            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, error.kind())
        }
    }

    // [RF3] The cap is on the decompressed size, to the byte: `limit` is returned, `limit + 1` is refused
    // (gzip has no Content-Length after OkHttp has undone it, so only the cap after the read can refuse).
    @Test
    fun gzip_body_at_the_limit_is_returned_and_one_byte_more_is_refused() = runNet {
        startLoopbackServer().use { server ->
            val port = limitedPort()
            server.enqueue(bytesResponse(gzip("a".repeat(limit).toByteArray())).addHeader("Content-Encoding", "gzip").build())
            assertEquals("a".repeat(limit), port.get(server.loopbackUrl(path)))

            server.enqueue(bytesResponse(gzip("a".repeat(limit + 1).toByteArray())).addHeader("Content-Encoding", "gzip").build())
            val error = assertFailsWith<TransportException> { port.get(server.loopbackUrl(path)) }
            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, error.kind())
        }
    }

    // [RF3] The same at the real default cap of 4 MiB: 5 MiB of zeros are a few KiB on the wire.
    @Test
    fun gzip_bomb_is_capped_at_the_default_limit() = runNet {
        startLoopbackServer().use { server ->
            val compressed = gzip(ByteArray(5 * 1024 * 1024))
            assertTrue(compressed.size < 16 * 1024, "the compressed bomb is ${compressed.size} bytes")
            server.enqueue(bytesResponse(compressed).addHeader("Content-Encoding", "gzip").build())

            val error = assertFailsWith<TransportException> {
                OkHttpHttpPort.createForLoopbackTests().get(server.loopbackUrl(path))
            }

            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, error.kind())
        }
    }

    @Test
    fun gzip_body_under_the_limit_is_decoded() = runNet {
        startLoopbackServer().use { server ->
            val text = "tracker ".repeat(25)
            val compressed = gzip(text.toByteArray(Charsets.UTF_8))
            server.enqueue(bytesResponse(compressed).addHeader("Content-Encoding", "gzip").build())

            assertEquals(text, limitedPort().get(server.loopbackUrl(path)))
            // The port did not set Accept-Encoding itself: OkHttp negotiates (and undoes) the gzip.
            val request = server.takeRequest(5, TimeUnit.SECONDS)
            assertEquals("gzip", request?.headers?.get("Accept-Encoding"))
        }
    }

    // [RF3]
    @Test
    fun utf8_accents_survive() = runNet {
        startLoopbackServer().use { server ->
            val text = "Bolzano/Bozen Mühlbach ß à è ì ò ù '"
            server.enqueue(bytesResponse(text.toByteArray(Charsets.UTF_8)).build())

            assertEquals(text, limitedPort().get(server.loopbackUrl(path)))
        }
    }

    // [RF3]
    @Test
    fun utf8_bom_is_stripped() = runNet {
        startLoopbackServer().use { server ->
            val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
            server.enqueue(bytesResponse(bom + "{\"a\":1}".toByteArray(Charsets.UTF_8)).build())
            val text = limitedPort().get(server.loopbackUrl(path))
            assertEquals("{\"a\":1}", text)
            assertFalse(text.startsWith("\uFEFF"))

            // The synthetic tracker with a BOM goes through the real parser (ledger of part 2).
            val tracker = """
                {"trackerStatus":1,"trackerMessage":"ok","avisNetMobile":{"appStatus":1,"appMessage":"",
                "appMinimumVersion":1,"appSuggestedVersion":2,"provinces":[{"provinceId":"XX",
                "provinceName":"Provincia Uno","provinceWebServiceRoot":"https://example.test/avis/",
                "provinceLicenseStatus":1}]}}
            """.trimIndent()
            server.enqueue(bytesResponse(bom + tracker.toByteArray(Charsets.UTF_8)).build())
            val info = TrackerParser.parse(OkHttpHttpPort.createForLoopbackTests().get(server.loopbackUrl(path)))
            assertEquals(1, info.provinces.size)
            assertEquals("XX", info.provinces.single().id)
        }
    }

    @Test
    fun a_bom_not_at_the_start_is_kept() = runNet {
        startLoopbackServer().use { server ->
            val port = limitedPort()
            server.enqueue(bytesResponse("ab\uFEFFcd".toByteArray(Charsets.UTF_8)).build())
            assertEquals("ab\uFEFFcd", port.get(server.loopbackUrl(path)))

            // Only the leading one is removed.
            server.enqueue(bytesResponse("\uFEFF\uFEFFx".toByteArray(Charsets.UTF_8)).build())
            assertEquals("\uFEFFx", port.get(server.loopbackUrl(path)))
        }
    }

    // [RF3] JSON is UTF-8 (RFC 8259): a wrong declaration of the server does not matter.
    @Test
    fun declared_charset_is_ignored() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(
                bytesResponse("è à".toByteArray(Charsets.UTF_8))
                    .setHeader("Content-Type", "application/json; charset=iso-8859-1").build(),
            )

            assertEquals("è à", limitedPort().get(server.loopbackUrl(path)))
        }
    }

    // [RF3] The caller decides: the parser of the protocol judges an empty body malformed.
    @Test
    fun empty_2xx_body_is_the_empty_string() = runNet {
        startLoopbackServer().use { server ->
            val port = limitedPort()
            server.enqueue(okBody(""))
            assertEquals("", port.get(server.loopbackUrl(path)))
            server.enqueue(MockResponse.Builder().code(204).build())
            assertEquals("", port.post(server.loopbackUrl(path), "{}"))
        }
    }

    @Test
    fun invalid_utf8_does_not_throw() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(bytesResponse(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())).build())

            assertEquals("a\uFFFDb", limitedPort().get(server.loopbackUrl(path)))
        }
    }
}
