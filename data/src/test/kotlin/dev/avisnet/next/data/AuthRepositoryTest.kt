package dev.avisnet.next.data

import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.DonorIdentity
import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.PersonalData
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceServer
import dev.avisnet.next.protocol.TransportException
import java.lang.reflect.Modifier
import java.time.LocalDate
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Optional
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive

private fun <T> DataResult<T>.value(): T = when (this) {
    is DataResult.Success -> value // a null is a legitimate value (no session)
    is DataResult.Failure -> fail("expected a success, got $this")
}

private fun DataResult<*>.error(): DataError = (this as? DataResult.Failure)?.error ?: fail("expected a failure, got $this")

/**
 * Every concurrency test follows the technique of the plan (single-threaded `runTest`): the response is held by a
 * [Gate], the caller is started with `async` + `runCurrent()`, the test asserts that ONE request is in flight and
 * nobody has finished, then the second operation is called (it must come back at once with
 * [DataError.AlreadyInProgress] and no request), then the gate is opened. Removing the lock turns these tests red
 * (see the report of the task).
 *
 * The PIN of the tests is a trap text: it is sent to the fake server (it must travel) and it must be nowhere else.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthRepositoryTest {
    private companion object {
        const val TRACKER = "https://example.test/tracker.json"
        const val ROOT = "https://example.test/avis"
        const val ROOT_B = "https://example.test/avis-b"
        const val INSTALLED = 1046
        const val PIN = "PIN-4827-TRAP"
        const val PHONE = "3331234567"
        const val EMAIL = "m@x.it"
        const val STORE_TRAP = "STORE-TRAP-5519"

        val SELECTED = SelectedProvince("12", ROOT)
        val SERVER = ProvinceServer(ROOT)
        val PERSON = PersonalData("Mario", "Rossi", LocalDate.of(1980, 1, 31))
        val PHONE_CONTACT = Contact.Phone(PHONE)

        /** Everything personal or secret that a test puts in: none of it may show up in a `toString()` or in the state. */
        val SECRETS = listOf(PIN, PHONE, EMAIL, "Mario", "Rossi", "19800131", "SALTED", TEST_SALTED, "12|3456", STORE_TRAP)

        fun handshakeUrl(root: String = ROOT): String = ProvinceServer(root).serviceUrl("HandshakeWS", "Handshake")

        val TIMESTAMP_URL: String = SERVER.serviceUrl("LoginWS", "GetTimestamp")
    }

    private enum class Op(val method: String) {
        REQUEST_PIN("CreaUtente"),
        LOGIN("AvisNetMobileLogin"),
        SHORT_LOGIN("AvisNetMobileShortLogin"),
    }

    private fun Op.url(root: String = ROOT): String = ProvinceServer(root).serviceUrl("LoginWS", method)

    private fun Op.okBody(): String = if (this == Op.REQUEST_PIN) simpleReply(ok = true, warning = "12|3456") else loginReply()

    /** A store whose calls fail on demand; the message of its exception is a trap that must never come out. */
    private class FlakyStore(val inner: InMemorySessionStore = InMemorySessionStore()) : SessionStore {
        var failLoad = false
        var failSave = false
        var failClear = false

        private fun boom(): Nothing = throw IllegalStateException("store failure $STORE_TRAP $PIN")

        override suspend fun load(): Session? = if (failLoad) boom() else inner.load()

        override suspend fun save(session: Session) {
            if (failSave) boom()
            inner.save(session)
        }

        override suspend fun clear() {
            if (failClear) boom()
            inner.clear()
        }
    }

    private class Env(val store: SessionStore = InMemorySessionStore(), installed: Int = INSTALLED) {
        val http = FakeHttp()
        val clock = MutableClock()
        val clients = ProvinceClients(http, clock = clock)
        val provinces = ProvinceRepository(http, clients, DataConfig(TRACKER, installed), clock)
        val sessions = SessionManager(store)
        val repo = AuthRepository(provinces, clients, sessions)

        /** The handshake of [root] is in the cache, as after the donor picked the province. */
        suspend fun primeHandshake(root: String = ROOT, body: String = handshakeReply()) {
            http.enqueue(handshakeUrl(root), body)
            provinces.config(SelectedProvince("12", root)).value()
        }

        suspend fun run(op: Op, pin: String = PIN, province: SelectedProvince = SELECTED): DataResult<Unit> = when (op) {
            Op.REQUEST_PIN -> repo.requestPin(province, PERSON, PHONE_CONTACT)
            Op.LOGIN -> repo.login(province, PERSON, PHONE_CONTACT, pin)
            Op.SHORT_LOGIN -> repo.shortLogin(province, PHONE_CONTACT, pin)
        }
    }

    /**
     * `runTest` with a wall-clock timeout: a regression that makes a call wait for ever (a lock that is not released,
     * a call that cannot be cancelled) FAILS the test instead of blocking the build.
     */
    private fun guarded(body: suspend TestScope.() -> Unit): TestResult = runTest(timeout = 30.seconds, testBody = body)

    private fun province(root: String = ROOT, license: Int = 1) =
        Province(id = "12", name = "Avis Test", localizedNames = emptyMap(), webServiceRoot = root, licenseStatus = license)

    private fun session(root: String = ROOT_B, salted: String = "OLD-SALTED") =
        Session(SelectedProvince("99", root), dev.avisnet.next.protocol.Credentials(DonorIdentity("99", "0001"), salted))

    private fun failure(error: DataError) = DataResult.Failure(error)

    private fun assertNoSecret(label: String, text: String) {
        for (secret in SECRETS) assertFalse(secret in text, "$label shows '$secret': $text")
    }

    // --- The state graph walker (the guard that "the PIN is in no state") ---------------------

    private val ownPrefixes = listOf("dev.avisnet.next.", "kotlinx.serialization.json.")

    /**
     * Where one of [needles] shows up as text in the objects reachable from [root]: it follows the fields of the
     * project's own classes (and of kotlinx.serialization's tree), the items of collections and maps and the
     * elements of arrays. It does NOT enter an [HttpPort]: the transport (here the fake) is where a request body,
     * PIN included, legitimately goes. Each entry reads `Holder.field` (or `[]`/`{}` for a collection).
     */
    private fun leaksIn(root: Any?, needles: Collection<String>): List<String> {
        val seen: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
        val found = mutableListOf<String>()

        fun visit(value: Any?, where: String) {
            when {
                value == null || value is Number || value is Boolean || value is Char || value is Enum<*> || value is Class<*> -> return
                value is HttpPort -> return
                !seen.add(value) -> return
                value is CharSequence -> if (needles.any { it in value }) found += where
                value is Iterable<*> -> value.forEach { visit(it, "$where[]") }
                value is Map<*, *> -> value.forEach { (k, v) ->
                    visit(k, "$where{key}")
                    visit(v, "$where{value}")
                }
                value is Array<*> -> value.forEach { visit(it, "$where[]") }
                value is CharArray -> if (needles.any { it in String(value) }) found += where
                value is ByteArray -> if (needles.any { it in String(value, Charsets.UTF_8) }) found += where
                value is Pair<*, *> -> {
                    visit(value.first, "$where.first")
                    visit(value.second, "$where.second")
                }
                value is Triple<*, *, *> -> {
                    visit(value.first, "$where.first")
                    visit(value.second, "$where.second")
                    visit(value.third, "$where.third")
                }
                value is AtomicReference<*> -> visit(value.get(), "$where.get")
                value is Optional<*> -> visit(value.orElse(null), "$where.get")
                value is Result<*> -> visit(value.getOrNull(), "$where.value")
                // An initialized lazy is read; one that is not is NOT forced (that would run code of the object).
                value is Lazy<*> -> if (value.isInitialized()) visit(value.value, "$where.value")
                // A sequence can only be read by consuming it: it is reported as such instead of being walked.
                value is Sequence<*> -> found += "$where(Sequence)"
                ownPrefixes.any { value.javaClass.name.startsWith(it) } -> {
                    var cls: Class<*>? = value.javaClass
                    while (cls != null && cls != Any::class.java) {
                        for (field in cls.declaredFields) {
                            if (Modifier.isStatic(field.modifiers)) continue
                            field.isAccessible = true
                            visit(field.get(value), "${cls.simpleName}.${field.name}")
                        }
                        cls = cls.superclass
                    }
                }
            }
        }
        visit(root, "root")
        return found
    }

    private class WalkerInner(val text: String)

    private class WalkerHolder(val items: List<Any>, val byName: Map<String, Any>, val port: HttpPort?, val plain: String)

    @Test
    fun the_state_walker_finds_a_planted_text_and_stops_at_the_transport() {
        val needle = listOf("TRAP")
        // Nested in a list, in a map value, in a map key, in an array, in a longer text.
        assertEquals(listOf("WalkerInner.text"), leaksIn(WalkerHolder(listOf(WalkerInner("xx TRAP xx")), emptyMap(), null, "clean"), needle))
        assertEquals(listOf("WalkerInner.text"), leaksIn(WalkerHolder(emptyList(), mapOf("k" to WalkerInner("TRAP")), null, "clean"), needle))
        assertEquals(listOf("WalkerHolder.byName{key}"), leaksIn(WalkerHolder(emptyList(), mapOf("TRAP" to 1), null, "clean"), needle))
        assertEquals(listOf("root[]"), leaksIn(arrayOf("a", "TRAP"), needle))
        assertEquals(listOf("WalkerHolder.items[][]"), leaksIn(WalkerHolder(listOf(listOf("TRAP")), emptyMap(), null, "clean"), needle))
        assertEquals(listOf("WalkerHolder.plain"), leaksIn(WalkerHolder(emptyList(), emptyMap(), null, "a TRAP"), needle))
        // Wrappers and arrays that are not collections.
        assertEquals(listOf("root"), leaksIn("xx TRAP xx".toCharArray(), needle))
        assertEquals(listOf("root"), leaksIn("xx TRAP xx".toByteArray(Charsets.UTF_8), needle))
        assertEquals(listOf("root.second"), leaksIn(Pair("a", "TRAP"), needle))
        assertEquals(listOf("root.third"), leaksIn(Triple("a", "b", "TRAP"), needle))
        assertEquals(listOf("root.get"), leaksIn(AtomicReference("TRAP"), needle))
        assertEquals(listOf("root.get"), leaksIn(Optional.of("TRAP"), needle))
        assertEquals(listOf("root.value"), leaksIn(Result.success("TRAP"), needle))
        assertEquals(listOf("root.value"), leaksIn(lazyOf("TRAP"), needle))
        assertEquals(listOf("WalkerHolder.items[].second"), leaksIn(WalkerHolder(listOf(Pair(1, "TRAP")), emptyMap(), null, "clean"), needle))
        assertEquals(listOf("root(Sequence)"), leaksIn(sequenceOf("TRAP"), needle))
        var forced = false
        assertEquals(emptyList(), leaksIn(lazy { forced = true; "TRAP" }, needle))
        assertFalse(forced, "an uninitialized lazy is not forced")
        assertEquals(emptyList(), leaksIn(Pair("a", Optional.empty<String>()), needle))
        assertEquals(emptyList(), leaksIn(charArrayOf('a'), needle))
        // Nothing planted, nothing found; a cycle does not loop; null is fine.
        assertEquals(emptyList(), leaksIn(WalkerHolder(emptyList(), emptyMap(), null, "clean"), needle))
        val cyclic = mutableListOf<Any>()
        cyclic.add(cyclic)
        assertEquals(emptyList(), leaksIn(cyclic, needle))
        assertEquals(emptyList(), leaksIn(null, needle))
        // The transport legitimately holds the request body: it is not entered.
        val http = FakeHttp()
        http.fallback = { "ok" }
        kotlinx.coroutines.runBlocking { http.post("https://example.test/x", "body with TRAP") }
        assertEquals(emptyList(), leaksIn(WalkerHolder(emptyList(), emptyMap(), http, "clean"), needle))
    }

    // ======================================================================================
    // Login: what it saves, what it returns
    // ======================================================================================

    @Test
    fun shortLogin_success_saves_the_session_and_returns_Unit() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply("12|3456|SALTED|Mario|Rossi|19800131"))

        val result = env.repo.shortLogin(SELECTED, PHONE_CONTACT, PIN)

        assertEquals(DataResult.Success(Unit), result)
        val session = env.sessions.current() ?: fail("no session")
        assertEquals(SELECTED, session.province)
        assertEquals("SALTED", session.credentials.saltedPassword)
        assertEquals(DonorIdentity("12", "3456"), session.credentials.identity)
        assertEquals(1, store.saveCount)
        assertEquals(session, store.load())
        // The profile of the reply (name, surname, date) does not come out of the repository.
        for (text in listOf("Mario", "Rossi", "19800131")) {
            assertFalse(text in result.toString(), "the result prints '$text'")
            assertFalse(text in result.value().toString(), "the value prints '$text'")
        }
        assertEquals(Unit, result.value())
    }

    @Test
    fun shortLogin_sends_the_contact_and_the_pin_to_the_short_login_endpoint() = guarded {
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply())

        env.repo.shortLogin(SELECTED, Contact.Email(EMAIL), PIN).value()

        val call = env.http.callsTo(Op.SHORT_LOGIN.url()).single()
        assertEquals("POST", call.method)
        val fields = sentFields(call)
        assertEquals(PIN, fields.getValue("PIN").jsonPrimitive.content, "the PIN must travel to the server")
        assertEquals(EMAIL, fields.getValue("Mail").jsonPrimitive.content)
    }

    @Test
    fun login_success_saves_the_session() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.LOGIN.url(), loginReply("12|3456|SALTED"))

        val result = env.repo.login(SELECTED, PERSON, PHONE_CONTACT, PIN)

        assertEquals(DataResult.Success(Unit), result)
        val session = store.load() ?: fail("no session in the store")
        assertEquals(SELECTED, session.province)
        assertEquals("SALTED", session.credentials.saltedPassword)
        assertEquals(DonorIdentity("12", "3456"), session.credentials.identity)
        val fields = sentFields(env.http.callsTo(Op.LOGIN.url()).single())
        assertEquals(PIN, fields.getValue("PIN").jsonPrimitive.content)
        assertEquals("Mario", fields.getValue("Nome").jsonPrimitive.content)
        assertEquals("19800131", fields.getValue("DataNascita").jsonPrimitive.content)
    }

    @Test
    fun pin_is_never_stored() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply())
        env.http.enqueue(Op.LOGIN.url(), simpleReply(ok = false, error = "PIN errato"))
        env.http.enqueue(Op.LOGIN.url()) { throw IllegalStateException("hostile $PIN") }

        val ok = env.run(Op.SHORT_LOGIN)
        val wrong = env.run(Op.LOGIN)
        val hostile = env.run(Op.LOGIN)

        // The PIN did travel (the assertions below are not vacuous), once per attempt.
        assertEquals(3, env.http.calls.count { PIN in it.body })
        val session = env.sessions.current() ?: fail("no session")
        // Not in the session, in the store, in the manager, in the repository (provinces and clients included),
        // in the results, in their toString.
        for ((name, root) in listOf("session" to session, "store" to store, "sessions" to env.sessions, "repo" to env.repo, "ok" to ok, "wrong" to wrong, "hostile" to hostile)) {
            assertEquals(emptyList(), leaksIn(root, listOf(PIN)), "the PIN is reachable from the $name")
            assertFalse(PIN in root.toString(), "toString of the $name prints the PIN")
        }
        assertNoSecret("Session", session.toString())
        assertEquals("Session(***)", session.toString())
        // The contact, the name and the date are not kept either.
        for (name in listOf("session" to session, "store" to store, "repo" to env.repo)) {
            assertEquals(emptyList(), leaksIn(name.second, listOf(PHONE, EMAIL, "Mario", "Rossi", "19800131")), "personal text reachable from the ${name.first}")
        }
    }

    // ======================================================================================
    // Login: refusals, and what a refusal leaves behind
    // ======================================================================================

    @Test
    fun wrong_pin_is_LoginRejected_with_server_text_and_no_session() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.SHORT_LOGIN.url(), simpleReply(ok = false, error = "PIN errato"))

        val result = env.repo.shortLogin(SELECTED, PHONE_CONTACT, PIN)

        assertEquals(failure(DataError.LoginRejected("PIN errato")), result)
        assertNull(env.sessions.current())
        assertEquals(0, store.saveCount)
        assertNull(store.load())
    }

    @Test
    fun a_refusal_without_text_is_LoginRejected_without_text() = guarded {
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.LOGIN.url(), simpleReply(ok = false))

        assertEquals(failure(DataError.LoginRejected(null)), env.repo.login(SELECTED, PERSON, PHONE_CONTACT, PIN))
    }

    @Test
    fun an_incomplete_login_reply_is_ProtocolChanged_and_leaves_no_session() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply("12|3456"))

        assertEquals(failure(DataError.ProtocolChanged), env.repo.shortLogin(SELECTED, PHONE_CONTACT, PIN))
        assertEquals(0, store.saveCount)
        assertNull(env.sessions.current())
    }

    @Test
    fun a_failed_login_does_not_delete_an_existing_session() = guarded {
        // login AND shortLogin: after an expired session the user types the PIN into shortLogin, and a wrong PIN
        // must not cost the donor the identity and the saltedPassword that are still on the device.
        for (op in listOf(Op.LOGIN, Op.SHORT_LOGIN)) {
            val old = session()
            // Four ways to fail: a refusal, a transport failure, an incomplete reply, a store that cannot save.
            val flaky = FlakyStore(InMemorySessionStore(old))
            val env = Env(flaky)
            env.primeHandshake()
            env.http.enqueue(op.url(), simpleReply(ok = false, error = "PIN errato"))
            env.http.enqueueFailure(op.url(), TransportException(null, "https://example.test/avis/x"))
            env.http.enqueue(op.url(), loginReply("12"))
            env.http.enqueue(op.url(), loginReply())

            val results = mutableListOf<DataResult<Unit>>()
            results += env.run(op)
            results += env.run(op)
            results += env.run(op)
            flaky.failSave = true
            results += env.run(op)

            assertEquals(
                listOf<DataResult<Unit>>(
                    failure(DataError.LoginRejected("PIN errato")),
                    failure(DataError.Offline),
                    failure(DataError.ProtocolChanged),
                    failure(DataError.Unknown("IllegalStateException")),
                ),
                results,
                op.name,
            )
            assertEquals(old, env.sessions.current(), "${op.name}: the session in memory is the old one")
            assertEquals(old, flaky.inner.load(), "${op.name}: the stored session is the old one")
            assertEquals(0, flaky.inner.clearCount, "${op.name}: a failed login clears nothing")
            assertEquals(0, flaky.inner.saveCount, "${op.name}: and saves nothing")
        }
    }

    @Test
    fun a_successful_login_replaces_a_previous_session_silently() = guarded {
        for (op in listOf(Op.LOGIN, Op.SHORT_LOGIN)) {
            val store = InMemorySessionStore(session(ROOT_B))
            val env = Env(store)
            env.primeHandshake()
            env.http.enqueue(op.url(), loginReply("12|3456|SALTED"))

            env.run(op).value()

            assertEquals(SELECTED, env.sessions.current()?.province, op.name)
            assertEquals("SALTED", store.load()?.credentials?.saltedPassword, op.name)
            assertEquals(1, store.saveCount, op.name)
            assertEquals(0, store.clearCount, "${op.name}: replaced by a save, not by a clear followed by a save")
        }
    }

    @Test
    fun store_failure_on_save_is_Unknown_and_leaves_no_session() = guarded {
        val flaky = FlakyStore().also { it.failSave = true }
        val env = Env(flaky)
        env.primeHandshake()
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply())

        val result = env.repo.shortLogin(SELECTED, PHONE_CONTACT, PIN)

        assertEquals(failure(DataError.Unknown("IllegalStateException")), result)
        assertNull(env.sessions.current(), "nothing in memory")
        assertNull(flaky.inner.load(), "nothing in the store")
        assertNoSecret("result", result.toString())
        assertEquals(emptyList(), leaksIn(result, listOf(STORE_TRAP, PIN)))
    }

    @Test
    fun a_session_is_saved_only_after_the_server_said_ok() = guarded {
        // The store is asked to save only when the reply is a success: a store that counts proves the order.
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.LOGIN.url()) {
            assertEquals(0, store.saveCount, "nothing is saved before the reply")
            loginReply()
        }

        env.repo.login(SELECTED, PERSON, PHONE_CONTACT, PIN).value()

        assertEquals(1, store.saveCount)
    }

    // ======================================================================================
    // Login: requests (never retried, never calibrated)
    // ======================================================================================

    @Test
    fun login_is_never_retried() = guarded {
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.SHORT_LOGIN.url(), simpleReply(ok = false, error = "PIN errato"))

        val result = env.repo.shortLogin(SELECTED, PHONE_CONTACT, PIN)

        assertIs<DataResult.Failure>(result)
        assertEquals(1, env.http.callsTo(Op.SHORT_LOGIN.url()).size)
        assertEquals(0, env.http.callsTo(TIMESTAMP_URL).size)
        assertEquals(2, env.http.calls.size, "handshake + one login, nothing else")
    }

    @Test
    fun login_does_not_calibrate_the_clock() = guarded {
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.LOGIN.url(), loginReply())
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply())
        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = true))

        env.run(Op.LOGIN).value()
        env.run(Op.SHORT_LOGIN).value()
        env.run(Op.REQUEST_PIN).value()

        assertEquals(0, env.http.callsTo(TIMESTAMP_URL).size)
        assertEquals(listOf(handshakeUrl(), Op.LOGIN.url(), Op.SHORT_LOGIN.url(), Op.REQUEST_PIN.url()), env.http.calls.map { it.url })
    }

    @Test
    fun no_automatic_retry_on_transport_failure_at_login() = guarded {
        for (op in listOf(Op.LOGIN, Op.SHORT_LOGIN, Op.REQUEST_PIN)) {
            val env = Env()
            env.primeHandshake()
            env.http.enqueueFailure(op.url(), TransportException(null, "https://example.test/avis/x"))

            assertEquals(failure(DataError.Offline), env.run(op), op.name)

            assertEquals(1, env.http.callsTo(op.url()).size, "${op.name}: exactly one request, no second one")
            assertEquals(0, env.http.callsTo(TIMESTAMP_URL).size, op.name)
            // The next request is an explicit tap of the user, and it is a new one.
            env.http.enqueue(op.url(), op.okBody())
            env.run(op).value()
            assertEquals(2, env.http.callsTo(op.url()).size, op.name)
        }
    }

    @Test
    fun transport_failures_map() = guarded {
        val message = "https://example.test/avis/LoginWS.asmx/x?pin=$PIN"
        val cases = listOf(
            TransportException(null, message, dev.avisnet.next.data.TransportFailure(TransportFailureKind.TIMEOUT)) to DataError.Timeout,
            TransportException(500, message, dev.avisnet.next.data.TransportFailure(TransportFailureKind.HTTP_STATUS)) to DataError.ServerUnavailable(500),
            TransportException(null, message, dev.avisnet.next.data.TransportFailure(TransportFailureKind.NETWORK)) to DataError.Offline,
            // A port that is not ours: only the status is known; the cause (with the PIN in its text) is never read.
            TransportException(503, message, RuntimeException(PIN)) to DataError.ServerUnavailable(503),
            TransportException(null, message, RuntimeException(PIN)) to DataError.Offline,
        )
        for (op in Op.entries) {
            for ((exception, expected) in cases) {
                val env = Env()
                env.primeHandshake()
                env.http.enqueueFailure(op.url(), exception)

                val result = env.run(op)

                assertEquals(failure(expected), result, "${op.name} $expected")
                assertNoSecret("${op.name} $expected", result.toString())
                assertEquals(1, env.http.callsTo(op.url()).size, "${op.name} $expected: one request")
                assertNull(env.sessions.current())
            }
        }
    }

    @Test
    fun an_unexpected_exception_is_Unknown_with_the_class_name_only() = guarded {
        for (op in Op.entries) {
            val env = Env()
            env.primeHandshake()
            env.http.enqueueFailure(op.url(), IllegalStateException("boom $PIN $PHONE", RuntimeException(PIN)))

            val result = env.run(op)

            assertEquals(failure(DataError.Unknown("IllegalStateException")), result, op.name)
            assertNoSecret(op.name, result.toString())
            assertEquals(emptyList(), leaksIn(result, SECRETS), op.name)
            assertEquals(emptyList(), leaksIn(env.repo, listOf(PIN)), op.name)
        }
    }

    // ======================================================================================
    // Login: the province is checked first
    // ======================================================================================

    @Test
    fun login_is_blocked_when_the_province_is_disabled() = guarded {
        for (op in Op.entries) {
            val env = Env()
            env.http.enqueue(handshakeUrl(), handshakeReply(provinceStatus = "0"))

            val result = env.run(op)

            assertEquals(failure(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED)), result, op.name)
            assertEquals(0, env.http.callsTo(op.url()).size, "${op.name}: no request at the login endpoint")
            assertEquals(listOf(handshakeUrl()), env.http.calls.map { it.url }, op.name)
            assertNull(env.sessions.current())
        }
    }

    @Test
    fun update_required_blocks_login() = guarded {
        for (op in Op.entries) {
            val env = Env()
            env.http.enqueue(handshakeUrl(), handshakeReply(flags = mapOf("AppMinimumVersion" to "2000")))

            assertEquals(failure(DataError.UpdateRequired(2000)), env.run(op), op.name)

            assertEquals(0, env.http.callsTo(op.url()).size, op.name)
        }
    }

    @Test
    fun a_failure_of_the_handshake_is_not_reported_as_a_wrong_pin() = guarded {
        val env = Env()
        env.http.enqueue(handshakeUrl(), handshakeBaseError("guasto"))
        env.http.enqueueFailure(handshakeUrl(), TransportException(null, "https://example.test/avis/x"))

        assertEquals(failure(DataError.ServerMessage("guasto")), env.run(Op.LOGIN))
        assertEquals(failure(DataError.Offline), env.run(Op.SHORT_LOGIN))
        assertEquals(0, env.http.callsTo(Op.LOGIN.url()).size + env.http.callsTo(Op.SHORT_LOGIN.url()).size)
    }

    @Test
    fun login_uses_the_cached_handshake() = guarded {
        val env = Env()
        env.http.enqueue(handshakeUrl(), handshakeReply())
        env.provinces.select(province()).value()
        env.http.enqueue(Op.LOGIN.url(), loginReply())
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply())
        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = true))

        env.run(Op.LOGIN).value()
        env.run(Op.SHORT_LOGIN).value()
        env.run(Op.REQUEST_PIN).value()

        assertEquals(1, env.http.callsTo(handshakeUrl()).size, "the handshake of select() is reused")
    }

    @Test
    fun a_cold_cache_does_the_handshake_first_and_then_the_login() = guarded {
        val env = Env()
        env.http.enqueue(handshakeUrl(), handshakeReply())
        env.http.enqueue(Op.LOGIN.url(), loginReply())

        env.run(Op.LOGIN).value()

        assertEquals(listOf(handshakeUrl(), Op.LOGIN.url()), env.http.calls.map { it.url })
    }

    // ======================================================================================
    // Requesting a PIN
    // ======================================================================================

    @Test
    fun requestPin_success_returns_Unit() = guarded {
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = true, warning = "12|3456"))

        val result = env.repo.requestPin(SELECTED, PERSON, PHONE_CONTACT)

        assertEquals(DataResult.Success(Unit), result)
        val fields = sentFields(env.http.callsTo(Op.REQUEST_PIN.url()).single())
        assertEquals(PHONE, fields.getValue("Cellulare").jsonPrimitive.content)
        assertEquals("", fields.getValue("Mail").jsonPrimitive.content, "the unused contact is an empty string for CreaUtente")
        assertEquals("Mario", fields.getValue("Nome").jsonPrimitive.content)
        assertFalse("PIN" in fields, "a PIN request carries no PIN")
        assertNoSecret("result", result.toString())
    }

    @Test
    fun requestPin_application_error_is_ServerMessage() = guarded {
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = false, error = "Dati non corretti"))

        val result = env.repo.requestPin(SELECTED, PERSON, PHONE_CONTACT)

        // Not LoginRejected: asking for a PIN is not a login attempt.
        assertEquals(failure(DataError.ServerMessage("Dati non corretti")), result)
        assertEquals(1, env.http.callsTo(Op.REQUEST_PIN.url()).size)
    }

    @Test
    fun requestPin_does_not_save_a_session() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = true, warning = "12|3456|$TEST_SALTED"))

        env.repo.requestPin(SELECTED, PERSON, Contact.Email(EMAIL)).value()

        assertEquals(0, store.saveCount)
        assertEquals(0, store.clearCount)
        assertNull(env.sessions.current())
    }

    // ======================================================================================
    // Concurrency: ONE access operation at a time (requestPin, login, shortLogin share one guard)
    // ======================================================================================

    private suspend fun TestScope.assertSecondIsRejected(first: Op, second: Op) {
        val label = "$first then $second"
        val env = Env()
        env.primeHandshake()
        val gate = env.http.enqueueGated(first.url(), first.okBody())

        val running = async { env.run(first) }
        runCurrent()
        assertEquals(1, env.http.callsTo(first.url()).size, "$label: one request in flight")
        assertFalse(running.isCompleted, "$label: the first has not finished")

        val before = env.http.calls.size
        val rejected = env.run(second)
        assertEquals(failure(DataError.AlreadyInProgress), rejected, label)
        assertEquals(before, env.http.calls.size, "$label: the rejected call made no request")
        assertFalse(running.isCompleted, "$label: the first is still waiting")

        gate.open()
        advanceUntilIdle()
        assertEquals(DataResult.Success(Unit), running.await(), label)
        assertEquals(before, env.http.calls.size, "$label: opening the gate makes no new request")

        // The guard is free again: a new operation goes through.
        env.http.enqueue(second.url(), second.okBody())
        assertEquals(DataResult.Success(Unit), env.run(second), "$label: after the end")
    }

    @Test
    fun second_concurrent_login_is_AlreadyInProgress_without_a_request() = guarded {
        assertSecondIsRejected(Op.LOGIN, Op.LOGIN)
        assertSecondIsRejected(Op.SHORT_LOGIN, Op.SHORT_LOGIN)
    }

    @Test
    fun second_concurrent_requestPin_is_AlreadyInProgress() = guarded {
        assertSecondIsRejected(Op.REQUEST_PIN, Op.REQUEST_PIN)
    }

    @Test
    fun login_while_requestPin_is_in_progress_is_AlreadyInProgress() = guarded {
        assertSecondIsRejected(Op.REQUEST_PIN, Op.LOGIN)
        assertSecondIsRejected(Op.REQUEST_PIN, Op.SHORT_LOGIN)
        assertSecondIsRejected(Op.LOGIN, Op.REQUEST_PIN)
        assertSecondIsRejected(Op.SHORT_LOGIN, Op.REQUEST_PIN)
    }

    @Test
    fun the_guard_is_one_for_all_the_pairs_of_operations() = guarded {
        for (first in Op.entries) for (second in Op.entries) assertSecondIsRejected(first, second)
    }

    @Test
    fun the_guard_also_covers_the_handshake_step() = guarded {
        for (first in Op.entries) {
            for (second in Op.entries) {
                val label = "$first then $second (handshake in flight)"
                val env = Env()
                val handshake = env.http.enqueueGated(handshakeUrl(), handshakeReply())
                val running = async { env.run(first) }
                runCurrent()
                assertEquals(1, env.http.callsTo(handshakeUrl()).size, label)

                assertEquals(failure(DataError.AlreadyInProgress), env.run(second), label)
                assertEquals(1, env.http.calls.size, "$label: still only the handshake")

                env.http.enqueue(first.url(), first.okBody())
                handshake.open()
                advanceUntilIdle()
                assertEquals(DataResult.Success(Unit), running.await(), label)
                assertEquals(listOf(handshakeUrl(), first.url()), env.http.calls.map { it.url }, label)
            }
        }
    }

    @Test
    fun the_guard_is_released_after_a_refusal_a_failure_and_a_blocked_province() = guarded {
        for (op in Op.entries) {
            val env = Env()
            // 1. a blocked province (the early return), 2. a refusal of the server, 3. a transport failure.
            env.http.enqueue(handshakeUrl(), handshakeReply(provinceStatus = "0"))
            assertIs<DataError.ProvinceDisabled>(env.run(op).error(), op.name)

            env.http.enqueue(handshakeUrl(), handshakeReply())
            env.http.enqueue(op.url(), simpleReply(ok = false, error = "no"))
            assertIs<DataResult.Failure>(env.run(op), op.name)

            env.http.enqueueFailure(op.url(), TransportException(null, "https://example.test/avis/x"))
            assertEquals(failure(DataError.Offline), env.run(op), op.name)

            env.http.enqueue(op.url(), op.okBody())
            assertEquals(DataResult.Success(Unit), env.run(op), "${op.name}: the guard was released each time")
        }
    }

    @Test
    fun the_guard_is_released_after_a_store_failure() = guarded {
        val flaky = FlakyStore().also { it.failSave = true }
        val env = Env(flaky)
        env.primeHandshake()
        env.http.enqueue(Op.LOGIN.url(), loginReply())
        assertEquals(failure(DataError.Unknown("IllegalStateException")), env.run(Op.LOGIN))

        flaky.failSave = false
        env.http.enqueue(Op.LOGIN.url(), loginReply())
        assertEquals(DataResult.Success(Unit), env.run(Op.LOGIN))
        assertEquals(SELECTED, env.sessions.current()?.province)
    }

    @Test
    fun login_guard_is_released_after_failure_and_cancellation() = guarded {
        for (op in Op.entries) {
            val store = InMemorySessionStore()
            val env = Env(store)
            env.primeHandshake()
            val gate = env.http.enqueueGated(op.url(), op.okBody())
            // `launch` and an `outcome` variable, not `async`: what matters is what the repository RETURNS when it is
            // cancelled (nothing), not whether the job ends up cancelled (it does, whatever the body returns). The call
            // runs in `backgroundScope`, which the test does not wait for: if the call could not be cancelled the test
            // would FAIL on the assertions below instead of waiting for it for ever.
            var outcome: DataResult<Unit>? = null
            val running = backgroundScope.launch { outcome = env.run(op) }
            runCurrent()
            assertEquals(1, env.http.callsTo(op.url()).size, op.name)

            running.cancel()
            runCurrent()

            assertTrue(running.isCompleted, "${op.name}: the cancellation ends the call (it does not go on in the background)")
            assertNull(outcome, "${op.name}: a cancelled call returns nothing, not a Failure that nobody reads")
            // The request that was in flight is answered later: nothing happens with that answer.
            val before = env.http.calls.size
            gate.open()
            advanceUntilIdle()
            assertEquals(before, env.http.calls.size, op.name)
            assertEquals(0, store.saveCount, "${op.name}: a cancelled login saves nothing, even if the server answers later")
            assertNull(env.sessions.current(), op.name)

            env.http.enqueue(op.url(), op.okBody())
            assertEquals(DataResult.Success(Unit), env.run(op), "${op.name}: the guard was released by the cancellation")
            assertEquals(2, env.http.callsTo(op.url()).size, op.name)
        }
    }

    @Test
    fun the_guard_is_released_after_a_cancellation_during_the_handshake() = guarded {
        for (op in Op.entries) {
            val env = Env()
            val gate = env.http.enqueueGated(handshakeUrl(), handshakeReply())
            var outcome: DataResult<Unit>? = null
            val running = backgroundScope.launch { outcome = env.run(op) }
            runCurrent()
            assertEquals(1, env.http.callsTo(handshakeUrl()).size, op.name)

            running.cancel()
            runCurrent()
            assertTrue(running.isCompleted, "${op.name}: the cancellation ends the call")
            assertNull(outcome, "${op.name}: a cancelled call returns nothing")
            gate.open()
            advanceUntilIdle()
            assertEquals(0, env.http.callsTo(op.url()).size, "${op.name}: nothing is sent after the cancellation")

            env.http.enqueue(handshakeUrl(), handshakeReply())
            env.http.enqueue(op.url(), op.okBody())
            assertEquals(DataResult.Success(Unit), env.run(op), op.name)
            assertEquals(0, env.http.callsTo(TIMESTAMP_URL).size, op.name)
        }
    }

    @Test
    fun requestPin_guard_is_released_after_failure_and_cancellation() = guarded {
        // The same two paths, spelled out for the operation that can send an SMS.
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = false, error = "no"))
        assertIs<DataResult.Failure>(env.run(Op.REQUEST_PIN))

        env.http.enqueueGated(Op.REQUEST_PIN.url(), simpleReply(ok = true))
        var outcome: DataResult<Unit>? = null
        val running = backgroundScope.launch { outcome = env.run(Op.REQUEST_PIN) }
        runCurrent()
        running.cancel()
        runCurrent()
        assertTrue(running.isCompleted)
        assertNull(outcome, "a cancelled call returns nothing")

        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = true))
        assertEquals(DataResult.Success(Unit), env.run(Op.REQUEST_PIN))
    }

    // ======================================================================================
    // Logout
    // ======================================================================================

    @Test
    fun logout_clears_memory_and_store() = guarded {
        val store = InMemorySessionStore(session())
        val env = Env(store)
        // A current() already in the cache: the memory must be cleared, not only the store.
        assertEquals(session().toInfo(), env.repo.currentSession().value())

        assertEquals(DataResult.Success(Unit), env.repo.logout())

        assertNull(env.repo.currentSession().value())
        assertNull(store.load())
        assertEquals(1, store.clearCount)
    }

    @Test
    fun logout_when_logged_in_by_login() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store)
        env.primeHandshake()
        env.http.enqueue(Op.LOGIN.url(), loginReply())
        env.run(Op.LOGIN).value()
        assertEquals(SELECTED, env.repo.currentSession().value()?.province)

        env.repo.logout().value()

        assertNull(env.repo.currentSession().value())
        assertNull(store.load())
    }

    @Test
    fun logout_store_failure_is_a_Failure_but_memory_is_already_cleared() = guarded {
        val flaky = FlakyStore(InMemorySessionStore(session()))
        val env = Env(flaky)
        assertEquals(session().toInfo(), env.repo.currentSession().value())
        flaky.failClear = true

        val result = env.repo.logout()

        // Visible: the UI can tell the user that the data may still be on the device.
        assertEquals(failure(DataError.Unknown("IllegalStateException")), result)
        assertNoSecret("logout failure", result.toString())
        assertEquals(emptyList(), leaksIn(result, listOf(STORE_TRAP, PIN)))
        assertNull(env.repo.currentSession().value(), "the memory is already empty")
        assertEquals(session(), flaky.inner.load(), "the disk was not cleaned: the session would come back at restart")

        // "Riprova": the same call again, with the store working, finishes the job.
        flaky.failClear = false
        assertEquals(DataResult.Success(Unit), env.repo.logout())
        assertNull(flaky.inner.load())
        assertNull(env.repo.currentSession().value())
    }

    @Test
    fun a_failed_logout_does_not_block_the_next_login() = guarded {
        val flaky = FlakyStore(InMemorySessionStore(session()))
        val env = Env(flaky)
        env.primeHandshake()
        flaky.failClear = true
        assertIs<DataResult.Failure>(env.repo.logout())

        env.http.enqueue(Op.LOGIN.url(), loginReply("12|3456|NEW"))
        assertEquals(DataResult.Success(Unit), env.run(Op.LOGIN))
        assertEquals("NEW", env.sessions.current()?.credentials?.saltedPassword, "the new session was saved")
        assertEquals(SELECTED, env.repo.currentSession().value()?.province)
    }

    @Test
    fun logout_makes_no_network_call() = guarded {
        val env = Env(InMemorySessionStore(session()))

        env.repo.logout().value()

        assertEquals(emptyList(), env.http.calls)
    }

    @Test
    fun logout_is_not_blocked_by_an_access_operation_in_progress() = guarded {
        // The guard is for the operations that can send an SMS or count as a PIN attempt: logout is neither. The login
        // that was in flight does NOT save its session afterwards (see the tests of "logout during a login").
        val store = InMemorySessionStore(session())
        val env = Env(store)
        env.primeHandshake()
        val gate = env.http.enqueueGated(Op.LOGIN.url(), loginReply())
        val running = async { env.run(Op.LOGIN) }
        runCurrent()
        assertEquals(1, env.http.callsTo(Op.LOGIN.url()).size)

        assertEquals(DataResult.Success(Unit), env.repo.logout())
        assertNull(store.load())

        gate.open()
        advanceUntilIdle()
        assertEquals(failure(DataError.NotLoggedIn), running.await())
        assertNull(store.load())
    }

    // ======================================================================================
    // Logout during a login in flight (the logout wins: T9-1)
    // ======================================================================================

    @Test
    fun a_logout_during_a_login_in_flight_wins_and_nothing_is_saved() = guarded {
        for (op in listOf(Op.LOGIN, Op.SHORT_LOGIN)) {
            val store = InMemorySessionStore(session())
            val env = Env(store)
            env.primeHandshake()
            val gate = env.http.enqueueGated(op.url(), loginReply("12|3456|NEW"))
            val running = async { env.run(op) }
            runCurrent()
            assertEquals(1, env.http.callsTo(op.url()).size, op.name)

            // The user taps "Esci": it succeeds and the store is empty...
            assertEquals(DataResult.Success(Unit), env.repo.logout(), op.name)
            assertNull(store.load(), op.name)
            assertEquals(1, store.clearCount, op.name)

            // ...and the answer of the login that arrives afterwards brings no credentials back.
            gate.open()
            advanceUntilIdle()
            assertEquals(failure(DataError.NotLoggedIn), running.await(), op.name)
            assertNull(store.load(), "${op.name}: the store stays empty")
            assertEquals(0, store.saveCount, "${op.name}: nothing is saved after the logout")
            assertNull(env.sessions.current(), "${op.name}: nor kept in memory")
            assertNull(env.repo.currentSession().value(), op.name)
            assertEquals(1, env.http.callsTo(op.url()).size, "${op.name}: one request, never repeated")

            // The guard was released, and a login that STARTS after the logout works.
            env.http.enqueue(op.url(), loginReply("12|3456|AFTER"))
            assertEquals(DataResult.Success(Unit), env.run(op), "${op.name}: the next login is not affected")
            assertEquals("AFTER", store.load()?.credentials?.saltedPassword, op.name)
            assertEquals(1, store.saveCount, op.name)
        }
    }

    @Test
    fun a_logout_during_the_province_check_stops_the_login_before_the_request() = guarded {
        // The generation is read BEFORE the province check: a logout while the handshake is in flight counts, and the PIN
        // is not even sent (a request that would be discarded still counts as a login attempt for the server).
        for (op in listOf(Op.LOGIN, Op.SHORT_LOGIN)) {
            val store = InMemorySessionStore(session())
            val env = Env(store)
            val handshake = env.http.enqueueGated(handshakeUrl(), handshakeReply())
            val running = async { env.run(op) }
            runCurrent()
            assertEquals(1, env.http.callsTo(handshakeUrl()).size, op.name)

            env.repo.logout().value()
            env.http.enqueue(op.url(), loginReply("12|3456|NEW"))
            handshake.open()
            advanceUntilIdle()

            assertEquals(failure(DataError.NotLoggedIn), running.await(), op.name)
            assertEquals(emptyList(), env.http.callsTo(op.url()), "${op.name}: the login request was not sent")
            assertEquals(0, store.saveCount, op.name)
            assertNull(store.load(), op.name)
        }
    }

    @Test
    fun a_failed_logout_during_a_login_in_flight_still_wins() = guarded {
        // `clear()` fails: the memory is already empty and the user was told so; the login must not save a session
        // over a logout that the user asked for (they see the error and can retry "Esci").
        for (op in listOf(Op.LOGIN, Op.SHORT_LOGIN)) {
            val flaky = FlakyStore(InMemorySessionStore(session()))
            val env = Env(flaky)
            env.primeHandshake()
            val gate = env.http.enqueueGated(op.url(), loginReply("12|3456|NEW"))
            val running = async { env.run(op) }
            runCurrent()

            flaky.failClear = true
            assertIs<DataResult.Failure>(env.repo.logout(), op.name)
            gate.open()
            advanceUntilIdle()

            assertEquals(failure(DataError.NotLoggedIn), running.await(), op.name)
            assertEquals(0, flaky.inner.saveCount, op.name)
            assertNull(env.sessions.current(), op.name)
        }
    }

    @Test
    fun a_logout_before_the_login_starts_does_not_affect_it() = guarded {
        for (op in listOf(Op.LOGIN, Op.SHORT_LOGIN)) {
            val store = InMemorySessionStore(session())
            val env = Env(store)
            env.primeHandshake()
            env.repo.logout().value()
            env.http.enqueue(op.url(), loginReply("12|3456|NEW"))

            assertEquals(DataResult.Success(Unit), env.run(op), op.name)

            assertEquals("NEW", store.load()?.credentials?.saltedPassword, op.name)
        }
    }

    @Test
    fun a_login_discarded_by_a_logout_is_not_a_wrong_pin_and_leaks_nothing() = guarded {
        val env = Env()
        env.primeHandshake()
        val gate = env.http.enqueueGated(Op.LOGIN.url(), loginReply("12|3456|SALTED|Mario|Rossi|19800131"))
        val running = async { env.run(Op.LOGIN) }
        runCurrent()
        env.repo.logout().value()
        gate.open()
        advanceUntilIdle()

        val result = running.await()

        assertEquals(failure(DataError.NotLoggedIn), result)
        assertNoSecret("result", result.toString())
        assertEquals(emptyList(), leaksIn(env.repo, SECRETS))
    }

    @Test
    fun logout_leaves_the_province_caches_alone() = guarded {
        val env = Env()
        env.primeHandshake()
        env.http.enqueue(Op.LOGIN.url(), loginReply())
        env.run(Op.LOGIN).value()
        val before = env.http.calls.size

        env.repo.logout().value()
        env.http.enqueue(Op.LOGIN.url(), loginReply())
        env.run(Op.LOGIN).value()

        assertEquals(1, env.http.callsTo(handshakeUrl()).size, "the handshake is not personal: it stays cached")
        assertEquals(before + 1, env.http.calls.size)
    }

    // ======================================================================================
    // The current session
    // ======================================================================================

    @Test
    fun currentSession_returns_null_when_logged_out() = guarded {
        val env = Env()

        assertEquals(DataResult.Success<SessionInfo?>(null), env.repo.currentSession())
        assertEquals(emptyList(), env.http.calls)
    }

    @Test
    fun currentSession_returns_the_saved_session() = guarded {
        val saved = session()
        val env = Env(InMemorySessionStore(saved))

        assertEquals(saved.toInfo(), env.repo.currentSession().value())
        assertEquals(saved, env.sessions.current(), "the full session is still there, inside the layer")
    }

    @Test
    fun currentSession_store_failure_is_Unknown() = guarded {
        val flaky = FlakyStore(InMemorySessionStore(session()))
        val env = Env(flaky)
        flaky.failLoad = true

        val result = env.repo.currentSession()

        assertEquals(failure(DataError.Unknown("IllegalStateException")), result)
        assertEquals(emptyList(), leaksIn(result, listOf(STORE_TRAP, PIN)))
        // The failure is not remembered: the next call asks the store again.
        flaky.failLoad = false
        assertEquals(session().toInfo(), env.repo.currentSession().value())
    }

    // ======================================================================================
    // Privacy of the results
    // ======================================================================================

    @Test
    fun toString_of_results_hides_everything() = guarded {
        val env = Env()
        env.primeHandshake()
        // Texts of the server that echo what the user typed: they are shown to the user, never printed.
        env.http.enqueue(Op.LOGIN.url(), simpleReply(ok = false, error = "Il PIN $PIN di Mario Rossi non e' valido"))
        env.http.enqueue(Op.SHORT_LOGIN.url(), loginReply())
        env.http.enqueue(Op.REQUEST_PIN.url(), simpleReply(ok = false, error = "Numero $PHONE non valido"))
        val gate = env.http.enqueueGated(Op.REQUEST_PIN.url(), simpleReply(ok = true))

        val rejected = env.run(Op.LOGIN)
        val ok = env.run(Op.SHORT_LOGIN)
        val refusedPin = env.run(Op.REQUEST_PIN)
        val running = async { env.run(Op.REQUEST_PIN) }
        runCurrent()
        val busy = env.run(Op.LOGIN)
        gate.open()
        advanceUntilIdle()
        val current = env.repo.currentSession()

        assertEquals("Failure(error=LoginRejected(***))", rejected.toString())
        assertEquals("Failure(error=ServerMessage(***))", refusedPin.toString())
        assertEquals("DataResult.Success(***)", ok.toString())
        assertEquals("DataResult.Success(***)", current.toString())
        assertEquals("Failure(error=AlreadyInProgress)", busy.toString())
        // The text is there for the UI...
        assertEquals("Il PIN $PIN di Mario Rossi non e' valido", (rejected.error() as DataError.LoginRejected).serverMessage)
        for ((name, result) in listOf("rejected" to rejected, "ok" to ok, "refusedPin" to refusedPin, "busy" to busy, "current" to current, "running" to running.await())) {
            assertNoSecret(name, result.toString())
        }
    }

    // ======================================================================================
    // Surface and hygiene
    // ======================================================================================

    private fun suspendsNotReturningDataResult(cls: Class<*>): List<String> =
        publicApiMethods(cls).filter { isSuspend(it) && rawClass(suspendResultType(it)) != DataResult::class.java }.map { it.name }

    private fun stringFields(cls: Class<*>): List<String> = instanceFields(cls).filter { it.type == String::class.java }.map { it.name }

    @Test
    fun the_surface_is_five_suspend_functions_returning_DataResult_and_no_OkHttp_type() {
        val methods = publicApiMethods(AuthRepository::class.java)
        assertEquals(listOf("currentSession", "login", "logout", "requestPin", "shortLogin"), methods.map { it.name })
        assertTrue(methods.all { isSuspend(it) })
        assertEquals(emptyList(), suspendsNotReturningDataResult(AuthRepository::class.java))
        for (method in methods) {
            val types = method.genericParameterTypes.map { it.typeName } + method.genericReturnType.typeName
            assertTrue(types.none { "okhttp" in it }, "${method.name} shows an OkHttp type: $types")
        }
    }

    @Test
    fun the_constructor_takes_the_province_repository_the_clients_and_the_session_manager() {
        val constructors = AuthRepository::class.java.declaredConstructors.filter { Modifier.isPublic(it.modifiers) }
        assertEquals(
            listOf(ProvinceRepository::class.java, ProvinceClients::class.java, SessionManager::class.java),
            constructors.single().parameterTypes.toList(),
        )
    }

    @Test
    fun the_repository_keeps_no_text_only_the_collaborators_and_the_guard() {
        // The PIN (or a contact, a name) could only be kept as a String: there is none, and nothing else is held.
        assertEquals(emptyList(), stringFields(AuthRepository::class.java))
        assertEquals(
            setOf(ProvinceRepository::class.java, ProvinceClients::class.java, SessionManager::class.java, Mutex::class.java),
            instanceFields(AuthRepository::class.java).map { it.type }.toSet(),
        )
        assertEquals(4, instanceFields(AuthRepository::class.java).size)
    }

    private class FakeAuthRepository(private val pin: String, val count: Int) {
        override fun toString(): String = "Fake($pin, $count)"
    }

    @Test
    fun the_field_guard_fails_on_a_fake_repository_that_keeps_the_pin() {
        assertEquals(listOf("pin"), stringFields(FakeAuthRepository::class.java))
        assertEquals(listOf("WalkerHolder.plain"), leaksIn(WalkerHolder(emptyList(), emptyMap(), null, "PIN-4827"), listOf("PIN-4827")))
        assertEquals(listOf("FakeAuthRepository.pin"), leaksIn(FakeAuthRepository("PIN-4827", 1), listOf("PIN-4827")))
    }

    @Test
    fun the_DataResult_guard_fails_on_a_fake_class() {
        class Fake {
            @Suppress("unused")
            suspend fun good(): DataResult<Int> = DataResult.Success(1)

            @Suppress("unused")
            suspend fun bad(): String = "raw"
        }
        assertEquals(listOf("bad"), suspendsNotReturningDataResult(Fake::class.java))
    }
}
