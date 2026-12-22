package dev.avisnet.next.app

import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Guardia sui sorgenti di `app/src/main` (docs/architettura.md): protegge dagli incidenti, non da codice scritto apposta.
 * I commenti non contano, le stringhe si'.
 */
class SourceGuardTest {
    private val main = File("src/main")

    @Test fun the_sources_respect_the_rules() {
        val sources = main.walk().filter { it.isFile && it.extension in setOf("kt", "java", "xml") }.toList()
        assertTrue(sources.any { it.name == "SessionStores.kt" }, "sorgenti non trovati")
        val found = sources.flatMap { violations(it.relativeTo(main).invariantSeparatorsPath, it.readText()) }
        assertEquals(emptyList(), found)
    }

    @Test fun the_manifest_keeps_data_on_the_device_and_off_clear_text() {
        assertEquals(emptyList(), manifestViolations(File(main, "AndroidManifest.xml").readText()))
        assertEquals(emptyList(), networkViolations(File(main, "res/xml/network_security_config.xml").readText()))
    }

    @Test fun every_rule_fires() {
        val bad = mapOf(
            "credentials" to listOf("val x = session.credentials", "Session::credentials", "Credentials(id, s)", "c.saltedPassword", "with(session) { use(credentials) }"),
            "data-layer" to listOf("DataLayer(config, http, store)"),
            "protocol-api" to listOf("AvisClient(p)", "BookingApi(c)", "NotificationsApi(c)", "LanguageApi(c)", "LoginApi(c)", "DonorApi(c)", "AppointmentsApi(c)", "DonationsApi(c)", "ExamsApi(c)", "SuspensionsApi(c)", "MeritsApi(c)", "SectionApi(c)", "FormsApi(c)", "FormFiles(s, f)", "ChoicesApi(c)"),
            "invisible" to listOf("@file:Suppress(\"INVISIBLE_MEMBER\")", "@Suppress(\"INVISIBLE_REFERENCE\")"),
            "writes" to listOf("@OptIn(ServerStateChange::class)", "bookingWritesEnabled = true", "deviceRegistrationEnabled = true", "choiceWritesEnabled = true", "choicesEnabled = true"),
            "logging" to listOf(
                "import android.util.Log", "Log.d(\"a\", b)", "println(x)", "print(x)", "System.out.print(x)", "e.printStackTrace()",
                "import java.util.logging.Logger", "Timber.d(x)",
            ),
            "html" to listOf("WebView(context)", "Html.fromHtml(t)", "<WebView />"),
            "http" to listOf("val u = \"http://example.test\"", "val u = \"HTTP://example.test\""),
        )
        for ((rule, samples) in bad) {
            for (sample in samples) assertTrue(violations("kotlin/a/A.kt", sample).any { it.startsWith("$rule ") }, sample)
        }
    }

    @Test fun comments_the_session_package_and_the_xml_namespace_are_allowed() {
        val clean = """
            // AvisClient, println, http://example.test
            /* WebView /* annidato: Log.d() */ BookingApi */
            val a = "https://example.test/*"
            val b = DataError.CredentialsRejected
        """
        assertEquals(emptyList(), violations("kotlin/a/A.kt", clean))
        assertEquals(emptyList(), violations("kotlin/dev/avisnet/next/app/session/A.kt", "s.credentials.saltedPassword"))
        assertEquals(emptyList(), violations("res/a.xml", "<!-- http://x --><a xmlns:android=\"http://schemas.android.com/apk/res/android\"/>"))
        // Un "//" o "/*" dentro una stringa non nasconde il resto del file.
        assertTrue(violations("kotlin/a/A.kt", "val a = \"//\"; println(a)").isNotEmpty())
        assertTrue(violations("kotlin/a/A.kt", "val a = \"\"\"/*\"\"\"\nprintln(a)").isNotEmpty())
        assertTrue(violations("kotlin/a/A.kt", "val c = '\"' // x\nprintln(c)").isNotEmpty())
    }

    @Test fun the_writes_are_called_from_one_place_and_is_off_in_this_build() {
        val application = "kotlin/dev/avisnet/next/app/AvisApplication.kt"
        assertEquals(emptyList(), violations(application, "bookingWritesEnabled = BuildConfig.BOOKING_WRITES"))
        for (on in listOf("true", "BuildConfig.DEBUG", "!false", "BuildConfig.BOOKING_WRITES || true")) {
            assertTrue(violations(application, "bookingWritesEnabled = $on,").isNotEmpty(), on)
        }
        val sources = main.walk().filter { it.extension == "kt" }.toList()
        for (tap in listOf("confirm", "confirmCancel", "sendChange")) {
            assertEquals(1, sources.sumOf { Regex("""(::|\.)$tap\b""").findAll(it.readText()).count() }, "$tap() si collega solo al suo pulsante")
            assertEquals(1, sources.sumOf { Regex("""\b$tap\(""").findAll(it.readText()).count() }, "$tap() non si chiama dal codice")
        }
        for (write in listOf("book", "cancelBooking")) {
            val callers = sources.filter { Regex("""\bbackend\s*\.\s*$write\(""").containsMatchIn(it.readText()) }.map { it.name }
            assertEquals(listOf("BookingModel.kt"), callers, write)
            val inModel = sources.single { it.name == "BookingModel.kt" }.readText()
            assertEquals(1, Regex("""\b$write\(""").findAll(inModel).count(), "$write: una chiamata sola")
        }
        for (write in listOf("setAvailability", "setPaperReport", "setWaivesMerits")) {
            val callers = sources.filter { Regex("""\bbackend\s*\.\s*$write\(""").containsMatchIn(it.readText()) }.map { it.name }
            assertEquals(listOf("ChoicesModel.kt"), callers, write)
            val inModel = sources.single { it.name == "ChoicesModel.kt" }.readText()
            assertEquals(1, Regex("""\b$write\(""").findAll(inModel).count(), "$write: una chiamata sola")
        }
        assertEquals(false, BuildConfig.CHOICE_WRITES)
        assertEquals(false, BuildConfig.BOOKING_WRITES)
    }

    @Test fun only_the_forms_can_be_handed_to_other_apps() {
        val paths = parse(File(main, "res/xml/form_paths.xml").readText())
        val shared = paths.childNodes.let { nodes -> List(nodes.length) { nodes.item(it) } }.filterIsInstance<Element>()
        assertEquals(listOf("cache-path" to "forms/"), shared.map { it.tagName to it.getAttribute("path") })
        val provider = parse(File(main, "AndroidManifest.xml").readText()).all("provider").single()
        assertEquals("false", provider.getAttribute("android:exported"))
    }

    @Test fun manifest_rules_fire() {
        fun manifest(application: String, extra: String = "") =
            """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
               <uses-permission android:name="android.permission.INTERNET"/>$extra<application $application/></manifest>"""
        val good = "android:allowBackup=\"false\" android:networkSecurityConfig=\"@xml/network_security_config\""
        assertEquals(emptyList(), manifestViolations(manifest(good)))
        assertTrue(manifestViolations(manifest(good.replace("false", "true"))).isNotEmpty())
        assertTrue(manifestViolations(manifest("$good android:usesCleartextTraffic=\"true\"")).isNotEmpty())
        assertTrue(manifestViolations(manifest("android:allowBackup=\"false\"")).isNotEmpty())
        assertTrue(manifestViolations(manifest(good, "<uses-permission android:name=\"android.permission.CAMERA\"/>")).isNotEmpty())

        assertTrue(networkViolations("<network-security-config/>").isNotEmpty())
        assertTrue(
            networkViolations(
                "<network-security-config><base-config cleartextTrafficPermitted=\"false\"/>" +
                    "<domain-config cleartextTrafficPermitted=\"true\"/></network-security-config>",
            ).isNotEmpty(),
        )
    }
}

private class SourceRule(val name: String, pattern: String, val appliesTo: (String) -> Boolean = { true }) {
    val regex = Regex(pattern)
}

private val rules = listOf(
    SourceRule("credentials", """\bcredentials\b|\bsaltedPassword\b|\bCredentials\b""") { "/app/session/" !in it },
    SourceRule("protocol-api", """\b(AvisClient|AppointmentsApi|BookingApi|DonationsApi|DonorApi|ExamsApi|SuspensionsApi|MeritsApi|SectionApi|FormsApi|FormFiles|ChoicesApi|LanguageApi|LoginApi|NotificationsApi)\b"""),
    SourceRule("data-layer", """\bDataLayer\(""") { !it.endsWith("/AvisApplication.kt") },
    SourceRule("invisible", """INVISIBLE_(MEMBER|REFERENCE)"""),
    // Le scritture stanno in un punto solo, con gli interruttori che vengono dalla build e mai da una costante.
    SourceRule("writes", """\bServerStateChange\b""") { !it.endsWith("/app/Backend.kt") },
    SourceRule("writes", """\bbookingWritesEnabled\b""") { !it.endsWith("/app/AvisApplication.kt") },
    SourceRule("writes", """\b(bookingWritesEnabled|bookingEnabled)\s*=(?!\s*BuildConfig\.BOOKING_WRITES,?\s*(\n|$))"""),
    SourceRule("writes", """\bchoiceWritesEnabled\b""") { !it.endsWith("/app/AvisApplication.kt") },
    SourceRule("writes", """\b(choiceWritesEnabled|choicesEnabled)\s*=(?!\s*BuildConfig\.CHOICE_WRITES,?\s*(\n|$))"""),
    SourceRule("writes", """\bdeviceRegistrationEnabled\b"""),
    SourceRule("writes", """\bbooking\s*\.\s*cancel\b""") { !it.endsWith("/app/Backend.kt") },
    SourceRule("logging", """\bandroid\.util\.Log\b|\bLog\.(v|d|i|w|e|wtf|println)\b|\bprint(ln)?\b|\bSystem\.(out|err)\b|\bprintStackTrace\b|\bjava\.util\.logging\b|\bTimber\b"""),
    SourceRule("html", """\bWebView\b|\bfromHtml\b"""),
    SourceRule("http", """(?i)http://(?!schemas\.android\.com/)"""),
)

private fun violations(path: String, source: String): List<String> {
    val code = if (path.endsWith(".xml")) source.replace(Regex("(?s)<!--.*?-->"), "") else withoutComments(source)
    return rules.filter { it.appliesTo(path) && it.regex.containsMatchIn(code) }.map { "${it.name} $path" }
}

/** Il codice Kotlin/Java senza commenti; le stringhe restano. */
private fun withoutComments(source: String): String {
    // Nell'ordine: stringa a tre virgolette, stringa, carattere (restano); commento di riga (sparisce).
    val token = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(\\\\.|[^\"\\\\\n])*\"|'(\\\\.|[^'\\\\\n])+'|//[^\n]*|/\\*")
    val result = StringBuilder()
    var from = 0
    while (true) {
        val match = token.find(source, from) ?: break
        result.append(source, from, match.range.first)
        from = match.range.last + 1
        when {
            match.value == "/*" -> {
                // I commenti a blocco di Kotlin si annidano.
                var depth = 1
                while (depth > 0 && from < source.length) {
                    when {
                        source.startsWith("/*", from) -> { depth++; from += 2 }
                        source.startsWith("*/", from) -> { depth--; from += 2 }
                        else -> from++
                    }
                }
                result.append(' ')
            }
            !match.value.startsWith("//") -> result.append(match.value)
        }
    }
    return result.append(source.substring(from)).toString()
}

private fun parse(xml: String): Element =
    DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement

private fun Element.all(tag: String): List<Element> =
    getElementsByTagName(tag).let { nodes -> List(nodes.length) { nodes.item(it) as Element } }

private val allowedPermissions =
    setOf("INTERNET", "ACCESS_NETWORK_STATE", "RECEIVE_BOOT_COMPLETED", "POST_NOTIFICATIONS").map { "android.permission.$it" }

private fun manifestViolations(xml: String): List<String> {
    val manifest = parse(xml)
    val application = manifest.all("application").single()
    val permissions = (manifest.all("uses-permission") + manifest.all("uses-permission-sdk-23")).map { it.getAttribute("android:name") }
    return buildList {
        if (application.getAttribute("android:allowBackup") != "false") add("allowBackup")
        if (application.getAttribute("android:usesCleartextTraffic") == "true") add("usesCleartextTraffic")
        if (application.getAttribute("android:networkSecurityConfig") != "@xml/network_security_config") add("networkSecurityConfig")
        if ((permissions - allowedPermissions).isNotEmpty()) add("permissions")
    }
}

private fun networkViolations(xml: String): List<String> {
    val config = parse(xml)
    val base = config.all("base-config").singleOrNull()
    val anyAllowed = (listOfNotNull(base) + config.all("domain-config") + config.all("debug-overrides"))
        .any { it.getAttribute("cleartextTrafficPermitted") == "true" }
    return buildList {
        if (base?.getAttribute("cleartextTrafficPermitted") != "false") add("base-config")
        if (anyAllowed) add("cleartext")
    }
}
