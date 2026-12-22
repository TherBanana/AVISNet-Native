package dev.avisnet.next.data

import dev.avisnet.next.protocol.TransportException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import mockwebserver3.MockResponse
import okio.Buffer

/** The binary GET of the forms. */
class OkHttpHttpPortFilesTest {
    @Test
    fun bytes_come_back_untouched_and_may_exceed_the_cap_of_the_texts() = runNet {
        val bytes = ByteArray(4096) { it.toByte() }
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().body(Buffer().write(bytes)).build())
            assertContentEquals(bytes, shortTimeoutsPort(maxResponseBytes = 100).getBytes(server.loopbackUrl("/v.aspx")))
        }
    }

    @Test
    fun a_file_over_its_cap_is_refused() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().chunkedBody(Buffer().write(ByteArray(101)), 50).build())
            val port = OkHttpHttpPort.createForLoopbackTests(HttpTimeouts(read = Duration.ofSeconds(2)), maxFileBytes = 100)
            val error = assertFailsWith<TransportException> { port.getBytes(server.loopbackUrl("/v.aspx")) }
            assertEquals(TransportFailureKind.RESPONSE_TOO_LARGE, error.kind())
        }
    }

    @Test
    fun a_failure_never_shows_the_query() = runNet {
        startLoopbackServer().use { server ->
            server.enqueue(MockResponse.Builder().code(500).build())
            val error = assertFailsWith<TransportException> { shortTimeoutsPort().getBytes(server.loopbackUrl("/v.aspx?IdModulo=98765")) }
            assertFalse("98765" in error.toString() + error.cause)
        }
    }
}
