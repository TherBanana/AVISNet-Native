package dev.avisnet.next.protocol

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Source-level guards (the working directory of a Gradle test task is the module directory):
 * tests never reach a real server and the main sources never print or log, because requests and
 * replies hold personal data.
 */
class TestHygieneTest {
    private fun kotlinFiles(dir: String): List<File> {
        val files = File(dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.isNotEmpty(), "no sources found under $dir")
        return files
    }

    @Test
    fun test_sources_only_use_example_test_urls() {
        var found = 0
        for (file in kotlinFiles("src/test/kotlin")) {
            for ((index, line) in file.readLines().withIndex()) {
                for (match in URL_HOST.findAll(line)) {
                    found++
                    assertEquals("example.test", match.groupValues[1], "${file.name}:${index + 1} uses a URL not on example.test")
                }
            }
        }
        // The guard is not vacuous: a broken regex that matched nothing would pass the loop above.
        assertTrue(found > 0, "no URL found in the test sources")
    }

    @Test
    fun url_regex_self_test() {
        assertEquals("example.test", URL_HOST.find("""val u = "https://example.test/avis/x"""")?.groupValues?.get(1))
        // Built by concatenation so that this very file does not hold a URL outside example.test.
        assertEquals("other.invalid", URL_HOST.find("ht" + "tp://other.invalid/a")?.groupValues?.get(1))
    }

    @Test
    fun test_sources_do_not_open_real_connections() {
        val forbidden = listOf("java.net.", "HttpURLConnection", "Socket(", "HttpClient", "OkHttp")
        for (file in kotlinFiles("src/test/kotlin").filter { it.name != "TestHygieneTest.kt" }) {
            val text = file.readText()
            for (token in forbidden) {
                assertFalse(token in text, "${file.name} mentions '$token'")
            }
        }
    }

    @Test
    fun main_sources_never_print_or_log() {
        val forbidden = listOf(
            "System.out", "System.err", "printStackTrace", "java.util.logging", "android.util.Log",
            "slf4j", "Timber", "Logger",
        )
        for (file in kotlinFiles("src/main/kotlin")) {
            val text = file.readText()
            assertFalse(PRINT_CALL.containsMatchIn(text), "${file.name} calls print/println")
            for (token in forbidden) {
                assertFalse(token in text, "${file.name} mentions '$token'")
            }
        }
    }

    @Test
    fun print_regex_self_test() {
        assertTrue(PRINT_CALL.containsMatchIn("print(\"x\")"))
        assertTrue(PRINT_CALL.containsMatchIn("println(value)"))
        assertFalse(PRINT_CALL.containsMatchIn("fingerprint(value)"))
        assertFalse(PRINT_CALL.containsMatchIn("e.printStackTrace()"))
    }

    private companion object {
        val PRINT_CALL = Regex("""\bprint(ln)?\(""")
        val URL_HOST = Regex("""https?://([^/\s"'$:)\\]*)""")
    }
}
