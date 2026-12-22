package dev.avisnet.next.data

import dev.avisnet.next.protocol.ProtocolError
import dev.avisnet.next.protocol.ProtocolException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * The texts written by the server (`ServerMessage`, `LoginRejected`, `SessionExpired`; `ServiceOutage` and `AppBlocked`
 * come from the tracker and are covered by `ProvinceRepositoryTest`) reach the UI through ONE function,
 * [toDisplayText]: trimmed, blank is `null`, at most 500 characters (a `TextView` with megabytes is an ANR; the cap of the
 * body is 4 MiB), never cut in the middle of a surrogate pair, never interpreted as HTML.
 */
class ServerTextTest {
    private val emoji = "\uD83D\uDE00" // one code point, two chars (a surrogate pair)

    // ---- the function ----

    @Test
    fun a_text_is_trimmed_and_an_inner_layout_is_kept() {
        assertEquals("Orari: lun-ven", "  Orari: lun-ven \n".toDisplayText())
        assertEquals("riga 1\n  riga 2", "\t riga 1\n  riga 2\r\n".toDisplayText())
    }

    @Test
    fun a_missing_or_blank_text_is_null() {
        assertNull(null.toDisplayText())
        assertNull("".toDisplayText())
        assertNull("   ".toDisplayText())
        assertNull(" \t\r\n ".toDisplayText())
    }

    @Test
    fun the_cap_is_500_characters() {
        val exactly = "x".repeat(500)
        assertEquals(exactly, exactly.toDisplayText())
        assertEquals(exactly, ("x".repeat(501)).toDisplayText())
        assertEquals(500, ("x".repeat(4 * 1024 * 1024)).toDisplayText()?.length)
    }

    @Test
    fun the_text_is_trimmed_before_it_is_cut() {
        assertEquals("x".repeat(500), (" ".repeat(300) + "x".repeat(600)).toDisplayText())
        // A long run of spaces at the end does not count either.
        assertEquals("x".repeat(10), ("x".repeat(10) + " ".repeat(900)).toDisplayText())
    }

    @Test
    fun a_surrogate_pair_is_never_cut_in_half() {
        // The pair ends exactly at the cap: kept whole.
        val whole = "a".repeat(498) + emoji
        assertEquals(500, whole.length)
        assertEquals(whole, whole.toDisplayText())
        // The cap falls between the two halves: the high half goes too.
        val straddling = "a".repeat(499) + emoji + "tail"
        assertEquals("a".repeat(499), straddling.toDisplayText())
        // After the cut no lone surrogate remains, whatever the text.
        for (prefix in 495..500) {
            val cut = ("b".repeat(prefix) + emoji.repeat(5)).toDisplayText() ?: error("null")
            assertTrue(cut.length <= 500)
            assertFalse(cut.last().isHighSurrogate(), "a lone high surrogate at the end (prefix $prefix)")
        }
    }

    @Test
    fun markup_is_left_alone_not_interpreted() {
        // Neither removed nor decoded: the UI shows it as plain text (never `Html.fromHtml`/`WebView`).
        val html = "<b>Attenzione</b> &amp; <script>x()</script> <a href=\"https://example.test\">qui</a>"
        assertEquals(html, html.toDisplayText())
    }

    @Test
    fun the_file_holds_only_the_function() {
        // A top-level `internal fun` keeps its plain name in the bytecode: this pins the list, so a second function cannot
        // appear in this file unnoticed (its only user-visible effect is on the text of the server).
        val methods = publicApiMethods(Class.forName("dev.avisnet.next.data.ServerTextKt"))
        assertEquals(listOf("toDisplayText"), methods.map { it.name })
    }

    // ---- where it is applied: every text of the server that dataCall passes on ----

    private suspend fun errorOf(error: ProtocolError, loginAttempt: Boolean = false): DataError {
        val result = dataCall<Unit>(loginAttempt) { throw ProtocolException(error) }
        return (result as DataResult.Failure).error
    }

    /** Every way a text of the server becomes a [DataError]: the error of the protocol, and whether it is a login. */
    private class Route(val label: String, val make: (String?) -> ProtocolError, val login: Boolean, val read: (DataError) -> String?, val build: (String?) -> DataError)

    private val routes = listOf(
        Route("Server", { ProtocolError.Server(it) }, false, { (it as DataError.ServerMessage).text }, { DataError.ServerMessage(it) }),
        Route("Server at login", { ProtocolError.Server(it) }, true, { (it as DataError.ServerMessage).text }, { DataError.ServerMessage(it) }),
        Route("Application", { ProtocolError.Application(it) }, false, { (it as DataError.ServerMessage).text }, { DataError.ServerMessage(it) }),
        Route("Application at login", { ProtocolError.Application(it) }, true, { (it as DataError.LoginRejected).serverMessage }, { DataError.LoginRejected(it) }),
        Route("CredentialsRejected at login", { ProtocolError.CredentialsRejected(it) }, true, { (it as DataError.LoginRejected).serverMessage }, { DataError.LoginRejected(it) }),
        Route("CredentialsRejected on a signed call", { ProtocolError.CredentialsRejected(it) }, false, { (it as DataError.SessionExpired).serverMessage }, { DataError.SessionExpired(it) }),
    )

    @Test
    fun every_server_text_is_trimmed() = runTest {
        for (route in routes) {
            val error = errorOf(route.make("  PIN errato \n"), route.login)
            assertEquals(route.build("PIN errato"), error, route.label)
            assertEquals("PIN errato", route.read(error), route.label)
        }
    }

    @Test
    fun every_blank_server_text_is_null() = runTest {
        for (route in routes) {
            assertEquals(route.build(null), errorOf(route.make("   \n\t"), route.login), route.label)
            assertEquals(route.build(null), errorOf(route.make(""), route.login), route.label)
            assertEquals(route.build(null), errorOf(route.make(null), route.login), route.label)
        }
    }

    @Test
    fun every_server_text_is_capped_and_never_cut_in_a_pair() = runTest {
        for (route in routes) {
            val long = errorOf(route.make("y".repeat(100_000)), route.login)
            assertEquals("y".repeat(500), route.read(long), route.label)
            val straddling = errorOf(route.make("a".repeat(499) + emoji + "tail"), route.login)
            assertEquals("a".repeat(499), route.read(straddling), route.label)
        }
    }

    @Test
    fun a_server_text_is_not_interpreted_as_markup() = runTest {
        val html = "<b>Account</b> &lt;bloccato&gt;"
        for (route in routes) {
            assertEquals(html, route.read(errorOf(route.make(html), route.login)), route.label)
        }
    }

    @Test
    fun the_texts_never_show_up_in_toString() = runTest {
        val secret = "TESTO-SEGRETO-DEL-SERVER"
        for (route in routes) {
            val error = errorOf(route.make("  $secret  "), route.login)
            assertEquals(secret, route.read(error), route.label)
            assertFalse(secret in error.toString(), "${route.label}: $error")
            assertFalse(secret in DataResult.Failure(error).toString(), route.label)
        }
    }
}
