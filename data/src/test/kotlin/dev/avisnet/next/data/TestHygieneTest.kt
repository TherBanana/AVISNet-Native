package dev.avisnet.next.data

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Source-level guards (the working directory of a Gradle test task is the module directory; the
 * sources are declared as inputs of `tasks.test` in `build.gradle.kts`, so these guards run on
 * every change, even a comment-only one).
 *
 * Every rule is a pure function over (file name, text) so that a self-test can prove it is not
 * vacuous. The guards scan the files that exist: a file planned for a later task that is not there
 * yet is not an error. The only tests allowed to open sockets (MockWebServer on loopback) are the
 * ones named `OkHttpHttpPort*Test.kt`; this file is excluded from the test scan because its own
 * sample strings contain the very tokens it forbids.
 *
 * Which view of the text each rule reads:
 * - **Code view** ([codeView]): comments (`//`, nested block comments, KDoc) and the CONTENT of
 *   string and char literals are blanked; the code inside `${...}` templates and the names in
 *   `$name` templates are kept. Used by every rule about APIs and tokens, so a KDoc that explains
 *   "no `java.util.logging`, no `TrustManager`, never read `.message`" is fine, and a string such
 *   as `"Logger"` is fine too. Limits: the scanner is a small hand-written lexer, not the Kotlin
 *   compiler (an unterminated string literal ends at the line end); a forbidden API reached by
 *   name through a string (`Class.forName("...")`) or hidden behind an import alias is invisible.
 *   The guards are a net for honest mistakes, not a defence against a determined author.
 * - **Raw view**: the URL rules read comments and literals too, because a real host in a comment
 *   is still a real host in the repository. They only look at URLs written out in one piece: a
 *   host built at run time (`"https://" + host`, `"https://$h/x"`, a split literal) is invisible,
 *   and a bare scheme such as `http://` in prose has no host, so it is ignored. The second line of
 *   defence for run-time hosts is the socket rule (only the port tests open sockets). The host of
 *   a URL is what follows an optional `userInfo@`, so a test of the userInfo rule is not flagged.
 * - Import lines are dropped for the `CookieJar` rule only: the rule is about usage, and
 *   `CookieJar.NO_COOKIES` needs the import.
 */
class TestHygieneTest {
    private fun kotlinFiles(dir: String): List<File> {
        val files = File(dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.isNotEmpty(), "no sources found under $dir")
        return files
    }

    private fun testFiles(): List<File> = kotlinFiles("src/test/kotlin").filter { it.name != THIS_FILE }

    private fun mainFiles(): List<File> = kotlinFiles("src/main/kotlin")

    // --- Rules (pure) -------------------------------------------------------------------------

    private fun urlViolations(fileName: String, raw: String): List<String> {
        val loopbackAllowed = isPortTest(fileName)
        return URL_HOST.findAll(raw).map { it.groupValues[1] }.filter { host ->
            host != "example.test" && !(loopbackAllowed && host in LOOPBACK_HOSTS)
        }.toList()
    }

    private fun socketViolations(fileName: String, raw: String): List<String> =
        if (isPortTest(fileName)) emptyList() else names(SOCKET_RULES, codeView(raw))

    private fun mainLogViolations(raw: String): List<String> = names(LOG_RULES, codeView(raw))

    private fun testLogViolations(raw: String): List<String> = names(TEST_LOG_RULES, codeView(raw))

    private fun mainFileWriteViolations(raw: String): List<String> = names(MAIN_FILE_RULES, codeView(raw))

    private fun testFileWriteViolations(raw: String): List<String> = names(TEST_FILE_RULES, codeView(raw))

    private fun realHostViolations(raw: String): List<String> {
        val found = mutableListOf<String>()
        if ("caleidoscopio" in raw.lowercase()) found += "caleidoscopio"
        URL_HOST.findAll(raw).map { it.groupValues[1] }.filter { it != "example.test" }.forEach { found += it }
        return found
    }

    private fun tlsViolations(raw: String): List<String> {
        val code = codeView(raw)
        val found = names(TLS_RULES, code).toMutableList()
        val withoutImports = code.lines().filterNot { it.trimStart().startsWith("import ") }.joinToString("\n")
        if (COOKIEJAR_NOT_NO_COOKIES.containsMatchIn(withoutImports)) found += "CookieJar"
        if (CACHE_NOT_NULL.containsMatchIn(code)) found += ".cache("
        return found
    }

    private fun mainCleartextViolations(fileName: String, raw: String): List<String> {
        val code = codeView(raw)
        val mentions = names(CLEARTEXT_RULES, code)
        if (fileName != PORT_FILE) return mentions
        // In the port itself the loopback door must be declared `internal`, on the same line.
        return code.lines().map { it.trim() }.filter { DOOR_DECLARATION.containsMatchIn(it) && !INTERNAL.containsMatchIn(it) }
    }

    /** The loopback door is for the port tests only: no other test may even name it. */
    private fun testDoorViolations(fileName: String, raw: String): List<String> =
        if (isPortTest(fileName)) emptyList() else names(DOOR_ONLY, codeView(raw))

    private fun exceptionTextViolations(fileName: String, raw: String): List<String> {
        if (!TRANSPORT_FILE.matches(fileName)) return emptyList()
        val code = codeView(raw)
        val found = mutableListOf<String>()
        if (EXCEPTION_TEXT.containsMatchIn(code)) found += "message"
        if (fileName != CLASSIFICATION_FILE && EXCEPTION_CAUSE.containsMatchIn(code)) found += "cause"
        if (TO_STRING_CALL.containsMatchIn(code)) found += "toString"
        // Templates are literal content, so this one reads the raw text (heuristic on the usual names).
        if (EXCEPTION_TEMPLATE.containsMatchIn(raw)) found += "template"
        return found
    }

    /** `catch (x: Throwable)` or of any `...Error` type: a catch-all would swallow `OutOfMemoryError` and friends. */
    private fun broadCatchViolations(raw: String): List<String> =
        BROAD_CATCH.findAll(codeView(raw)).map { it.value.replace(Regex("""\s+"""), " ") }.toList()

    /**
     * `runCatching` (it catches `Throwable`, cancellation and `Error` included) and `catch (x: Exception)` (it
     * swallows `CancellationException` and `InterruptedException` unless rethrown first) are allowed only in
     * `DataCall.kt`, the one place that maps exceptions and rethrows those two before the `Exception` clause.
     */
    private fun looseCatchViolations(fileName: String, raw: String): List<String> {
        if (fileName == DATA_CALL_FILE) return emptyList()
        val code = codeView(raw)
        val found = mutableListOf<String>()
        if (RUN_CATCHING.containsMatchIn(code)) found += "runCatching"
        if (CATCH_EXCEPTION.containsMatchIn(code)) found += "catch Exception"
        return found
    }

    /**
     * The PIN is an argument and nothing else. In the CODE of a main file (see [codeView]: comments and string
     * contents are blanked, `$name` templates keep the name) every identifier that has the word PIN among its words
     * (`pin`, `PIN`, `pinCode`, `newPin`, `user_pin`, `PIN_LENGTH`: split at camel-case humps and underscores, so
     * `pinned`, `spinner` and `mapping` are NOT PIN names) is reported, except in these places:
     * - the NAME of a function or a class (it is followed by `(`: `fun requestPin(...)`, `.requestPin(...)`);
     * - the LAST parameter of a function or of a lambda, declared as `String`: `fun x(a: A, pin: String)`,
     *   `{ pin: String -> ... }`; the list can span several lines and have a trailing comma;
     * - the LAST argument, passed bare (no `.trim()`, no copy), of a call to `login`, `shortLogin` or `requestPin`
     *   (with or without a receiver): the hand-over to `LoginApi` or to the repository; also on several lines.
     * Anything else (a field, a local copy, `"$pin"`, a `toString`, a `throw`, `pin.trim()`, `pin = x`) is reported.
     * Each entry is the line with the offending name, trimmed. It is a net for honest mistakes (a hand-over to any
     * `.login(...)` passes): the real defences are the field guard and the state walker of `AuthRepositoryTest`.
     */
    private fun pinUsageViolations(raw: String): List<String> {
        val code = codeView(raw)
        return pinNameOccurrences(code).filter { !isAllowedPinUse(code, it) }.map { lineOf(code, it.first) }
    }

    /** The PIN names in [code] that are values (not followed by `(`). */
    private fun pinNameOccurrences(code: String): List<IntRange> =
        IDENTIFIER.findAll(code).filter { isPinName(it.value) && code.getOrNull(skipSpaces(code, it.range.last + 1, 1)) != '(' }
            .map { it.range }.toList()

    private fun isPinName(identifier: String): Boolean = identifier.split(PIN_NAME_SPLIT).any { it.equals("pin", ignoreCase = true) }

    private fun skipSpaces(code: String, from: Int, step: Int): Int {
        var i = from
        while (i in code.indices && code[i].isWhitespace()) i += step
        return i
    }

    private fun lineOf(code: String, index: Int): String {
        val start = code.lastIndexOf('\n', index) + 1
        val end = code.indexOf('\n', index).let { if (it < 0) code.length else it }
        return code.substring(start, end).trim()
    }

    private fun isAllowedPinUse(code: String, name: IntRange): Boolean {
        val before = code.getOrNull(skipSpaces(code, name.first - 1, -1))
        val afterIndex = skipSpaces(code, name.last + 1, 1)
        val rest = code.substring(minOf(afterIndex, code.length))
        // A last parameter: `pin: String` followed by `)` (a trailing comma is fine) or by `->` of a lambda.
        if (before in setOf('(', ',', '{') && PIN_LAST_PARAMETER.containsMatchIn(rest)) return true
        // A last argument of login / shortLogin / requestPin: bare, followed by `)` or `,)`.
        if (before in setOf('(', ',') && PIN_LAST_ARGUMENT.containsMatchIn(rest)) {
            val callee = calleeOfOpenCall(code, name.first)
            return callee in PIN_CALLEES
        }
        return false
    }

    /** The name of the function whose argument list contains [index]: the identifier before the unmatched `(` to the left. */
    private fun calleeOfOpenCall(code: String, index: Int): String? {
        var depth = 0
        var i = index - 1
        while (i >= 0) {
            when (code[i]) {
                ')' -> depth++
                '(' -> if (depth == 0) break else depth--
            }
            i--
        }
        if (i < 0) return null
        val end = skipSpaces(code, i - 1, -1)
        var start = end
        while (start >= 0 && (code[start].isLetterOrDigit() || code[start] == '_')) start--
        return if (end < 0 || start == end) null else code.substring(start + 1, end + 1)
    }

    /** `withTimeout` / `withTimeoutOrNull`: its `TimeoutCancellationException` would break the timeout of the caller of a `dataCall`. */
    private fun timeoutViolations(raw: String): List<String> = names(TIMEOUT_RULES, codeView(raw))

    /**
     * The five errors that carry a text written by the server (or by the tracker file) must be built with
     * `<text>.toDisplayText()` (trim, blank is `null`, cap of 500 characters) or with a literal `null`: a text that skips
     * it can be megabytes long. The declaration of the class is not a construction. Reads the code view (a mention in a
     * comment or in a string is not a construction); the argument is read up to its closing parenthesis.
     */
    private fun serverTextViolations(raw: String): List<String> {
        val code = codeView(raw)
        val found = mutableListOf<String>()
        for (match in SERVER_TEXT_ERROR.findAll(code)) {
            if (DECLARATION_BEFORE.containsMatchIn(code.substring(0, match.range.first))) continue
            val open = match.range.last
            var depth = 0
            var close = -1
            for (i in open until code.length) {
                if (code[i] == '(') depth++
                if (code[i] == ')' && --depth == 0) {
                    close = i
                    break
                }
            }
            val argument = (if (close < 0) code.substring(open + 1) else code.substring(open + 1, close)).trim().trimEnd(',').trim()
            if (argument != "null" && !argument.endsWith(".toDisplayText()")) {
                found += "${match.groupValues[1]}(${argument.replace(Regex("""\s+"""), " ")})"
            }
        }
        return found
    }

    /**
     * The files of the read repositories (Task 7) only READ: no login, no PIN request, no write of the server, no use of
     * the session other than `sessions.current()`, no use of the store. The names are looked for in the code view, as
     * whole words; the members `start`, `end`, `save`, `clear` and `invalidate` are reported as calls.
     */
    private fun readOnlyViolations(raw: String): List<String> {
        val code = codeView(raw)
        val found = names(READ_ONLY_RULES, code).toMutableList()
        SESSION_MEMBER.findAll(code).map { it.groupValues[1] }.filter { it != "current" }.forEach { found += "sessions.$it" }
        return found
    }

    /**
     * `SignedAccess` and `Signed` carry the credentials: they must be `internal` classes; every `...Repository` class of the
     * read files has an `internal constructor` (a public one would not even compile with an internal parameter, but the
     * guard says why: only `DataLayer` builds them).
     */
    private fun readSurfaceViolations(fileName: String, raw: String): List<String> {
        val code = codeView(raw)
        val found = mutableListOf<String>()
        for (name in INTERNAL_CLASSES[fileName].orEmpty()) {
            if (!Regex("""\binternal\s+class\s+$name\b""").containsMatchIn(code)) found += "$name is not an internal class"
        }
        for (match in REPOSITORY_CLASS.findAll(code)) {
            val name = match.groupValues[1]
            if (!Regex("""\bclass\s+$name\s+internal\s+constructor\s*\(""").containsMatchIn(code)) found += "$name has no internal constructor"
        }
        return found
    }

    /**
     * The doors to the writes (Task 8). In the CODE of the main sources: `ServerStateChange` and `BookingApi` only in
     * `BookingRepository.kt`, `registerDevice` only in `DeviceRepository.kt` (and `ServerStateChange` there too); the
     * names of the four write methods of the server and `LanguageApi` in none (the writes are reached only through
     * `BookingApi`/`NotificationsApi`, the language never). Each entry reads `file: token`.
     */
    private fun writeDoorViolations(fileName: String, raw: String): List<String> {
        val code = codeView(raw)
        return WRITE_DOORS.filter { (_, door) -> door.pattern.containsMatchIn(code) && fileName !in door.allowedIn }.map { "$fileName: ${it.key}" }
    }

    /**
     * Every `@ServerStateChange` function of [fileName] is block-bodied and its FIRST statement is the check of its switch:
     * `if (!config.<switch>) return DataResult.Failure(DataError.WritesDisabled)`, so that with the switch off nothing
     * (session, province, request) happens before it. `BookingRepository.kt` uses `bookingWritesEnabled`,
     * `DeviceRepository.kt` `deviceRegistrationEnabled`. Each entry says which function breaks the rule.
     */
    private fun switchFirstViolations(fileName: String, raw: String): List<String> {
        val code = codeView(raw)
        val expectedSwitch = WRITE_SWITCH[fileName] ?: return listOf("$fileName has no switch assigned")
        val found = mutableListOf<String>()
        for (annotation in Regex("""@ServerStateChange\b""").findAll(code)) {
            val tail = code.substring(annotation.range.last + 1)
            val match = GUARDED_WRITE.matchAt(tail, 0)
            val name = Regex("""\bfun\s+(\w+)""").find(tail)?.groupValues?.get(1) ?: "?"
            if (match == null || match.groupValues[2] != expectedSwitch) {
                found += "$fileName: $name does not start with the check of $expectedSwitch"
            }
        }
        return found
    }

    /** The result type of every public `suspend` method of [classes] that is not a `DataResult` (empty: all fine). */
    private fun suspendsNotReturningDataResult(classes: List<Class<*>>): List<String> = classes.flatMap { cls ->
        publicApiMethods(cls).filter { isSuspend(it) && rawClass(suspendResultType(it)) != DataResult::class.java }.map { "${cls.simpleName}.${it.name}" }
    }

    // --- Guards over the real sources -----------------------------------------------------------

    @Test
    fun test_sources_only_use_example_test_or_loopback_urls() {
        var found = 0
        for (file in testFiles()) {
            val text = file.readText()
            found += URL_HOST.findAll(text).count()
            assertEquals(emptyList(), urlViolations(file.name, text), "${file.name} uses a URL outside example.test")
        }
        // Not vacuous: a broken regex that matched nothing would pass the loop above.
        assertTrue(found > 0, "no URL found in the test sources")
    }

    @Test
    fun url_regex_self_test() {
        assertEquals("example.test", URL_HOST.find("""val u = "https://example.test/avis/x"""")?.groupValues?.get(1))
        assertEquals("other.invalid", URL_HOST.find("ht" + "tp://other.invalid/a")?.groupValues?.get(1))
        assertEquals("127.0.0.1", URL_HOST.find("ht" + "tp://127.0.0.1:8080/a")?.groupValues?.get(1))
        assertEquals("[::1]", URL_HOST.find("ht" + "tp://[::1]:8080/a")?.groupValues?.get(1))
        // The host is what follows the userInfo, so a test of the userInfo rule is not a violation.
        assertEquals("example.test", URL_HOST.find("ht" + "tps://user:pw@example.test/x")?.groupValues?.get(1))
        assertEquals("other.invalid", URL_HOST.find("ht" + "tps://user:pw@other.invalid/x")?.groupValues?.get(1))
        // Hosts that are not written out (bare scheme in prose, templates) have nothing to check.
        assertNull(URL_HOST.find("ht" + "tp:// in a sentence"))
        assertNull(URL_HOST.find("ht" + "tps://" + "\$h/x"))
        assertNull(URL_HOST.find("ht" + "tps://" + "\${host}/x"))
        assertEquals("127.0.0.1", URL_HOST.find("ht" + "tp://127.0.0.1:" + "\${server.port}/x")?.groupValues?.get(1))
        val loopback = "ht" + "tp://127.0.0.1:1/a"
        val ipv6 = "ht" + "tp://[::1]:1/a"
        val other = "ht" + "tp://other.invalid/a"
        // Loopback only in the port tests; never a real-looking host.
        assertEquals(emptyList(), urlViolations("OkHttpHttpPortTest.kt", loopback))
        assertEquals(emptyList(), urlViolations("OkHttpHttpPortConfigTest.kt", ipv6))
        assertEquals(listOf("127.0.0.1"), urlViolations("DonorRepositoryTest.kt", loopback))
        assertEquals(listOf("other.invalid"), urlViolations("OkHttpHttpPortTest.kt", other))
        assertEquals(emptyList(), urlViolations("DonorRepositoryTest.kt", "ht" + "tps://example.test/avis"))
        // URLs are read in comments too: a real host in a KDoc is still a real host.
        assertEquals(listOf("other.invalid"), urlViolations("X.kt", "/** see $other */"))
    }

    @Test
    fun only_the_port_tests_open_sockets() {
        for (file in testFiles()) {
            assertEquals(emptyList(), socketViolations(file.name, file.readText()), "${file.name} touches sockets or OkHttp")
        }
    }

    @Test
    fun socket_guard_self_test() {
        for (name in SOCKET_RULES.keys) {
            assertEquals(listOf(name), socketViolations("AuthRepositoryTest.kt", "val x = $name\n").filter { it == name })
            assertEquals(emptyList(), socketViolations("OkHttpHttpPortTest.kt", "val x = $name\n"))
            // A comment or a string that merely mentions it is not a use.
            assertEquals(emptyList(), socketViolations("AuthRepositoryTest.kt", "// $name\n/** $name */ val s = \"$name\""))
        }
        assertEquals(emptyList(), socketViolations("AuthRepositoryTest.kt", "val server = FakeHttp()"))
        assertTrue(isPortTest("OkHttpHttpPortClassificationTest.kt"))
        assertFalse(isPortTest("OkHttpHttpPort.kt"))
        assertFalse(isPortTest("MyOkHttpHttpPortTest.kt"))
    }

    @Test
    fun main_sources_never_print_or_log() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), mainLogViolations(file.readText()), "${file.name} prints or logs")
        }
        for (file in testFiles()) {
            assertEquals(emptyList(), testLogViolations(file.readText()), "${file.name} prints")
        }
    }

    @Test
    fun print_regex_self_test() {
        assertTrue(PRINT_CALL.containsMatchIn("print(\"x\")"))
        assertTrue(PRINT_CALL.containsMatchIn("println(value)"))
        assertFalse(PRINT_CALL.containsMatchIn("fingerprint(value)"))
        assertFalse(PRINT_CALL.containsMatchIn("e.printStackTrace()"))
        for (name in LOG_RULES.keys) {
            assertEquals(listOf(name), mainLogViolations("val a = $name\n"), name)
            assertEquals(emptyList(), mainLogViolations("/** $name */ // $name\nval a = \"$name\""), name)
        }
        assertEquals(listOf("print("), mainLogViolations("println(1)"))
        assertEquals(emptyList(), mainLogViolations("/** println(1) */ val s = \"println(1)\""))
        assertEquals(emptyList(), mainLogViolations("val message = \"ok\""))
        // The tests: print, println, System.out/err and printStackTrace.
        for (name in TEST_LOG_RULES.keys) {
            assertEquals(listOf(name), testLogViolations("val a = $name\n"), name)
            assertEquals(emptyList(), testLogViolations("// $name\n"), name)
        }
        assertEquals(emptyList(), testLogViolations("val fingerprint = 1"))
    }

    @Test
    fun main_sources_do_not_write_files() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), mainFileWriteViolations(file.readText()), "${file.name} touches the file system")
        }
        for (file in testFiles()) {
            assertEquals(emptyList(), testFileWriteViolations(file.readText()), "${file.name} writes files")
        }
    }

    @Test
    fun file_write_guard_self_test() {
        for (name in MAIN_FILE_RULES.keys) {
            assertEquals(listOf(name), mainFileWriteViolations("val a = $name\n"), name)
            assertEquals(emptyList(), mainFileWriteViolations("/** $name */ val s = \"$name\""), name)
        }
        for (name in TEST_FILE_RULES.keys) {
            assertEquals(listOf(name), testFileWriteViolations("val a = $name\n"), name)
            assertEquals(emptyList(), testFileWriteViolations("// $name\n"), name)
        }
        // Whole words: an exception type is not the file API.
        assertEquals(emptyList(), mainFileWriteViolations("catch (e: java.io.FileNotFoundException) {}"))
        assertEquals(listOf("java.io.File"), mainFileWriteViolations("import java.io.File"))
        assertEquals(listOf("java.io.*"), mainFileWriteViolations("import java.io.*"))
        assertEquals(listOf("Files.write"), testFileWriteViolations("Files.writeString(p, s)"))
        assertEquals(emptyList(), mainFileWriteViolations("val profile = 1"))
        assertEquals(emptyList(), testFileWriteViolations("val profile = 1"))
    }

    @Test
    fun main_sources_hold_no_real_province_host() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), realHostViolations(file.readText()), "${file.name} holds a real host")
        }
    }

    @Test
    fun real_host_guard_self_test() {
        assertEquals(listOf("caleidoscopio"), realHostViolations("see Caleidoscopio srl"))
        assertEquals(listOf("host.invalid"), realHostViolations("ht" + "tps://host.invalid/avis"))
        assertEquals(emptyList(), realHostViolations("KDoc: ht" + "tps://example.test/avis"))
        assertEquals(emptyList(), realHostViolations("KDoc: HTTPS only, no ht" + "tp:// at all"))
    }

    @Test
    fun main_sources_do_not_weaken_tls_or_add_state() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), tlsViolations(file.readText()), "${file.name} weakens TLS or adds state")
        }
    }

    @Test
    fun tls_guard_self_test() {
        for (name in TLS_RULES.keys) {
            assertEquals(listOf(name), tlsViolations("val a = $name\n"), name)
            assertEquals(emptyList(), tlsViolations("/** $name */ // $name\nval s = \"$name\""), name)
        }
        // Case-insensitive families.
        assertEquals(listOf("TrustManager"), tlsViolations("val a = x509trustmanager"))
        assertEquals(listOf("authenticator"), tlsViolations("builder.proxyAuthenticator(a)"))
        assertEquals(listOf("sslSocketFactory"), tlsViolations("val f: SSLSocketFactory"))
        // CookieJar: the usage matters, not the import and not the prose.
        assertEquals(emptyList(), tlsViolations(".cookieJar(CookieJar.NO_COOKIES)"))
        assertEquals(emptyList(), tlsViolations("import okhttp3.CookieJar\nval j = CookieJar.NO_COOKIES"))
        assertEquals(emptyList(), tlsViolations("/** No CookieJar, never. */"))
        assertEquals(listOf("CookieJar"), tlsViolations(".cookieJar(CookieJar())"))
        assertEquals(listOf("CookieJar"), tlsViolations("import okhttp3.CookieJar\nval j: CookieJar = mine"))
        // Cache: whole word only; `.cache(` only with null.
        assertEquals(listOf("Cache("), tlsViolations("val c = okhttp3.Cache(dir, 1L)"))
        assertEquals(emptyList(), tlsViolations("fun clearCache() {}\nval t = TrackerCache(1)"))
        assertEquals(emptyList(), tlsViolations(".cache(null)"))
        assertEquals(listOf(".cache("), tlsViolations(".cache(diskCache)"))
        assertEquals(emptyList(), tlsViolations("val fingerprint = 1"))
    }

    @Test
    fun cleartext_door_is_confined() {
        // Not vacuous: the port file must exist and must really declare the loopback door.
        val port = mainFiles().singleOrNull { it.name == PORT_FILE }
        assertTrue(port != null, "$PORT_FILE is missing: the cleartext guard would check nothing")
        assertTrue(DOOR_DECLARATION.containsMatchIn(codeView(port.readText())), "$PORT_FILE declares no loopback door")
        for (file in mainFiles()) {
            assertEquals(emptyList(), mainCleartextViolations(file.name, file.readText()), "${file.name} breaks the cleartext rule")
        }
        for (file in testFiles()) {
            assertEquals(emptyList(), testDoorViolations(file.name, file.readText()), "${file.name} uses the loopback door")
        }
    }

    @Test
    fun cleartext_guard_self_test() {
        assertEquals(listOf("CLEARTEXT"), mainCleartextViolations("Other.kt", "ConnectionSpec.CLEARTEXT"))
        assertEquals(listOf("createForLoopbackTests"), mainCleartextViolations("Other.kt", "x.createForLoopbackTests()"))
        assertEquals(emptyList(), mainCleartextViolations("Other.kt", "/** CLEARTEXT and createForLoopbackTests are internal. */"))
        assertEquals(emptyList(), mainCleartextViolations(PORT_FILE, "internal fun createForLoopbackTests(): OkHttpHttpPort"))
        assertEquals(emptyList(), mainCleartextViolations(PORT_FILE, "    @JvmStatic internal fun createForLoopbackTests(): X"))
        assertEquals(
            listOf("fun createForLoopbackTests(): X"),
            mainCleartextViolations(PORT_FILE, "fun createForLoopbackTests(): X"),
        )
        assertEquals(
            listOf("public fun createForLoopbackTests(): X"),
            mainCleartextViolations(PORT_FILE, "public fun createForLoopbackTests(): X"),
        )
        assertEquals(emptyList(), mainCleartextViolations(PORT_FILE, "val spec = ConnectionSpec.CLEARTEXT"))
        // Tests: only the port tests may use the door.
        assertEquals(emptyList(), testDoorViolations("OkHttpHttpPortTest.kt", "OkHttpHttpPort.createForLoopbackTests()"))
        assertEquals(
            listOf("createForLoopbackTests"),
            testDoorViolations("DonorRepositoryTest.kt", "OkHttpHttpPort.createForLoopbackTests()"),
        )
        assertEquals(emptyList(), testDoorViolations("DonorRepositoryTest.kt", "// createForLoopbackTests is for port tests"))
    }

    @Test
    fun port_never_reads_exception_text() {
        // Not vacuous: the three transport files must exist, or the guard would check nothing.
        val names = mainFiles().map { it.name }.toSet()
        for (required in listOf(PORT_FILE, CLASSIFICATION_FILE, FAILURE_FILE)) {
            assertTrue(required in names, "$required is missing: the exception text guard would check nothing")
        }
        for (file in mainFiles().filter { TRANSPORT_FILE.matches(it.name) }) {
            assertEquals(emptyList(), exceptionTextViolations(file.name, file.readText()), "${file.name} reads exception text")
        }
    }

    @Test
    fun exception_text_guard_self_test() {
        assertEquals(listOf("message"), exceptionTextViolations(PORT_FILE, "e.message"))
        assertEquals(listOf("message"), exceptionTextViolations(PORT_FILE, "e.localizedMessage"))
        assertEquals(listOf("message"), exceptionTextViolations(PORT_FILE, "e.getMessage()"))
        assertEquals(listOf("cause"), exceptionTextViolations(PORT_FILE, "e.cause"))
        assertEquals(listOf("cause"), exceptionTextViolations("TransportFailure.kt", "e.getCause()"))
        assertEquals(listOf("toString"), exceptionTextViolations(PORT_FILE, "val s = e.toString()"))
        assertEquals(listOf("template"), exceptionTextViolations(PORT_FILE, "val s = \"failed: \$e\""))
        assertEquals(listOf("template"), exceptionTextViolations(PORT_FILE, "val s = \"failed: \${e}\""))
        assertEquals(emptyList(), exceptionTextViolations(PORT_FILE, "val s = \"\${e.javaClass.name}\""))
        assertEquals(emptyList(), exceptionTextViolations(PORT_FILE, "val s = \"\$errors\""))
        // A declaration of toString is not a call.
        assertEquals(emptyList(), exceptionTextViolations("TransportFailure.kt", "override fun toString() = \"x\""))
        // Prose in KDoc is fine, code is not.
        assertEquals(emptyList(), exceptionTextViolations(PORT_FILE, "/** Never reads e.message or e.cause. */"))
        // Only the classification file may walk the cause chain, and even there never read text.
        assertEquals(emptyList(), exceptionTextViolations(CLASSIFICATION_FILE, "generateSequence(e) { it.cause }"))
        assertEquals(listOf("message"), exceptionTextViolations(CLASSIFICATION_FILE, "it.cause?.message"))
        assertEquals(emptyList(), exceptionTextViolations(PORT_FILE, "TransportException(null, \"fixed\")"))
        // The rule applies to every OkHttp*/Transport* file, whatever the rest of its name is.
        assertEquals(listOf("message"), exceptionTextViolations("TransportClassifier.kt", "e.message"))
        assertEquals(listOf("message"), exceptionTextViolations("OkHttpErrors.kt", "e.message"))
        assertEquals(emptyList(), exceptionTextViolations("DataCall.kt", "e.message"))
    }

    @Test
    fun main_sources_never_catch_throwable() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), broadCatchViolations(file.readText()), "${file.name} catches Throwable or an Error")
        }
        // Not vacuous: DataCall.kt is the one place that catches `Exception`, and it must exist.
        val dataCall = mainFiles().singleOrNull { it.name == "DataCall.kt" }
        assertTrue(dataCall != null, "DataCall.kt is missing: the catch guard would not see the mapper")
        assertTrue(Regex("""\bcatch\s*\(""").containsMatchIn(codeView(dataCall.readText())), "DataCall.kt catches nothing")
    }

    @Test
    fun only_DataCall_catches_Exception_or_uses_runCatching() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), looseCatchViolations(file.name, file.readText()), "${file.name} catches Exception or uses runCatching")
        }
    }

    @Test
    fun loose_catch_guard_self_test() {
        assertEquals(listOf("runCatching"), looseCatchViolations("DonorRepository.kt", "val d = runCatching { parse() }.getOrNull()"))
        assertEquals(listOf("runCatching"), looseCatchViolations("DonorRepository.kt", "kotlin.runCatching { x }"))
        assertEquals(listOf("runCatching"), looseCatchViolations("DonorRepository.kt", "x.runCatching { y }"))
        assertEquals(listOf("catch Exception"), looseCatchViolations("AuthRepository.kt", "try { x() } catch (e: Exception) { }"))
        assertEquals(listOf("catch Exception"), looseCatchViolations("AuthRepository.kt", "catch (_: Exception) {}"))
        assertEquals(listOf("catch Exception"), looseCatchViolations("AuthRepository.kt", "catch (e: kotlin.Exception) {}"))
        assertEquals(listOf("catch Exception"), looseCatchViolations("AuthRepository.kt", "catch (e: java.lang.Exception) {}"))
        assertEquals(listOf("runCatching", "catch Exception"), looseCatchViolations("X.kt", "runCatching { }\ncatch (e: Exception) {}"))
        // The mapper is the one allowed place.
        assertEquals(emptyList(), looseCatchViolations("DataCall.kt", "runCatching { }\ncatch (e: Exception) {}"))
        // Specific exceptions, `finally`, and prose are fine.
        assertEquals(emptyList(), looseCatchViolations("X.kt", "catch (e: IllegalArgumentException) {}"))
        assertEquals(emptyList(), looseCatchViolations("X.kt", "catch (e: RuntimeException) {}"))
        assertEquals(emptyList(), looseCatchViolations("X.kt", "catch (e: ProtocolException) {}"))
        assertEquals(emptyList(), looseCatchViolations("X.kt", "catch (e: IOException) {}"))
        assertEquals(emptyList(), looseCatchViolations("X.kt", "catch (e: CancellationException) { throw e }"))
        assertEquals(emptyList(), looseCatchViolations("X.kt", "// runCatching and catch (e: Exception)\n/** catch (e: Exception) */ val s = \"runCatching\""))
        assertEquals(emptyList(), looseCatchViolations("X.kt", "val runCatchingCount = 1"))
    }

    @Test
    fun the_PIN_is_only_an_argument_in_the_main_sources() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), pinUsageViolations(file.readText()), "${file.name} uses a PIN name for something else than an argument")
        }
        // Not vacuous: the repository that takes the PIN exists and uses it in the two allowed ways.
        val auth = mainFiles().singleOrNull { it.name == "AuthRepository.kt" }
        assertTrue(auth != null, "AuthRepository.kt is missing: the PIN guard would not see it")
        assertEquals(4, pinNameOccurrences(codeView(auth.readText())).size, "two declarations and two hand-overs")
    }

    @Test
    fun pin_guard_self_test() {
        val allowed = listOf(
            "suspend fun shortLogin(province: SelectedProvince, contact: Contact, pin: String): DataResult<Unit> =",
            "    fun login(person: P, pin: String) {",
            "fun login(person: P, pin: String): DataResult<Unit> = exclusive {",
            "val r = LoginApi(clients.clientFor(root)).shortLogin(contact, pin)",
            "val r = LoginApi(c).login(person, contact, pin)",
            "auth.login(province, person.copy(), contact, pin)",
            "login(province, person, contact, pin)",
            "// the pin goes to LoginApi\n/** the [pin] */ val s = \"pin\"",
            "val pinned = 1\nval spinner = 2\nval mapping = 3\nval shipping = 4",
            // The name of a function with the word in it is a name, not a value.
            "suspend fun requestPin(province: P, person: Q, contact: C): R =\n    api.requestPin(person, contact)",
            // Several lines, trailing comma, lambda.
            "suspend fun login(\n    province: SelectedProvince,\n    person: PersonalData,\n    pin: String,\n): DataResult<Unit> = x()",
            "val r = LoginApi(c).login(\n    person,\n    contact,\n    pin,\n)",
            "val r = LoginApi(c)\n    .shortLogin(contact, pin)",
            "val h: suspend (String) -> Unit = { pin: String -> api.login(person, contact, pin) }",
            "api.login(person.copy(first = a(b)), c(d, e), pin)",
        )
        for (code in allowed) assertEquals(emptyList(), pinUsageViolations(code), "must be allowed: $code")
        val forbidden = listOf(
            "val saved = pin",
            "private var pin: String? = null",
            "class A(private val pin: String)",
            "val text = \"\" + \"x \$pin\"",
            "throw IllegalStateException(\"bad \${pin}\")",
            "override fun toString() = pin",
            "keep(pin)",
            "api.other(contact, pin)",
            "fun f(pin: String, x: Int)",
            "fun f(pin: String) = keep(pin)",
            "val r = LoginApi(c).login(person, contact, pin).also { keep(pin) }",
            "fun f(pin: String) { logged = pin }",
            "api.login(person, contact, pin.trim())",
            "api.login(person, contact, pin = x)",
            "val c = pin.toCharArray()",
            "api.login(pin, contact, other)",
            // Other spellings of the name.
            "val newPin: String? = null",
            "var pinCode = \"\"",
            "fun f(pinCode: String) { stash = pinCode }",
            "val PIN = x",
            "val userPIN = x",
            "const val PIN_LENGTH = 4\nval n = PIN_LENGTH",
            "fun f(user_pin: String?) { }",
            "fun f(pin: Int)",
            // Several lines: the wrong callee, and a copy.
            "other.keep(\n    person,\n    pin,\n)",
            "val r = LoginApi(c).login(\n    person,\n    pin.trim(),\n)",
        )
        for (code in forbidden) assertTrue(pinUsageViolations(code).isNotEmpty(), "must be reported: $code")
        // One report per offending occurrence (and the line is quoted).
        assertEquals(listOf("val saved = pin"), pinUsageViolations("val a = 1\nval saved = pin\nval b = 2"))
        assertEquals(2, pinUsageViolations("val a = pin\nval b = pin").size)
    }

    @Test
    fun main_sources_never_use_withTimeout() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), timeoutViolations(file.readText()), "${file.name} uses withTimeout")
        }
    }

    @Test
    fun timeout_guard_self_test() {
        assertEquals(listOf("withTimeout"), timeoutViolations("withTimeout(10) { dataCall { x() } }"))
        assertEquals(listOf("withTimeoutOrNull"), timeoutViolations("val r = kotlinx.coroutines.withTimeoutOrNull(10) { x() }"))
        assertEquals(emptyList(), timeoutViolations("// withTimeout(10)\n/** `withTimeout` */ val s = \"withTimeout\""))
        assertEquals(emptyList(), timeoutViolations("val withTimeoutMillis = 1"))
    }

    @Test
    fun every_text_of_the_server_goes_through_toDisplayText() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), serverTextViolations(file.readText()), "${file.name} builds an error with a text that skipped toDisplayText()")
        }
        // Not vacuous: the guard sees the five constructions that exist today (3 in DataCall.kt, 2 in ProvinceRepository.kt)...
        val seen = mainFiles().sumOf { SERVER_TEXT_ERROR.findAll(codeView(it.readText())).count() }
        assertTrue(seen >= 8, "the guard sees only $seen constructions of an error with a text")
        // ...and there is ONE definition of the function (no second, weaker copy).
        val definitions = mainFiles().count { Regex("""fun\s+String\?\.toDisplayText\(""").containsMatchIn(codeView(it.readText())) }
        assertEquals(1, definitions, "toDisplayText must be defined once")
            }

    @Test
    fun server_text_guard_self_test() {
        assertEquals(listOf("ServerMessage(message)"), serverTextViolations("is X -> DataError.ServerMessage(message)"))
        assertEquals(listOf("LoginRejected(message)"), serverTextViolations("if (a) DataError.LoginRejected(message) else DataError.SessionExpired(message.toDisplayText())"))
        assertEquals(listOf("SessionExpired(e.message)"), serverTextViolations("DataError.SessionExpired(e.message)"))
        assertEquals(listOf("ServiceOutage(info.trackerMessage)"), serverTextViolations("DataResult.Failure(DataError.ServiceOutage(info.trackerMessage))"))
        assertEquals(listOf("AppBlocked(a + b)"), serverTextViolations("AppBlocked(a + b)"))
        assertEquals(listOf("ServerMessage(m.trim())"), serverTextViolations("ServerMessage(m.trim())"))
        assertEquals(listOf("ServerMessage(foo(bar.toDisplayText()))"), serverTextViolations("ServerMessage(foo(bar.toDisplayText()))"))
        assertEquals(listOf("ServerMessage(m)"), serverTextViolations("ServerMessage(\n    m,\n)"))
        // Through the function, or no text at all.
        assertEquals(emptyList(), serverTextViolations("DataError.ServerMessage(message.toDisplayText())"))
        assertEquals(emptyList(), serverTextViolations("DataError.ServiceOutage(info.trackerMessage.toDisplayText())"))
        assertEquals(emptyList(), serverTextViolations("ServerMessage(foo(bar).toDisplayText())"))
        assertEquals(emptyList(), serverTextViolations("ServerMessage(\n    message\n        .toDisplayText(),\n)"))
        assertEquals(emptyList(), serverTextViolations("DataError.AppBlocked(null)"))
        // The declarations, comments, strings and look-alike names are not constructions.
        assertEquals(emptyList(), serverTextViolations("data class ServerMessage(val text: String?) : DataError {"))
        assertEquals(emptyList(), serverTextViolations("    data class SessionExpired(val serverMessage: String?) : DataError"))
        assertEquals(emptyList(), serverTextViolations("// ServerMessage(message)\n/** LoginRejected(message) */ val s = \"AppBlocked(x)\""))
        assertEquals(emptyList(), serverTextViolations("fun isServerMessage(x: Any) = x is DataError.ServerMessage"))
    }

    @Test
    fun catch_guard_self_test() {
        assertEquals(listOf("catch (e: Throwable"), broadCatchViolations("try { x() } catch (e: Throwable) { }"))
        assertEquals(listOf("catch (t:Throwable"), broadCatchViolations("try { x() } catch (t:Throwable) { }"))
        assertEquals(listOf("catch (_: Throwable"), broadCatchViolations("catch (_: Throwable) {}"))
        assertEquals(listOf("catch ( e : Throwable"), broadCatchViolations("catch ( e : Throwable ) {}"))
        assertEquals(listOf("catch (e: kotlin.Throwable"), broadCatchViolations("catch (e: kotlin.Throwable) {}"))
        assertEquals(listOf("catch (e: java.lang.Throwable"), broadCatchViolations("catch (e: java.lang.Throwable) {}"))
        assertEquals(listOf("catch (e: Error"), broadCatchViolations("catch (e: Error) {}"))
        assertEquals(listOf("catch (e: OutOfMemoryError"), broadCatchViolations("catch (e: OutOfMemoryError) {}"))
        assertEquals(listOf("catch (e: StackOverflowError"), broadCatchViolations("catch (e: StackOverflowError) {}"))
        assertEquals(listOf("catch (e: Throwable"), broadCatchViolations("catch (e: Throwable) {}\ncatch (e: Exception) {}"))
        // What is fine: Exception and the specific ones, and any mention in a comment or a string.
        assertEquals(emptyList(), broadCatchViolations("catch (e: Exception) {}"))
        assertEquals(emptyList(), broadCatchViolations("catch (e: CancellationException) {}"))
        assertEquals(emptyList(), broadCatchViolations("catch (_: IllegalArgumentException) {}"))
        assertEquals(emptyList(), broadCatchViolations("catch (io: IOException) {}"))
        assertEquals(emptyList(), broadCatchViolations("// catch (e: Throwable) {}\n/** catch (e: Error) {} */ val s = \"catch (e: Throwable)\""))
        assertEquals(emptyList(), broadCatchViolations("fun throwable(e: Throwable) {}"))
    }

    // --- The read repositories (Task 7) ---------------------------------------------------------

    @Test
    fun read_repositories_only_read_and_never_touch_the_session() {
        for (name in READ_FILES) {
            val file = mainFiles().singleOrNull { it.name == name }
            assertTrue(file != null, "$name is missing: the read-only guard would not see it")
            assertEquals(emptyList(), readOnlyViolations(file.readText()), "$name does more than read")
        }
        // Not vacuous: the door does read the session, and with the one allowed member.
        val door = mainFiles().single { it.name == SIGNED_FILE }
        assertTrue(Regex("""\bsessions\.current\(""").containsMatchIn(codeView(door.readText())), "SignedAccess does not read the session")
    }

    @Test
    fun read_only_guard_self_test() {
        val forbidden = listOf(
            "LoginApi(client).shortLogin(c, p)" to listOf("LoginApi", "shortLogin"),
            "api.login(a, b, c)" to listOf("login"),
            "api.requestPin(a, b)" to listOf("requestPin"),
            "dataCall(loginAttempt = true) { x() }" to listOf("loginAttempt"),
            "val a: AuthRepository" to listOf("AuthRepository"),
            "val s: SessionStore" to listOf("SessionStore"),
            "InMemorySessionStore()" to listOf("InMemorySessionStore"),
            "sessions.start(session)" to listOf("session write", "sessions.start"),
            "sessions.end()" to listOf("session write", "sessions.end"),
            "store.save(s)" to listOf("session write"),
            "store.clear()" to listOf("session write"),
            "provinces.invalidate()" to listOf("session write"),
            "api.registerDevice(c, d)" to listOf("registerDevice"),
            "@OptIn(ServerStateChange::class) fun f() {}" to listOf("ServerStateChange"),
            "BookingApi(client)" to listOf("BookingApi"),
            "ChoicesApi(client)" to listOf("ChoicesApi"),
            "post(\"SetDeviceID\")" to emptyList(),
            "val m = SetDeviceID" to listOf("SetDeviceID"),
            "val m = PrenotaOrario" to listOf("PrenotaOrario"),
            "val m = CancellaPrenotazione" to listOf("CancellaPrenotazione"),
            "LanguageApi(client)" to listOf("LanguageApi"),
        )
        for ((code, expected) in forbidden) assertEquals(expected, readOnlyViolations(code), code)
        // What a read repository does is fine; prose, strings and look-alikes are not uses.
        assertEquals(emptyList(), readOnlyViolations("val s = sessions.current()\nval c = provinces.config(p)\nval cl = clients.clientFor(r)"))
        assertEquals(emptyList(), readOnlyViolations("// sessions.start(x) and api.login(a)\n/** LoginApi, SessionStore */ val s = \"api.login(a)\""))
        assertEquals(emptyList(), readOnlyViolations("val loginCount = 1\nval relogin = 2\nval startDate = 3\nval endpoint = 4"))
    }

    @Test
    fun read_surface_is_internal() {
        for (name in READ_FILES) {
            val file = mainFiles().single { it.name == name }
            assertEquals(emptyList(), readSurfaceViolations(name, file.readText()), "$name exposes what must stay internal")
        }
        // Not vacuous: the seven repositories exist and are what the guard looks for.
        val repositories = READ_FILES.filter { it != SIGNED_FILE }
            .flatMap { name -> REPOSITORY_CLASS.findAll(codeView(mainFiles().single { it.name == name }.readText())).map { it.groupValues[1] } }
        assertEquals(listOf("DonorRepository", "AppointmentRepository", "DonationRepository", "ExamRepository", "MembershipRepository", "FormRepository", "NotificationRepository"), repositories)
    }

    @Test
    fun read_surface_guard_self_test() {
        assertEquals(emptyList(), readSurfaceViolations("SignedAccess.kt", "internal class Signed(val a: A)\ninternal class SignedAccess(\n val b: B,\n)"))
        assertEquals(listOf("SignedAccess is not an internal class"), readSurfaceViolations("SignedAccess.kt", "internal class Signed(val a: A)\nclass SignedAccess(val b: B)"))
        assertEquals(listOf("Signed is not an internal class"), readSurfaceViolations("SignedAccess.kt", "class Signed(val a: A)\ninternal class SignedAccess(val b: B)"))
        assertEquals(listOf("SignedAccess is not an internal class"), readSurfaceViolations("SignedAccess.kt", "internal class Signed()\n// internal class SignedAccess\nclass SignedAccess()"))
        assertEquals(emptyList(), readSurfaceViolations("DonorRepository.kt", "class DonorRepository internal constructor(private val access: SignedAccess) {}"))
        assertEquals(
            emptyList(),
            readSurfaceViolations("AppointmentRepository.kt", "class AppointmentRepository internal constructor(\n    private val access: SignedAccess,\n) {}"),
        )
        assertEquals(listOf("DonorRepository has no internal constructor"), readSurfaceViolations("DonorRepository.kt", "class DonorRepository(private val access: SignedAccess) {}"))
        assertEquals(listOf("DonorRepository has no internal constructor"), readSurfaceViolations("DonorRepository.kt", "class DonorRepository constructor(access: A) {}"))
        assertEquals(listOf("DonorRepository has no internal constructor"), readSurfaceViolations("DonorRepository.kt", "class DonorRepository private constructor(access: A) {}"))
        assertEquals(emptyList(), readSurfaceViolations("DonorRepository.kt", "// class DonorRepository(a: A)\nclass Tesserino(val p: P)"))
    }

    // --- The writes and the root (Task 8) -------------------------------------------------------

    private val repositoryClasses: List<Class<*>> = listOf(
        BookingRepository::class.java,
        DeviceRepository::class.java,
        ChoiceRepository::class.java,
        DonorRepository::class.java,
        AppointmentRepository::class.java,
        DonationRepository::class.java,
        ExamRepository::class.java,
        MembershipRepository::class.java,
        FormRepository::class.java,
        NotificationRepository::class.java,
        AuthRepository::class.java,
        ProvinceRepository::class.java,
    )

    private class FakeRawRepository {
        @Suppress("unused")
        suspend fun good(): DataResult<Int> = DataResult.Success(1)

        @Suppress("unused")
        suspend fun bad(): String = "raw"

        @Suppress("unused")
        suspend fun alsoBad(): Unit = Unit
    }

    @Test
    fun repositories_use_dataCall_for_every_public_suspend_call() {
        // A `suspend fun` returns `Object` in Java: the real type is the argument of its last parameter (`suspendResultType`).
        assertEquals(emptyList(), suspendsNotReturningDataResult(repositoryClasses))
        // Not vacuous: every class of the list has at least one public suspend function, except the ones that have none by design.
        for (cls in repositoryClasses) {
            assertTrue(publicApiMethods(cls).any { isSuspend(it) }, "${cls.simpleName} has no suspend function: the guard would check nothing")
        }
    }

    @Test
    fun dataCall_result_guard_fails_on_a_fake_class() {
        assertEquals(
            listOf("FakeRawRepository.alsoBad", "FakeRawRepository.bad"),
            suspendsNotReturningDataResult(listOf(FakeRawRepository::class.java)).sorted(),
        )
    }

    @Test
    fun write_doors_are_confined_to_the_three_write_repositories() {
        for (file in mainFiles()) {
            assertEquals(emptyList(), writeDoorViolations(file.name, file.readText()), "${file.name} reaches a write or the language API")
        }
        // Not vacuous: the three repositories do hold the doors.
        for ((name, token) in listOf(BOOKING_FILE to "BookingApi", DEVICE_FILE to "registerDevice", BOOKING_FILE to "ServerStateChange", DEVICE_FILE to "ServerStateChange", CHOICE_FILE to "ChoicesApi", CHOICE_FILE to "ServerStateChange")) {
            val file = mainFiles().singleOrNull { it.name == name }
            assertTrue(file != null, "$name is missing: the door guard would check nothing")
            assertTrue(Regex("""\b$token\b""").containsMatchIn(codeView(file.readText())), "$name does not use $token")
        }
    }

    @Test
    fun write_door_guard_self_test() {
        assertEquals(listOf("DonorRepository.kt: BookingApi"), writeDoorViolations("DonorRepository.kt", "val api = BookingApi(client)"))
        assertEquals(listOf("DeviceRepository.kt: BookingApi"), writeDoorViolations("DeviceRepository.kt", "val api = BookingApi(client)"))
        assertEquals(emptyList(), writeDoorViolations(BOOKING_FILE, "val api = BookingApi(client)"))
        assertEquals(listOf("NotificationRepository.kt: registerDevice"), writeDoorViolations("NotificationRepository.kt", "api.registerDevice(c, d)"))
        assertEquals(emptyList(), writeDoorViolations(DEVICE_FILE, "api.registerDevice(c, d)"))
        assertEquals(listOf("AuthRepository.kt: ServerStateChange"), writeDoorViolations("AuthRepository.kt", "@OptIn(ServerStateChange::class) fun f() {}"))
        assertEquals(emptyList(), writeDoorViolations(BOOKING_FILE, "@ServerStateChange suspend fun book() {}"))
        assertEquals(emptyList(), writeDoorViolations(DEVICE_FILE, "@ServerStateChange suspend fun register() {}"))
        // The names of the server methods and the language API: nowhere, not even in the two write files.
        for (token in listOf("PrenotaOrario", "CancellaPrenotazione", "SetDeviceID", "SetLanguageDonatore", "LanguageApi")) {
            assertEquals(listOf("X.kt: $token"), writeDoorViolations("X.kt", "val a = $token"), token)
            assertEquals(listOf("$BOOKING_FILE: $token"), writeDoorViolations(BOOKING_FILE, "val a = $token"), token)
            assertEquals(listOf("$DEVICE_FILE: $token"), writeDoorViolations(DEVICE_FILE, "val a = $token"), token)
        }
        // Prose and strings are not uses; look-alikes are not either.
        assertEquals(emptyList(), writeDoorViolations("X.kt", "// BookingApi registerDevice ServerStateChange LanguageApi\n/** SetDeviceID */ val s = \"PrenotaOrario\""))
        assertEquals(emptyList(), writeDoorViolations("X.kt", "val BookingApiCount = 1\nval registerDeviceCount = 2"))
        assertEquals(emptyList(), writeDoorViolations("OkHttpHttpPort.kt", "continuation.invokeOnCancellation { newCall.cancel() }"))
    }

    @Test
    fun every_write_checks_its_switch_before_anything_else() {
        for (name in listOf(BOOKING_FILE, DEVICE_FILE, CHOICE_FILE)) {
            val file = mainFiles().singleOrNull { it.name == name }
            assertTrue(file != null, "$name is missing: the switch guard would check nothing")
            assertEquals(emptyList(), switchFirstViolations(name, file.readText()), "$name has a write that does not check its switch first")
        }
        // Not vacuous: the guard sees the six writes.
        val count = listOf(BOOKING_FILE, DEVICE_FILE, CHOICE_FILE).sumOf { name -> Regex("""@ServerStateChange\b""").findAll(codeView(mainFiles().single { it.name == name }.readText())).count() }
        assertEquals(6, count)
    }

    @Test
    fun switch_first_guard_self_test() {
        val head = "class R internal constructor(private val config: DataConfig) {\n"
        val good = "$head    @ServerStateChange\n    suspend fun book(a: A, b: B? = null): DataResult<X> {\n        if (!config.bookingWritesEnabled) return DataResult.Failure(DataError.WritesDisabled)\n        return go()\n    }\n}"
        assertEquals(emptyList(), switchFirstViolations(BOOKING_FILE, good))
        assertEquals(emptyList(), switchFirstViolations(BOOKING_FILE, good.replace("a: A,", "a: Pair<A, (B)>,")))
        // The wrong switch, the check after another statement, no check, an expression body, a negation lost.
        assertEquals(1, switchFirstViolations(DEVICE_FILE, good).size)
        assertEquals(1, switchFirstViolations(BOOKING_FILE, good.replace("bookingWritesEnabled", "deviceRegistrationEnabled")).size)
        assertEquals(1, switchFirstViolations(BOOKING_FILE, good.replace("{\n        if", "{\n        val x = 1\n        if")).size)
        assertEquals(1, switchFirstViolations(BOOKING_FILE, good.replace("if (!config.bookingWritesEnabled) return DataResult.Failure(DataError.WritesDisabled)\n", "")).size)
        assertEquals(1, switchFirstViolations(BOOKING_FILE, "@ServerStateChange suspend fun book(): DataResult<X> = access.run { 1 }").size)
        assertEquals(1, switchFirstViolations(BOOKING_FILE, good.replace("(!config", "(config")).size)
        assertEquals(1, switchFirstViolations(BOOKING_FILE, good.replace("return DataResult.Failure(DataError.WritesDisabled)", "return DataResult.Failure(DataError.Offline)")).size)
        // Two writes: each one is judged.
        assertEquals(1, switchFirstViolations(BOOKING_FILE, good.dropLast(1) + "    @ServerStateChange\n    suspend fun cancel(t: T): DataResult<Unit> {\n        return go()\n    }\n}").size)
        // A file with no switch assigned is reported.
        assertEquals(1, switchFirstViolations("Other.kt", good).size)
        // Prose and strings are not annotations.
        assertEquals(emptyList(), switchFirstViolations(BOOKING_FILE, "/** @ServerStateChange */ val s = \"@ServerStateChange\""))
    }

    @Test
    fun the_credential_carriers_are_internal_classes() {
        for ((name, classes) in INTERNAL_CLASSES) {
            val file = mainFiles().singleOrNull { it.name == name }
            assertTrue(file != null, "$name is missing: the guard would check nothing")
            assertEquals(emptyList(), readSurfaceViolations(name, file.readText()), "$name declares a class `:app` could hold")
            for (cls in classes) assertTrue(Regex("""\bclass\s+$cls\b""").containsMatchIn(codeView(file.readText())), "$name does not declare $cls")
        }
    }

    @Test
    fun the_internal_class_guard_fails_on_a_public_class_and_ignores_prose() {
        assertEquals(emptyList(), readSurfaceViolations("SessionManager.kt", "internal class SessionManager(private val s: S) {}"))
        assertEquals(listOf("SessionManager is not an internal class"), readSurfaceViolations("SessionManager.kt", "class SessionManager(private val s: S) {}"))
        assertEquals(listOf("ProvinceClients is not an internal class"), readSurfaceViolations("ProvinceClients.kt", "class ProvinceClients(val h: H) {}"))
        assertEquals(listOf("ProvinceClients is not an internal class"), readSurfaceViolations("ProvinceClients.kt", "public class ProvinceClients(val h: H) {}"))
        assertEquals(listOf("SessionManager is not an internal class"), readSurfaceViolations("SessionManager.kt", "// internal class SessionManager\nclass SessionManager()"))
        assertEquals(listOf("SessionManager is not an internal class"), readSurfaceViolations("SessionManager.kt", "/** internal class SessionManager */\nclass SessionManager()"))
        // A file that is not listed has no such rule.
        assertEquals(emptyList(), readSurfaceViolations("Other.kt", "class SessionManager()"))
    }

    @Test
    fun the_write_repositories_and_the_auth_repository_have_internal_constructors() {
        for (name in INTERNAL_CONSTRUCTOR_FILES) {
            val file = mainFiles().singleOrNull { it.name == name }
            assertTrue(file != null, "$name is missing: the surface guard would check nothing")
            assertEquals(emptyList(), readSurfaceViolations(name, file.readText()), "$name can be built from outside the layer")
            assertTrue(REPOSITORY_CLASS.containsMatchIn(codeView(file.readText())), "$name declares no repository class")
        }
        // The root is the one public constructor: it is not a `*Repository`.
        val layer = mainFiles().singleOrNull { it.name == "DataLayer.kt" }
        assertTrue(layer != null, "DataLayer.kt is missing")
        assertTrue(Regex("""\bclass\s+DataLayer\s*\(""").containsMatchIn(codeView(layer.readText())), "DataLayer must have a public constructor")
        assertEquals(emptyList(), readSurfaceViolations("DataLayer.kt", layer.readText()))
    }

    // --- The code view ------------------------------------------------------------------------

    @Test
    fun code_view_blanks_comments_and_literals_but_keeps_code() {
        // Line, block, nested block and KDoc comments.
        assertFalse("secret" in codeView("val a = 1 // secret\nval b = 2"))
        assertTrue("val b = 2" in codeView("val a = 1 // secret\nval b = 2"))
        assertFalse("secret" in codeView("/* secret */ val a = 1"))
        assertFalse("secret" in codeView("/** secret\n * more secret\n */ val a = 1"))
        assertFalse("secret" in codeView("/* outer /* inner */ still secret */ val a = 1"))
        assertTrue("val a = 1" in codeView("/* outer /* inner */ still secret */ val a = 1"))
        // Strings: content blanked, escapes and quotes inside handled.
        assertFalse("secret" in codeView("val a = \"secret\""))
        assertFalse("secret" in codeView("val a = \"say \\\"secret\\\" // not a comment\"; val b = 1"))
        assertTrue("val b = 1" in codeView("val a = \"say \\\"secret\\\" // not a comment\"; val b = 1"))
        // A comment marker inside a string does not start a comment; a quote inside a comment does not start a string.
        assertTrue("val b = 1" in codeView("val a = \"http://x\"; val b = 1"))
        assertTrue("val b = 1" in codeView("// it's a \"quote\nval b = 1"))
        assertTrue("val b = 1" in codeView("/* \" */ val b = 1"))
        // Raw strings, with quotes, comment markers and a trailing extra quote.
        val raw = "val a = \"\"\"secret \"quoted\" // and /* here\nsecond secret\"\"\"; val b = 1"
        assertFalse("secret" in codeView(raw))
        assertTrue("val b = 1" in codeView(raw))
        assertTrue("val b = 1" in codeView("val a = \"\"\"x\"\"\"\"; val b = 1"))
        // Char literals.
        assertTrue("val b = 1" in codeView("val q = '\"'; val b = 1"))
        assertTrue("val b = 1" in codeView("val q = '\\''; val b = 1"))
        // Templates: the expression is code (kept), the surrounding text is not (blanked).
        assertTrue("e.message" in codeView("val s = \"secret \${e.message} secret\""))
        assertFalse("secret" in codeView("val s = \"secret \${e.message} secret\""))
        assertTrue("println" in codeView("val s = \"\${f(\"x\") + println(1)}\""))
        assertTrue("name" in codeView("val s = \"hi \$name\""))
        // An unterminated string ends at the line end instead of swallowing the rest of the file.
        assertTrue("val b = 1" in codeView("val a = \"oops\nval b = 1"))
        // Newlines are kept, so line-based rules keep working.
        assertEquals(4, codeView("a\n/* x\n */ b\nc").lines().size)
    }

    private companion object {
        const val THIS_FILE = "TestHygieneTest.kt"
        const val PORT_FILE = "OkHttpHttpPort.kt"
        const val CLASSIFICATION_FILE = "TransportClassification.kt"
        const val FAILURE_FILE = "TransportFailure.kt"

        val PRINT_CALL = Regex("""\bprint(ln)?\(""")

        // Group 1 is the host: what follows an optional `userInfo@`, a bracketed IPv6 literal such as
        // [::1] included, port excluded. No match when the host is not written out (`http://` alone, `$h`).
        val URL_HOST = Regex("""https?://(?:[^/@\s"'\\$]*@)?(\[[0-9A-Fa-f:]+]|[^/\s"'$:)\\@\]]+)""")
        val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "[::1]")
        val PORT_TEST_NAME = Regex("""OkHttpHttpPort.*Test\.kt""")
        val TRANSPORT_FILE = Regex("""(OkHttp|Transport).*\.kt""")
        val COOKIEJAR_NOT_NO_COOKIES = Regex("""CookieJar(?!\.NO_COOKIES)""")
        val CACHE_NOT_NULL = Regex("""\.cache\((?!null\))""")
        val DOOR_DECLARATION = Regex("""\bfun\s+createForLoopbackTests\b""")
        val INTERNAL = Regex("""\binternal\b""")
        val EXCEPTION_TEXT = Regex("""\.(message|localizedMessage)\b|\bgetMessage\(|\bgetLocalizedMessage\(""")
        val EXCEPTION_CAUSE = Regex("""\.cause\b|\bgetCause\(""")
        val BROAD_CATCH = Regex("""catch\s*\(\s*\w+\s*:\s*(?:[\w.]+\.)?(?:Throwable|\w*Error)\b""")
        val IDENTIFIER = Regex("""[A-Za-z_][A-Za-z0-9_]*""")
        val PIN_NAME_SPLIT = Regex("""_|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])""")
        val PIN_LAST_PARAMETER = Regex("""^:\s*String\b(?!\?)\s*(?:,\s*)?(?:\)|->)""")
        val PIN_LAST_ARGUMENT = Regex("""^(?:,\s*)?\)""")
        val PIN_CALLEES = setOf("login", "shortLogin", "requestPin")
        val TIMEOUT_RULES = mapOf("withTimeout" to word("withTimeout"), "withTimeoutOrNull" to word("withTimeoutOrNull"))
        val RUN_CATCHING = Regex("""\brunCatching\b""")
        val CATCH_EXCEPTION = Regex("""catch\s*\(\s*\w+\s*:\s*(?:[\w.]+\.)?Exception\b""")
        const val DATA_CALL_FILE = "DataCall.kt"
        val TO_STRING_CALL = Regex("""\.toString\(\)""")
        val EXCEPTION_TEMPLATE = Regex("""\$\{?\s*(?:e|ex|exc|t|th|err|error|exception|throwable|cause)\s*}?(?![\w.(])""")

        const val SIGNED_FILE = "SignedAccess.kt"

        /**
         * The classes that carry the credentials or the means to sign (`:app` must never hold them: review of Task 8, I2) and
         * the file that declares them. `Signed`/`SignedAccess` since Task 5; the session manager and the clients registry since I2.
         */
        val INTERNAL_CLASSES = mapOf(
            SIGNED_FILE to listOf("SignedAccess", "Signed"),
            "SessionManager.kt" to listOf("SessionManager"),
            "ProvinceClients.kt" to listOf("ProvinceClients"),
        )

        /** The files whose `*Repository` class must have an `internal constructor` besides the read files (Task 8 and I2). */
        val INTERNAL_CONSTRUCTOR_FILES = listOf("BookingRepository.kt", "DeviceRepository.kt", "ChoiceRepository.kt", "AuthRepository.kt", "ProvinceRepository.kt")
        val READ_FILES = listOf(SIGNED_FILE, "DonorRepository.kt", "AppointmentRepository.kt", "DonationRepository.kt", "ExamRepository.kt", "MembershipRepository.kt", "FormRepository.kt", "NotificationRepository.kt")
        const val BOOKING_FILE = "BookingRepository.kt"
        const val DEVICE_FILE = "DeviceRepository.kt"
        const val CHOICE_FILE = "ChoiceRepository.kt"

        class Door(val pattern: Regex, val allowedIn: Set<String>)

        val WRITE_DOORS = mapOf(
            "ServerStateChange" to Door(word("ServerStateChange"), setOf(BOOKING_FILE, DEVICE_FILE, CHOICE_FILE)),
            "ChoicesApi" to Door(word("ChoicesApi"), setOf(CHOICE_FILE)),
            "BookingApi" to Door(word("BookingApi"), setOf(BOOKING_FILE)),
            "registerDevice" to Door(word("registerDevice"), setOf(DEVICE_FILE)),
            "PrenotaOrario" to Door(word("PrenotaOrario"), emptySet()),
            "CancellaPrenotazione" to Door(word("CancellaPrenotazione"), emptySet()),
            "PrenotaOrarioEsami" to Door(word("PrenotaOrarioEsami"), emptySet()),
            "CancellaPrenotazioneEsami" to Door(word("CancellaPrenotazioneEsami"), emptySet()),
            "SetDeviceID" to Door(word("SetDeviceID"), emptySet()),
            "SetLanguageDonatore" to Door(word("SetLanguageDonatore"), emptySet()),
            "LanguageApi" to Door(word("LanguageApi"), emptySet()),
        )
        val WRITE_SWITCH = mapOf(BOOKING_FILE to "bookingWritesEnabled", DEVICE_FILE to "deviceRegistrationEnabled", CHOICE_FILE to "choiceWritesEnabled")

        // After `@ServerStateChange`: `suspend fun name(params): Type {` and then, as the first statement, the check of a switch.
        // Group 2 is the switch. The parameter list may hold one level of parentheses (a function type or a default call).
        val GUARDED_WRITE = Regex(
            """\s*suspend\s+fun\s+(\w+)\s*\((?:[^()]|\([^()]*\))*\)\s*:\s*[^{=]+\{\s*if\s*\(\s*!\s*config\.(\w+)\s*\)\s*return\s+DataResult\.Failure\(\s*DataError\.WritesDisabled\s*\)""",
        )
        val REPOSITORY_CLASS = Regex("""\bclass\s+(\w+Repository)\b""")
        val SESSION_MEMBER = Regex("""\bsessions\.(\w+)""")
        val READ_ONLY_RULES = mapOf(
            "LoginApi" to word("LoginApi"),
            "login" to word("login"),
            "shortLogin" to word("shortLogin"),
            "requestPin" to word("requestPin"),
            "loginAttempt" to word("loginAttempt"),
            "AuthRepository" to word("AuthRepository"),
            "SessionStore" to word("SessionStore"),
            "InMemorySessionStore" to word("InMemorySessionStore"),
            "session write" to Regex("""\.(?:start|end|save|clear|invalidate)\("""),
            "registerDevice" to word("registerDevice"),
            "ServerStateChange" to word("ServerStateChange"),
            "BookingApi" to word("BookingApi"),
            "ChoicesApi" to word("ChoicesApi"),
            "SetDeviceID" to word("SetDeviceID"),
            "PrenotaOrario" to word("PrenotaOrario"),
            "CancellaPrenotazione" to word("CancellaPrenotazione"),
            "PrenotaOrarioEsami" to word("PrenotaOrarioEsami"),
            "CancellaPrenotazioneEsami" to word("CancellaPrenotazioneEsami"),
            "LanguageApi" to word("LanguageApi"),
        )

        fun lit(token: String) = Regex(Regex.escape(token))
        fun word(token: String) = Regex("\\b" + Regex.escape(token) + "\\b")
        fun ci(token: String) = Regex(Regex.escape(token), RegexOption.IGNORE_CASE)

        val SOCKET_RULES = mapOf(
            "MockWebServer" to word("MockWebServer"),
            "java.net." to lit("java.net."),
            "Socket(" to lit("Socket("),
            "HttpClient" to lit("HttpClient"),
            "OkHttpClient" to lit("OkHttpClient"),
            "okhttp3." to lit("okhttp3."),
        )
        val LOG_RULES = mapOf(
            "System.out" to word("System.out"),
            "System.err" to word("System.err"),
            "printStackTrace" to word("printStackTrace"),
            "java.util.logging" to word("java.util.logging"),
            "android.util.Log" to word("android.util.Log"),
            "slf4j" to word("slf4j"),
            "Timber" to word("Timber"),
            "Logger" to lit("Logger"),
            "HttpLoggingInterceptor" to lit("HttpLoggingInterceptor"),
            "okhttp3.logging" to lit("okhttp3.logging"),
            "LoggingEventListener" to lit("LoggingEventListener"),
            "stackTraceToString" to word("stackTraceToString"),
            "print(" to PRINT_CALL,
        )

        // The tests print nothing either.
        val TEST_LOG_RULES = mapOf(
            "System.out" to word("System.out"),
            "System.err" to word("System.err"),
            "printStackTrace" to word("printStackTrace"),
            "println(" to Regex("""\bprintln\("""),
            "print(" to Regex("""\bprint\("""),
        )
        val MAIN_FILE_RULES = mapOf(
            "java.io.File" to word("java.io.File"),
            "java.io.*" to Regex("""\bjava\.io\.\*"""),
            "FileOutputStream" to word("FileOutputStream"),
            "FileWriter" to word("FileWriter"),
            "RandomAccessFile" to word("RandomAccessFile"),
            "java.nio.file" to word("java.nio.file"),
            "writeText" to word("writeText"),
            "writeBytes" to word("writeBytes"),
            "createTempFile" to word("createTempFile"),
        )
        val TEST_FILE_RULES = mapOf(
            "writeText" to word("writeText"),
            "FileOutputStream" to word("FileOutputStream"),
            "Files.write" to Regex("""\bFiles\.write"""),
            "createTempFile" to word("createTempFile"),
        )
        val TLS_RULES = mapOf(
            "TrustManager" to ci("TrustManager"),
            "HostnameVerifier" to ci("HostnameVerifier"),
            "sslSocketFactory" to ci("sslSocketFactory"),
            "addInterceptor" to ci("addInterceptor"),
            "addNetworkInterceptor" to ci("addNetworkInterceptor"),
            "eventListener" to ci("eventListener"),
            "authenticator" to ci("authenticator"),
            "Cache(" to Regex("""(?<![A-Za-z0-9_])Cache\("""),
        )
        val CLEARTEXT_RULES = mapOf(
            "CLEARTEXT" to word("CLEARTEXT"),
            "createForLoopbackTests" to word("createForLoopbackTests"),
        )
        val SERVER_TEXT_ERROR = Regex("""\b(ServerMessage|LoginRejected|SessionExpired|ServiceOutage|AppBlocked)\(""")
        val DECLARATION_BEFORE = Regex("""\bclass\s*$""")
        val DOOR_ONLY = mapOf("createForLoopbackTests" to word("createForLoopbackTests"))

        fun names(rules: Map<String, Regex>, code: String): List<String> =
            rules.filter { (_, regex) -> regex.containsMatchIn(code) }.keys.toList()

        fun isPortTest(fileName: String): Boolean = PORT_TEST_NAME.matches(fileName)

        /**
         * The code view of Kotlin source: comments and the content of string/char literals are
         * blanked, code inside `${...}` is kept, `$name` keeps the name, newlines are preserved.
         */
        fun codeView(source: String): String = CodeView(source).run()
    }

    private class CodeView(private val s: String) {
        private val out = StringBuilder()
        private var i = 0

        fun run(): String {
            code(inTemplate = false)
            return out.toString()
        }

        private fun code(inTemplate: Boolean) {
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    s.startsWith("//", i) -> {
                        while (i < s.length && s[i] != '\n') i++
                        out.append(' ')
                    }
                    s.startsWith("/*", i) -> blockComment()
                    s.startsWith("\"\"\"", i) -> {
                        i += 3
                        string(raw = true)
                    }
                    c == '"' -> {
                        i++
                        string(raw = false)
                    }
                    c == '\'' -> charLiteral()
                    inTemplate && c == '{' -> {
                        depth++
                        out.append(c)
                        i++
                    }
                    inTemplate && c == '}' -> {
                        i++
                        if (depth == 0) return
                        depth--
                        out.append('}')
                    }
                    else -> {
                        out.append(c)
                        i++
                    }
                }
            }
        }

        private fun blockComment() {
            var depth = 0
            while (i < s.length) {
                when {
                    s.startsWith("/*", i) -> {
                        depth++
                        i += 2
                    }
                    s.startsWith("*/", i) -> {
                        depth--
                        i += 2
                        if (depth == 0) break
                    }
                    else -> {
                        if (s[i] == '\n') out.append('\n')
                        i++
                    }
                }
            }
            out.append(' ')
        }

        private fun string(raw: Boolean) {
            out.append("\"\"")
            while (i < s.length) {
                val c = s[i]
                when {
                    raw && s.startsWith("\"\"\"", i) -> {
                        // A raw string ends at the last quote of a run of three or more.
                        while (i < s.length && s[i] == '"') i++
                        return
                    }
                    !raw && c == '"' -> {
                        i++
                        return
                    }
                    !raw && c == '\n' -> return // unterminated: do not swallow the rest of the file
                    !raw && c == '\\' -> i += 2
                    c == '$' && s.startsWith("\${", i) -> {
                        i += 2
                        out.append(' ')
                        code(inTemplate = true)
                        out.append(' ')
                    }
                    c == '$' && i + 1 < s.length && (s[i + 1].isLetter() || s[i + 1] == '_') -> {
                        i++
                        out.append(' ')
                        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) out.append(s[i++])
                        out.append(' ')
                    }
                    else -> {
                        if (raw && c == '\n') out.append('\n')
                        i++
                    }
                }
            }
        }

        private fun charLiteral() {
            out.append("''")
            i++
            while (i < s.length && s[i] != '\'' && s[i] != '\n') {
                if (s[i] == '\\') i++
                i++
            }
            if (i < s.length && s[i] == '\'') i++
        }
    }
}
