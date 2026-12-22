package dev.avisnet.next.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The reflection helpers must see what the guards need to see: a guard built on a helper that finds
 * nothing would pass on any code. Each helper is proved here on a fake class.
 */
class ReflectionSupportTest {
    private sealed interface Shape
    private class Square(val side: Int) : Shape
    private object Dot : Shape

    private class Fake {
        fun visible(): Int = 1

        internal fun hiddenByInternal(): Int = 2

        private fun hiddenByPrivate(): Int = 3

        fun withDefault(x: Int = 1): Int = x

        suspend fun <T> suspending(value: T, flag: Boolean = false): DataResult<T> = DataResult.Success(value)

        suspend fun plain(): String = "x"

        suspend fun listing(): DataResult<List<String>> = DataResult.Success(emptyList())
    }

    @Test
    fun publicApiMethods_keeps_only_the_public_non_synthetic_methods_without_a_dollar() {
        val names = publicApiMethods(Fake::class.java).map { it.name }
        // `internal` is public in the bytecode with a mangled name, `$default` is generated, `private` is not public.
        assertEquals(listOf("listing", "plain", "suspending", "visible", "withDefault"), names)
        // The raw list proves the filter does something (the mangled and the generated ones exist).
        val raw = Fake::class.java.declaredMethods.map { it.name }
        assertTrue(raw.any { it.startsWith("hiddenByInternal$") }, "no mangled internal method in $raw")
        assertTrue("withDefault\$default" in raw, "no \$default helper in $raw")
    }

    @Test
    fun suspendResultType_reads_the_continuation() {
        val methods = publicApiMethods(Fake::class.java).associateBy { it.name }
        assertEquals(DataResult::class.java, rawClass(suspendResultType(methods.getValue("suspending"))))
        assertEquals(DataResult::class.java, rawClass(suspendResultType(methods.getValue("listing"))))
        assertEquals(String::class.java, rawClass(suspendResultType(methods.getValue("plain"))))
        assertTrue(isSuspend(methods.getValue("plain")))
        assertFalse(isSuspend(methods.getValue("visible")))
        // The JVM return type of a suspend fun is Object: it says nothing.
        assertEquals(Any::class.java, methods.getValue("plain").returnType)
        assertFailsWith<IllegalArgumentException> { suspendResultType(methods.getValue("visible")) }
    }

    @Test
    fun the_parameterized_result_type_is_visible() {
        val method = publicApiMethods(Fake::class.java).single { it.name == "listing" }
        val type = suspendResultType(method).toString()
        assertTrue("DataResult" in type && "String" in type, type)
    }

    @Test
    fun sealedSubtypes_lists_the_permitted_subclasses_and_rejects_a_non_sealed_type() {
        assertEquals(setOf("Square", "Dot"), sealedSubtypes(Shape::class.java).map { it.simpleName }.toSet())
        assertFailsWith<IllegalStateException> { sealedSubtypes(Fake::class.java) }
        assertTrue(sealedSubtypes(DataError::class.java).isNotEmpty())
    }

    @Test
    fun instanceFields_skips_the_static_instance_of_an_object() {
        assertEquals(listOf("side"), instanceFields(Square::class.java).map { it.name })
        assertEquals(emptyList(), instanceFields(Dot::class.java).map { it.name })
        // The static field exists: the helper really filters it.
        assertTrue(Dot::class.java.declaredFields.any { it.name == "INSTANCE" })
    }

    private class Inner(val pin: String, val count: Int)

    private class Outer(val inner: Inner, val label: String, val other: Inner?)

    @Test
    fun reachableFieldNames_walks_nested_project_types_and_stops_at_library_types() {
        // The nested `pin` is found through `inner`; `label` is a String (listed, not entered); the cycle-free walk ends.
        assertEquals(
            setOf("Outer.inner", "Outer.label", "Outer.other", "Inner.pin", "Inner.count"),
            reachableFieldNames(Outer::class.java),
        )
        // A prefix that excludes the project types stops at the first level: the guard would be blind there.
        assertEquals(setOf("Outer.inner", "Outer.label", "Outer.other"), reachableFieldNames(Outer::class.java, "no.such."))
        assertEquals(emptySet(), reachableFieldNames(Dot::class.java))
    }

    @Test
    fun the_public_surface_of_the_dataCall_file() {
        val dataCallFile = Class.forName("dev.avisnet.next.data.DataCallKt")
        val methods = publicApiMethods(dataCallFile)
        // The mapper is `private`: a top-level `internal fun` keeps its plain name in the bytecode (only class
        // members get the mangled `name$module`), so reflection could not tell it from public API. This pins
        // the list so a new public (or internal) function cannot appear unnoticed.
        assertEquals(listOf("dataCall"), methods.map { it.name })
        val dataCall = methods.single { it.name == "dataCall" }
        assertTrue(isSuspend(dataCall))
        assertEquals(DataResult::class.java, rawClass(suspendResultType(dataCall)))
    }
}
