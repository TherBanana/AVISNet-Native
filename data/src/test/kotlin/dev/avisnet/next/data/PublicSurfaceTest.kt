package dev.avisnet.next.data

import dev.avisnet.next.protocol.AvisClient
import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.SaltedPassword
import java.lang.reflect.GenericArrayType
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.TypeVariable
import java.lang.reflect.WildcardType
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What `:app` can reach through the PUBLIC surface of the data layer (review of Task 8, I2). The credentials of the donor
 * (`Credentials`, the `saltedPassword`) and the means to sign a request (`AvisClient`, `ProvinceClients`, `SessionManager`,
 * `SignedAccess`) must stay inside the layer: whoever holds them can send any request, `PrenotaOrario` included, with every
 * switch off. `Session` and `Credentials` are public only because `SessionStore` (implemented by `:app`) has to save them.
 *
 * Reflection cannot tell `internal` from `public` (both are public in the bytecode), so "internal" is guarded in the source
 * text (`TestHygieneTest`) and by the compiler (a public member cannot expose an internal type). This class guards the
 * other half: nothing that `:app` can call RETURNS one of these types, directly or through anything it returns.
 */
class PublicSurfaceTest {
    /** The types that carry the right to sign: no public member reachable from the layer may hand one out. */
    private val forbidden: Set<Class<*>> = setOf(
        Session::class.java,
        Credentials::class.java,
        SaltedPassword::class.java,
        AvisClient::class.java,
        ProvinceClients::class.java,
        SessionManager::class.java,
        SignedAccess::class.java,
        Signed::class.java,
    )

    private class Walk(val leaks: List<String>, val visited: Set<Class<*>>)

    /** The classes named by [type], through type arguments, wildcards, arrays and type variables' bounds. */
    private fun classesOf(type: Type): List<Class<*>> = when (type) {
        is Class<*> -> if (type.isArray) classesOf(type.componentType) else listOf(type)
        is ParameterizedType -> classesOf(type.rawType) + type.actualTypeArguments.flatMap { classesOf(it) }
        is WildcardType -> (type.upperBounds + type.lowerBounds).flatMap { classesOf(it) }
        is GenericArrayType -> classesOf(type.genericComponentType)
        is TypeVariable<*> -> type.bounds.flatMap { classesOf(it) }
        else -> emptyList()
    }

    /**
     * Walks the public surface of [roots] and of everything they return: for every public method (the real result type of a
     * `suspend fun` included) and public field, the types of the result are checked against [forbidden]; classes of
     * `dev.avisnet.next.*` that are returned are walked in turn. Empty `leaks` means all fine.
     */
    private fun walk(roots: List<Class<*>>): Walk {
        val visited = LinkedHashSet<Class<*>>()
        val queue = ArrayDeque(roots)
        val leaks = mutableListOf<String>()
        while (queue.isNotEmpty()) {
            val cls = queue.removeFirst()
            if (!visited.add(cls)) continue
            val results = mutableListOf<Pair<String, Type>>()
            for (method in cls.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }) {
                val type = if (isSuspend(method)) suspendResultType(method) else method.genericReturnType
                results += "${cls.simpleName}.${method.name}" to type
            }
            for (field in cls.declaredFields.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }) {
                results += "${cls.simpleName}.${field.name}" to field.genericType
            }
            for ((where, type) in results) {
                for (reached in classesOf(type)) {
                    if (reached in forbidden) leaks += "$where hands out ${reached.simpleName}"
                    else if (reached.name.startsWith("dev.avisnet.next.")) queue.addLast(reached)
                }
            }
            if (cls.isSealed) cls.permittedSubclasses.forEach { queue.addLast(it) }
        }
        return Walk(leaks.distinct(), visited)
    }

    // --- Self-tests of the guard, on fake classes -----------------------------------------------------------

    private class Inner {
        fun client(): AvisClient = error("fake")
    }

    private class Holder {
        val inner: Inner = Inner()
    }

    private class LeakDirect {
        suspend fun session(): DataResult<Session?> = DataResult.Success(null)
    }

    private class LeakGetter {
        fun credentials(): Credentials = error("fake")
    }

    private class LeakNested {
        fun all(): List<Map<String, AvisClient>> = emptyList()
    }

    private class LeakArray {
        fun many(): Array<Credentials> = emptyArray()
    }

    private class LeakTransitive {
        fun holder(): Holder = Holder()
    }

    private class LeakInternalType {
        fun manager(): SessionManager = error("fake")
    }

    private class Clean {
        suspend fun text(): DataResult<String> = DataResult.Success("x")

        fun numbers(): List<Int> = emptyList()

        fun province(): SelectedProvince = error("fake")
    }

    @Test
    fun the_surface_guard_fails_on_a_fake_class_that_hands_out_a_signing_type() {
        assertEquals(listOf("LeakDirect.session hands out Session"), walk(listOf(LeakDirect::class.java)).leaks)
        assertEquals(listOf("LeakGetter.credentials hands out Credentials"), walk(listOf(LeakGetter::class.java)).leaks)
        assertEquals(listOf("LeakNested.all hands out AvisClient"), walk(listOf(LeakNested::class.java)).leaks)
        assertEquals(listOf("LeakArray.many hands out Credentials"), walk(listOf(LeakArray::class.java)).leaks)
        assertEquals(listOf("Inner.client hands out AvisClient"), walk(listOf(LeakTransitive::class.java)).leaks, "through what it returns")
        assertEquals(listOf("LeakInternalType.manager hands out SessionManager"), walk(listOf(LeakInternalType::class.java)).leaks)
    }

    @Test
    fun the_surface_guard_passes_a_clean_fake_class_and_is_not_vacuous() {
        val clean = walk(listOf(Clean::class.java))
        assertEquals(emptyList(), clean.leaks)
        assertTrue(SelectedProvince::class.java in clean.visited, "it walked into what the class returns")
    }

    // --- The real surface ---------------------------------------------------------------------------------

    private val repositories: List<Class<*>> = listOf(
        AuthRepository::class.java,
        ProvinceRepository::class.java,
        DonorRepository::class.java,
        AppointmentRepository::class.java,
        DonationRepository::class.java,
        ExamRepository::class.java,
        MembershipRepository::class.java,
        FormRepository::class.java,
        NotificationRepository::class.java,
        BookingRepository::class.java,
        DeviceRepository::class.java,
        ChoiceRepository::class.java,
    )

    @Test
    fun no_public_member_of_the_layer_or_its_repositories_hands_out_credentials_or_a_signing_means() {
        val result = walk(listOf(DataLayer::class.java) + repositories)

        assertEquals(emptyList(), result.leaks)
        // Not vacuous: the walk really went through the layer, every repository and what they return.
        for (cls in listOf(DataLayer::class.java) + repositories + listOf(DataResult::class.java, DataError::class.java, SelectedProvince::class.java)) {
            assertTrue(cls in result.visited, "${cls.simpleName} was not walked")
        }
    }

    @Test
    fun the_layer_alone_reaches_every_repository() {
        // `:app` only holds a DataLayer: starting from it alone must reach (and so check) the same classes.
        val fromLayer = walk(listOf(DataLayer::class.java))

        assertEquals(emptyList(), fromLayer.leaks)
        for (cls in repositories) assertTrue(cls in fromLayer.visited, "${cls.simpleName} is not reachable from DataLayer")
    }

    // --- A simulated `:app`: a session exists, what can it get out of the layer? ------------------------------------

    /** Every credential or signing object, and every text that would be one, found in the object graph of [root]. */
    private fun deepLeaks(root: Any?, texts: List<String>): List<String> {
        val seen = IdentityHashMap<Any, Boolean>()
        val found = mutableListOf<String>()
        fun visit(value: Any?, path: String, depth: Int) {
            if (value == null || depth > 8 || seen.put(value, true) != null) return
            if (value is String) {
                if (texts.any { it in value }) found += "$path: a secret text"
                return
            }
            if (value::class.java in forbidden) found += "$path: ${value::class.java.simpleName}"
            if (value::class.java.name.startsWith("java.") || value::class.java.isEnum) {
                if (value is Iterable<*>) value.forEachIndexed { i, item -> visit(item, "$path[$i]", depth + 1) }
                return
            }
            for (field in value::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }) {
                field.isAccessible = true
                visit(field.get(value), "$path.${field.name}", depth + 1)
            }
        }
        visit(root, "root", 0)
        return found
    }

    @Test
    fun the_deep_scan_finds_a_session_and_a_secret_text() {
        // Self-test of the scan used below: the session of the tests holds both.
        val leaks = deepLeaks(readSession(), listOf(TEST_SALTED))
        assertTrue(leaks.any { it.endsWith("Session") }, "$leaks")
        assertTrue(leaks.any { it.endsWith("Credentials") }, "$leaks")
        assertTrue(leaks.any { it.endsWith("a secret text") }, "$leaks")
        assertEquals(emptyList(), deepLeaks(READ_PROVINCE, listOf(TEST_SALTED)))
    }

    @Test
    fun the_session_an_app_can_read_holds_neither_credentials_nor_the_saltedPassword_nor_the_donor_identity() = guarded {
        val layer = DataLayer(writesConfig(), FakeHttp(), InMemorySessionStore(readSession()), fixedClock(java.time.LocalDate.of(2026, 12, 19)))

        val current = (layer.auth.currentSession() as DataResult.Success).value

        assertTrue(current != null, "a session was saved")
        assertEquals(emptyList(), deepLeaks(current, listOf(TEST_SALTED, "12|3456", "3456")))
        assertEquals("SessionInfo(***)", current.toString())
        assertFalse(current.toString().contains(TEST_SALTED))
    }
}
