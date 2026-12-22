package dev.avisnet.next.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DataErrorTest {
    private val secret = "Account bloccato"

    private fun withText(text: String?): List<DataError> = listOf(
        DataError.SessionExpired(text),
        DataError.LoginRejected(text),
        DataError.ServerMessage(text),
        DataError.ServiceOutage(text),
        DataError.AppBlocked(text),
    )

    // A declared `DataResult<T>` that the compiler does not smart-cast to `Failure` (a `DataResult<Nothing>`).
    private fun <T> failedResult(error: DataError = DataError.Offline): DataResult<T> = DataResult.Failure(error)

    // ---- toString of the errors that carry text from the server ----

    @Test
    fun toString_of_errors_with_server_text_is_redacted() {
        val expected = listOf("SessionExpired(***)", "LoginRejected(***)", "ServerMessage(***)", "ServiceOutage(***)", "AppBlocked(***)")
        assertEquals(expected, withText(secret).map { it.toString() })
        assertEquals(expected, withText(null).map { it.toString() }, "the marker does not depend on the text")
        for (error in withText(secret)) {
            assertFalse(secret in error.toString())
            assertFalse(secret in DataResult.Failure(error).toString(), "a Failure must not leak the text either")
        }
    }

    @Test
    fun redacted_errors_still_have_value_equality() {
        val pairs = listOf<(String?) -> DataError>(
            { DataError.SessionExpired(it) },
            { DataError.LoginRejected(it) },
            { DataError.ServerMessage(it) },
            { DataError.ServiceOutage(it) },
            { DataError.AppBlocked(it) },
        )
        for (make in pairs) {
            assertEquals(make(secret), make(secret))
            assertEquals(make(secret).hashCode(), make(secret).hashCode())
            assertNotEquals(make(secret), make("other"))
            assertNotEquals(make(secret), make(null))
            assertEquals(make(null), make(null))
        }
        // Same text, different type: different errors.
        assertNotEquals<DataError>(DataError.SessionExpired(secret), DataError.LoginRejected(secret))
    }

    @Test
    fun the_server_text_is_available_to_the_ui() {
        assertEquals(secret, (DataError.SessionExpired(secret)).serverMessage)
        assertEquals(secret, (DataError.LoginRejected(secret)).serverMessage)
        assertEquals(secret, (DataError.ServerMessage(secret)).text)
        assertEquals(secret, (DataError.ServiceOutage(secret)).message)
        assertEquals(secret, (DataError.AppBlocked(secret)).message)
    }

    @Test
    fun the_other_errors_print_what_they_are() {
        assertEquals("Offline", DataError.Offline.toString())
        assertEquals("Timeout", DataError.Timeout.toString())
        assertEquals("ServerUnavailable(httpStatus=503)", DataError.ServerUnavailable(503).toString())
        assertEquals("UpdateRequired(minimumVersion=7)", DataError.UpdateRequired(7).toString())
        assertEquals("Unknown(exceptionType=IllegalStateException)", DataError.Unknown("IllegalStateException").toString())
    }

    // ---- DataResult ----

    @Test
    fun toString_of_Success_is_redacted() {
        assertEquals("DataResult.Success(***)", DataResult.Success("Mario Rossi 12|3456").toString())
        assertEquals("DataResult.Success(***)", DataResult.Success(null).toString())
        assertEquals("DataResult.Success(***)", DataResult.Success(listOf("Mario", "Rossi")).toString())
        // Value equality still works.
        assertEquals(DataResult.Success("a"), DataResult.Success("a"))
        assertEquals(DataResult.Success("a").hashCode(), DataResult.Success("a").hashCode())
        assertNotEquals(DataResult.Success("a"), DataResult.Success("b"))
    }

    @Test
    fun map_flatMap_fold_getOrNull() {
        val ok: DataResult<Int> = DataResult.Success(2)
        val failed = failedResult<Int>()

        assertEquals(2, ok.getOrNull())
        assertNull(failed.getOrNull())
        assertNull(ok.errorOrNull())
        assertEquals(DataError.Offline, failed.errorOrNull())

        assertEquals(DataResult.Success("2!"), ok.map { "$it!" })
        assertEquals<Any>(failed, failed.map { "$it!" })
        assertSame<Any>(failed, failed.map { "$it!" }, "a failure is passed along, not rebuilt")

        assertEquals(DataResult.Success(4), ok.flatMap { DataResult.Success(it * 2) })
        assertEquals(DataResult.Failure(DataError.Timeout), ok.flatMap { DataResult.Failure(DataError.Timeout) })
        assertEquals(failed, failed.flatMap { DataResult.Success(it * 2) })
        // With an error that is not the default one of the helper, so a flatMap that rebuilt it would show.
        val timedOut = failedResult<Int>(DataError.Timeout)
        assertEquals(DataError.Timeout, timedOut.flatMap { DataResult.Success(it * 2) }.errorOrNull())
        assertSame<Any>(timedOut, timedOut.flatMap { DataResult.Success(it * 2) })

        assertEquals("ok 2", ok.fold(onSuccess = { "ok $it" }, onFailure = { "ko $it" }))
        assertEquals("ko Offline", failed.fold(onSuccess = { "ok $it" }, onFailure = { "ko $it" }))
    }

    @Test
    fun the_transforms_are_not_called_on_the_wrong_branch_and_never_swallow_exceptions() {
        val failed = failedResult<Int>()
        var called = 0
        failed.map { called++ }
        failed.flatMap { called++; DataResult.Success(1) }
        failed.fold(onSuccess = { called++ }, onFailure = { })
        assertEquals(0, called)

        // `map` is not a second `dataCall`: an exception of the transform is a bug and propagates.
        val ok: DataResult<Int> = DataResult.Success(1)
        assertFailsWith<IllegalStateException> { ok.map { error("bug") } }
        assertFailsWith<IllegalStateException> { ok.flatMap<Int, Int> { error("bug") } }
    }

    @Test
    fun results_are_covariant() {
        val narrow: DataResult<String> = DataResult.Success("x")
        val wide: DataResult<CharSequence> = narrow
        assertEquals("x", wide.getOrNull())
        // A failure fits any result type.
        val any: DataResult<Int> = DataResult.Failure(DataError.NotLoggedIn)
        assertEquals(DataError.NotLoggedIn, any.errorOrNull())
    }

    // ---- ProvinceDisabled ----

    @Test
    fun provinceDisabled_reasons_are_distinct() {
        val reasons = DataError.ProvinceDisabled.Reason.entries
        assertEquals(
            listOf("NOT_ENROLLED_MOBILE", "NOT_ENROLLED_SOFTWARE", "SERVICE_DISABLED"),
            reasons.map { it.name },
            "tracker license 2, tracker license 3, handshake provinceStatus != 1: three texts in the legacy app",
        )
        val errors = reasons.map { DataError.ProvinceDisabled(it) }
        assertEquals(3, errors.toSet().size, "equals/hashCode keep the three reasons apart")
        assertEquals(3, errors.map { it.hashCode() }.toSet().size)
        assertEquals(3, errors.map { it.toString() }.toSet().size, "toString keeps them apart")
        assertEquals(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED), errors.last())
        assertNotEquals<DataError>(errors[0], errors[1])
        assertEquals(DataError.ProvinceDisabled.Reason.NOT_ENROLLED_SOFTWARE, errors[1].reason)
    }

    // ---- reflection guards (Java reflection: there is no kotlin-reflect) ----

    private val allowedFieldTypes: Set<Class<*>> = setOf(
        String::class.java,
        Int::class.javaPrimitiveType!!,
        Int::class.javaObjectType,
        DataError.ProvinceDisabled.Reason::class.java,
    )

    private fun allSubtypes(): List<Class<*>> = sealedSubtypes(DataError::class.java)

    @Test
    fun no_error_type_exposes_a_cause_or_stack() {
        val subtypes = allSubtypes()
        // Not vacuous: an empty or truncated list would let any field through.
        assertTrue(subtypes.size >= 15, "only ${subtypes.size} subtypes found: the guard would check nothing")
        val fields = subtypes.flatMap { instanceFields(it) }
        assertTrue(fields.size >= 8, "only ${fields.size} fields found")

        assertEquals(emptyList(), fieldViolations(subtypes, allowedFieldTypes))
        for (field in fields) {
            assertFalse(Throwable::class.java.isAssignableFrom(field.type), "${field.declaringClass.simpleName}.${field.name} is a Throwable")
        }
    }

    @Test
    fun the_guard_fails_on_a_fake_error_with_a_cause() {
        class FakeWithCause(val cause: Throwable)
        class FakeWithAny(val payload: Any?)
        class FakeClean(val text: String?, val status: Int?)

        assertEquals(listOf("FakeWithCause.cause: Throwable"), fieldViolations(listOf(FakeWithCause::class.java), allowedFieldTypes))
        assertEquals(listOf("FakeWithAny.payload: Object"), fieldViolations(listOf(FakeWithAny::class.java), allowedFieldTypes))
        assertEquals(emptyList(), fieldViolations(listOf(FakeClean::class.java), allowedFieldTypes))
        // Even when Throwable is allowed explicitly, a Throwable field is a violation.
        assertEquals(
            listOf("FakeWithCause.cause: Throwable"),
            fieldViolations(listOf(FakeWithCause::class.java), allowedFieldTypes + Throwable::class.java),
        )
    }

    private data class Leaky(val text: String?)

    private class Quiet(val text: String?) {
        override fun toString(): String = "Quiet(***)"
    }

    private class NoStringConstructor(val status: Int)

    @Test
    fun every_error_with_a_text_field_does_not_print_it_unless_it_is_known_to_be_safe() {
        // `Unknown` holds only the simple name of an exception class: a type name, never text.
        val safe = setOf(DataError.Unknown::class.java)
        val withStringField = allSubtypes().filter { cls -> instanceFields(cls).any { it.type == String::class.java } }
        // Not vacuous: the five types with server text plus `Unknown`.
        assertEquals(
            setOf("SessionExpired", "LoginRejected", "ServerMessage", "ServiceOutage", "AppBlocked", "Unknown"),
            withStringField.map { it.simpleName }.toSet(),
        )
        // The OUTPUT is checked: a data class prints its properties by default, so "declares toString" proves nothing.
        assertEquals(emptyList(), textLeaks(withStringField - safe, "Donatore 12|3456 non trovato"))
    }

    @Test
    fun the_text_guard_fails_on_a_fake_error_that_prints_its_text() {
        assertEquals(listOf("Leaky: toString prints its text"), textLeaks(listOf(Leaky::class.java, Quiet::class.java), "TRAP"))
        assertEquals(emptyList(), textLeaks(listOf(Quiet::class.java), "TRAP"))
        // A data class with the default toString is the realistic case.
        data class Plain(val text: String?)
        assertEquals(listOf("Plain: toString prints its text"), textLeaks(listOf(Plain::class.java), "TRAP"))
        // No String constructor: reported, not skipped.
        assertEquals(
            listOf("NoStringConstructor: no constructor taking a single String"),
            textLeaks(listOf(NoStringConstructor::class.java), "TRAP"),
        )
    }

    @Test
    fun the_subtypes_are_the_documented_ones() {
        assertEquals(
            setOf(
                "Offline", "Timeout", "SecureConnectionFailed", "ServerUnavailable", "NotLoggedIn", "SessionExpired",
                "LoginRejected", "ServerMessage", "ProtocolChanged", "ServiceOutage", "AppBlocked", "UpdateRequired",
                "ProvinceDisabled", "WritesDisabled", "AlreadyInProgress", "Unknown",
            ),
            allSubtypes().map { it.simpleName }.toSet(),
        )
    }
}
