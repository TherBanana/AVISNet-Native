package dev.avisnet.next.data

import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import dev.avisnet.next.protocol.FilePort
import dev.avisnet.next.protocol.ProvinceServer
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

// The environment shared by the tests of the signed access and of the read repositories (Task 7): a saved
// session (province, donor 12/3456), the real `ProvinceRepository`, `ProvinceClients` and `SessionManager` over a
// `FakeHttp`. Synthetic data only.

internal const val READ_ROOT = "https://example.test/avis"
internal const val READ_TRACKER = "https://example.test/tracker.json"
internal const val READ_INSTALLED = 1046

/** The province of the saved session of [ReadEnv]. */
internal val READ_PROVINCE = SelectedProvince("12", READ_ROOT)

/** The session of [ReadEnv]: donor 12/3456, the synthetic salted password. */
internal fun readSession(): Session = Session(READ_PROVINCE, Credentials(DonorIdentity("12", "3456"), TEST_SALTED))

/** A device clock fixed at noon of [date], UTC: "today" of a repository is [date]. */
internal fun fixedClock(date: LocalDate): Clock = Clock.fixed(date.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)

/** `runTest` with a wall-clock timeout: a call that waits for ever FAILS the test instead of hanging the build. */
internal fun guarded(body: suspend TestScope.() -> Unit): TestResult = runTest(timeout = 30.seconds, testBody = body)

/**
 * A [SignedAccess] built the way `DataLayer` will build it. The session is already saved in [store] (pass
 * `InMemorySessionStore()` for "nobody is logged in"). Nothing is queued: a test queues what it expects, and a
 * request nobody queued fails (`FakeHttp` has no fallback).
 */
internal class ReadEnv(
    val store: SessionStore = InMemorySessionStore(readSession()),
    installed: Int = READ_INSTALLED,
    files: FilePort? = null,
) {
    val http = FakeHttp()
    val clock = MutableClock()
    val clients = ProvinceClients(http, clock = clock, files = files)
    val provinces = ProvinceRepository(http, clients, DataConfig(READ_TRACKER, installed), clock)
    val sessions = SessionManager(store)
    val access = SignedAccess(sessions, provinces, clients)
    val server = ProvinceServer(READ_ROOT)

    private var mark = 0

    val handshakeUrl: String get() = server.serviceUrl("HandshakeWS", "Handshake")
    val timestampUrl: String get() = server.serviceUrl("LoginWS", "GetTimestamp")

    fun entityUrl(entity: String, operation: String): String = server.entityUrl(entity, operation)

    fun enqueueHandshake(body: String = handshakeReply()) = http.enqueue(handshakeUrl, body)

    fun enqueueTimestamp(quotedLiteral: Boolean = false) = http.enqueue(timestampUrl, timestampReply(quotedLiteral))

    /**
     * Handshake and clock calibration done (what the first signed call of the app does), so that the next requests are
     * only the ones a test cares about. [requestsSinceWarmUp] counts from here.
     */
    suspend fun warmUp(handshake: String = handshakeReply()) {
        enqueueHandshake(handshake)
        enqueueTimestamp()
        check(provinces.config(READ_PROVINCE) is DataResult.Success) { "warm-up handshake failed" }
        clients.clientFor(READ_ROOT).calibrateClock()
        mark = http.calls.size
    }

    /** The requests made after [warmUp] (all of them if it was not called). */
    val requestsSinceWarmUp: List<FakeHttp.Call> get() = http.calls.drop(mark)

    /** Every request made after [warmUp] to `LoginWS` other than `GetTimestamp` (a login, a PIN request): there must be none. */
    val loginRequests: List<FakeHttp.Call>
        get() = http.calls.filter { "LoginWS.asmx/" in it.url && !it.url.endsWith("/GetTimestamp") }
}
