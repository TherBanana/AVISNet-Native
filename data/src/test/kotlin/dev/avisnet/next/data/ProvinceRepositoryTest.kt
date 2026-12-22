package dev.avisnet.next.data

import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceConfig
import dev.avisnet.next.protocol.ProvinceServer
import dev.avisnet.next.protocol.TransportException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Every concurrency test here follows the technique of the plan (single-threaded `runTest`): the response is
 * held by a [Gate], the callers are started with `launch` + `runCurrent()`, the test asserts that ONE request
 * is in flight and nobody has finished, then opens the gate. Removing the lock of [ProvinceRepository] turns 8
 * tests red (`tracker_concurrent_calls_make_one_request`, `config_single_flight_per_root`, the failure-sharing
 * ones, ...); the tests about `invalidate` and cancellation use the same technique but fail for other mutations
 * (see the report of the task).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProvinceRepositoryTest {
    private companion object {
        const val TRACKER = "https://example.test/tracker.json"
        const val ROOT_A = "https://example.test/avis"
        const val ROOT_B = "https://example.test/avis-b"
        const val INSTALLED = 1046

        /** `MutableClock` starts at 2026-12-19T09:00:00Z: written out, not computed, so the tests do not repeat the code. */
        const val START_MILLIS = 1797670800000L

        fun handshakeUrl(root: String): String = ProvinceServer(root).serviceUrl("HandshakeWS", "Handshake")
    }

    private class Env(
        installed: Int = INSTALLED,
        maxAge: Duration = Duration.ofHours(1),
        val location: String = TRACKER,
    ) {
        val http = FakeHttp()
        val clock = MutableClock()
        val config = DataConfig(location, installed, handshakeMaxAge = maxAge)
        val repo = ProvinceRepository(http, ProvinceClients(http, clock = clock), config, clock)

        /** The tracker URL for the default (plain) location a request made NOW must have. */
        fun trackerUrl(): String = "$location?ts=${clock.millis()}"

        fun enqueueTracker(body: String = trackerJson()) = http.enqueue(trackerUrl(), body)

        fun enqueueTrackerGated(body: String = trackerJson()): Gate = http.enqueueGated(trackerUrl(), body)

        fun enqueueHandshake(root: String = ROOT_A, body: String = handshakeReply()) = http.enqueue(handshakeUrl(root), body)

        fun enqueueHandshakeGated(root: String = ROOT_A, body: String = handshakeReply()): Gate =
            http.enqueueGated(handshakeUrl(root), body)

        fun handshakeCalls(root: String = ROOT_A) = http.callsTo(handshakeUrl(root))
    }

    private fun assertAllFail(count: Int, expected: DataError, results: List<DataResult<*>>) {
        assertEquals(count, results.size)
        assertEquals(List(count) { expected }, results.map { it.error() })
    }

    private fun province(license: Int = 1, root: String = ROOT_A, id: String = "12") =
        Province(id = id, name = "Avis Test", localizedNames = emptyMap(), webServiceRoot = root, licenseStatus = license)

    private fun <T> DataResult<T>.value(): T = (this as? DataResult.Success)?.value ?: fail("expected a success, got $this")

    private fun DataResult<*>.error(): DataError = (this as? DataResult.Failure)?.error ?: fail("expected a failure, got $this")

    // ======================================================================================
    // Tracker
    // ======================================================================================

    @Test
    fun tracker_requests_the_location_with_a_cache_buster() = runTest {
        val env = Env()
        env.enqueueTracker()

        val snapshot = env.repo.tracker().value()

        val call = env.http.calls.single()
        assertEquals("GET", call.method)
        assertEquals("https://example.test/tracker.json?ts=$START_MILLIS", call.url)
        assertEquals("", call.body)
        assertEquals(1, snapshot.info.provinces.size)
    }

    @Test
    fun the_cache_buster_follows_an_existing_query_and_stays_out_of_a_fragment() = runTest {
        val base = "https://example.test/tracker.json"
        for ((location, expected) in listOf(
            "$base?a=b" to "$base?a=b&ts=$START_MILLIS",
            "$base?" to "$base?ts=$START_MILLIS",
            "$base?a=b&" to "$base?a=b&ts=$START_MILLIS",
            "$base#frag" to "$base?ts=$START_MILLIS#frag",
            "$base?a=b#frag" to "$base?a=b&ts=$START_MILLIS#frag",
            "  $base  " to "$base?ts=$START_MILLIS",
        )) {
            val env = Env(location = location)
            env.http.fallback = { trackerJson() }

            env.repo.tracker().value()

            assertEquals(expected, env.http.calls.single().url, "location '$location'")
        }
    }

    @Test
    fun the_cache_buster_changes_with_the_device_clock() = runTest {
        val env = Env()
        env.enqueueTracker()
        env.repo.tracker().value()
        env.clock.advance(Duration.ofMinutes(61))
        env.enqueueTracker()
        env.repo.tracker().value()

        val urls = env.http.calls.map { it.url }
        assertEquals(2, urls.size)
        assertNotEquals(urls[0], urls[1])
    }

    @Test
    fun tracker_cache_is_used_until_it_expires() = runTest {
        val env = Env()
        env.enqueueTracker()
        val first = env.repo.tracker().value()
        val second = env.repo.tracker().value()
        assertEquals(1, env.http.calls.size, "two calls, one request")
        assertSame(first.info, second.info, "the cached document is returned as it is")

        env.clock.advance(Duration.ofMinutes(59))
        env.repo.tracker().value()
        assertEquals(1, env.http.calls.size, "still valid after 59 minutes")

        env.clock.advance(Duration.ofMinutes(2)) // 61 minutes in total
        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size, "expired after 61 minutes")

        env.enqueueTracker()
        env.repo.tracker(forceRefresh = true).value()
        assertEquals(3, env.http.calls.size, "forceRefresh bypasses a valid cache")

        env.repo.tracker().value()
        assertEquals(3, env.http.calls.size, "the forced refresh is the new cache")
    }

    @Test
    fun tracker_cache_expires_exactly_at_the_max_age_and_not_a_millisecond_before() = runTest {
        val env = Env()
        env.enqueueTracker()
        env.repo.tracker().value()

        env.clock.advance(Duration.ofHours(1).minusMillis(1))
        env.repo.tracker().value()
        assertEquals(1, env.http.calls.size, "59 minutes and 59.999 seconds: still valid")

        env.clock.advance(Duration.ofMillis(1))
        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size, "exactly the max age: expired")
    }

    @Test
    fun the_max_age_comes_from_the_configuration() = runTest {
        val env = Env(maxAge = Duration.ofMinutes(5))
        env.enqueueTracker()
        env.repo.tracker().value()
        env.clock.advance(Duration.ofMinutes(4))
        env.repo.tracker().value()
        assertEquals(1, env.http.calls.size)

        env.clock.advance(Duration.ofMinutes(2))
        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size, "6 minutes with a 5 minute max age")
    }

    @Test
    fun a_device_clock_that_goes_back_does_not_extend_the_cache() = runTest {
        val env = Env()
        env.enqueueTracker()
        env.repo.tracker().value()

        env.clock.advance(Duration.ofHours(-3))
        env.enqueueTracker()
        env.repo.tracker().value()

        assertEquals(2, env.http.calls.size, "a negative age is not a valid cache")
    }

    @Test
    fun tracker_concurrent_calls_make_one_request() = runTest {
        val env = Env()
        val gate = env.enqueueTrackerGated()
        val results = mutableListOf<DataResult<TrackerSnapshot>>()
        val jobs = List(10) { launch { results += env.repo.tracker() } }

        runCurrent()

        assertEquals(1, env.http.calls.size, "exactly one request in flight")
        assertTrue(results.isEmpty(), "nobody has finished: the response is held")
        assertTrue(jobs.none { it.isCompleted })

        gate.open()
        advanceUntilIdle()

        assertEquals(1, env.http.calls.size, "no second request after the gate opened")
        assertEquals(10, results.size)
        val infos = results.map { it.value().info }
        assertTrue(infos.all { it === infos.first() }, "the ten callers got the same document")
    }

    @Test
    fun callers_that_waited_for_a_failed_request_share_its_failure_and_the_next_call_retries() = runTest {
        val env = Env()
        val gate = Gate()
        env.http.enqueue(env.trackerUrl()) {
            gate.await()
            throw TransportException(503, "HTTP 503 from example.test/tracker.json")
        }
        val results = mutableListOf<DataResult<TrackerSnapshot>>()
        repeat(5) { launch { results += env.repo.tracker() } }
        runCurrent()
        assertEquals(1, env.http.calls.size)

        gate.open()
        advanceUntilIdle()

        // Without sharing, the four waiters would each send their own request one after the other (each
        // with its own 60 s timeout): the fifth would wait minutes on an outage.
        assertEquals(1, env.http.calls.size, "the waiters did not repeat the failed request")
        assertAllFail(5, DataError.ServerUnavailable(503), results)

        // A call made AFTER the failure is a new attempt.
        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun a_forced_refresh_joins_the_request_already_in_flight() = runTest {
        val env = Env()
        val gate = env.enqueueTrackerGated()
        val results = mutableListOf<DataResult<TrackerSnapshot>>()
        launch { results += env.repo.tracker() }
        launch { results += env.repo.tracker(forceRefresh = true) }
        runCurrent()
        assertEquals(1, env.http.calls.size)

        gate.open()
        advanceUntilIdle()

        assertEquals(1, env.http.calls.size, "the forced caller asked at the same moment: one request serves both")
        assertEquals(2, results.size)
    }

    @Test
    fun a_cancelled_request_is_not_an_attempt_and_the_next_waiter_makes_its_own() = runTest {
        val env = Env()
        val first = env.enqueueTrackerGated()
        val second = env.enqueueTrackerGated()
        val leader = launch { env.repo.tracker() }
        runCurrent()
        assertEquals(1, env.http.calls.size)
        var waiterResult: DataResult<TrackerSnapshot>? = null
        launch { waiterResult = env.repo.tracker() }
        runCurrent()
        assertEquals(1, env.http.calls.size, "the second caller waits for the first")

        leader.cancel()
        runCurrent()

        assertEquals(2, env.http.calls.size, "the cancellation is not a result to share: the waiter asks for itself")
        assertNull(waiterResult)
        second.open()
        advanceUntilIdle()
        assertEquals(1, waiterResult!!.value().info.provinces.size)
        first.open() // never read: its caller was cancelled
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size, "what the waiter fetched is the cache")
    }

    @Test
    fun a_cancelled_tracker_call_leaves_nothing_in_the_cache() = runTest {
        val env = Env()
        env.enqueueTrackerGated()
        val only = launch { env.repo.tracker() }
        runCurrent()
        only.cancel()
        advanceUntilIdle()
        assertTrue(only.isCancelled)

        env.enqueueTracker()
        env.repo.tracker().value()

        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun invalidate_while_a_request_is_in_flight_keeps_its_answer_out_of_the_cache() = runTest {
        val env = Env()
        val gate = env.enqueueTrackerGated()
        var answer: DataResult<TrackerSnapshot>? = null
        launch { answer = env.repo.tracker() }
        runCurrent()

        env.repo.invalidate()
        gate.open()
        advanceUntilIdle()

        assertIs<DataResult.Success<*>>(answer, "the caller that asked still gets what it asked for")
        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size, "the answer that raced with the invalidation was not cached")
    }

    @Test
    fun tracker_failure_is_not_cached() = runTest {
        val env = Env()
        env.http.enqueueFailure(env.trackerUrl(), TransportException(500, "HTTP 500 from example.test/tracker.json"))

        assertEquals(DataError.ServerUnavailable(500), env.repo.tracker().error())

        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size, "the failure left the cache empty")
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.size, "and the success is cached")
    }

    @Test
    fun a_failure_does_not_dirty_a_valid_cache_when_the_refresh_is_forced() = runTest {
        val env = Env()
        env.enqueueTracker()
        val cached = env.repo.tracker().value()
        env.http.enqueueFailure(env.trackerUrl(), TransportException(null, "no route to example.test"))

        assertEquals(DataError.Offline, env.repo.tracker(forceRefresh = true).error())

        assertSame(cached.info, env.repo.tracker().value().info, "the good copy is still there")
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun transport_failures_map_through_dataCall() = runTest {
        for ((failure, expected) in listOf(
            TransportException(null, "t", TransportFailure(TransportFailureKind.TIMEOUT, "SocketTimeoutException")) to DataError.Timeout,
            TransportException(null, "t", TransportFailure(TransportFailureKind.NETWORK, "UnknownHostException")) to DataError.Offline,
            TransportException(429, "t", TransportFailure(TransportFailureKind.HTTP_STATUS)) to DataError.ServerUnavailable(429),
            TransportException(302, "t") to DataError.ServerUnavailable(302),
        )) {
            val env = Env()
            env.http.enqueueFailure(env.trackerUrl(), failure)
            assertEquals(expected, env.repo.tracker().error())
        }
    }

    @Test
    fun tracker_malformed_is_ProtocolChanged() = runTest {
        for (body in listOf("", "not json", "[]", "\"text\"", """{"avisNetMobile":[]}""", """{"avisNetMobile":{"provinces":{}}}""")) {
            val env = Env()
            env.enqueueTracker(body)

            assertEquals(DataError.ProtocolChanged, env.repo.tracker().error(), "body: $body")

            env.enqueueTracker()
            env.repo.tracker().value()
            assertEquals(2, env.http.calls.size, "a malformed body is not cached")
        }
    }

    @Test
    fun a_province_without_id_or_root_makes_the_tracker_malformed() = runTest {
        for (entry in listOf(trackerProvince(id = null), trackerProvince(root = null), trackerProvince(id = " "), trackerProvince(root = ""))) {
            val env = Env()
            env.enqueueTracker(trackerJson(provinces = listOf(entry)))
            assertEquals(DataError.ProtocolChanged, env.repo.tracker().error())
        }
    }

    @Test
    fun tracker_with_keys_the_client_does_not_read_is_fine() = runTest {
        // A2 of the real verification: extra keys at the root and in the elements of `provinces`.
        val extra = mapOf(
            "provinceNote" to JsonPrimitive("n".repeat(153)),
            "provinceFlags" to buildJsonObject { put("a", 1) },
            "provinceOther" to JsonArray(listOf(JsonPrimitive(1))),
            "provinceNull" to kotlinx.serialization.json.JsonNull,
        )
        val env = Env()
        env.enqueueTracker(
            trackerJson(
                provinces = listOf(trackerProvince(id = "12", extra = extra), trackerProvince(id = "13", root = ROOT_B, extra = extra)),
                rootExtra = mapOf("extraOne" to JsonPrimitive("x".repeat(18)), "extraTwo" to JsonPrimitive("y".repeat(26))),
            ),
        )

        val snapshot = env.repo.tracker().value()

        assertEquals(listOf("12", "13"), snapshot.info.provinces.map { it.id })
    }

    @Test
    fun tracker_status_not_1_is_ServiceOutage_with_message() = runTest {
        for (status in listOf(0, 2, -1, null)) {
            val env = Env()
            env.enqueueTracker(trackerJson(trackerStatus = status, trackerMessage = "Manutenzione in corso"))
            assertEquals(DataError.ServiceOutage("Manutenzione in corso"), env.repo.tracker().error(), "status $status")
        }
        val noMessage = Env()
        noMessage.enqueueTracker(trackerJson(trackerStatus = 0))
        assertEquals(DataError.ServiceOutage(null), noMessage.repo.tracker().error())
    }

    @Test
    fun app_status_not_1_is_AppBlocked_with_message() = runTest {
        for (status in listOf(0, 2, null)) {
            val env = Env()
            env.enqueueTracker(trackerJson(appStatus = status, appMessage = "App sospesa"))
            assertEquals(DataError.AppBlocked("App sospesa"), env.repo.tracker().error(), "status $status")
        }
    }

    @Test
    fun minimum_version_above_installed_is_UpdateRequired() = runTest {
        val above = Env()
        above.enqueueTracker(trackerJson(minimumVersion = INSTALLED + 1))
        assertEquals(DataError.UpdateRequired(INSTALLED + 1), above.repo.tracker().error())

        val equal = Env()
        equal.enqueueTracker(trackerJson(minimumVersion = INSTALLED))
        assertEquals(1, equal.repo.tracker().value().info.provinces.size)

        val below = Env()
        below.enqueueTracker(trackerJson(minimumVersion = 1))
        below.repo.tracker().value()

        val absent = Env()
        absent.enqueueTracker(trackerJson(minimumVersion = null))
        absent.repo.tracker().value()
    }

    @Test
    fun suggested_version_above_installed_sets_updateSuggested_without_blocking() = runTest {
        val above = Env()
        above.enqueueTracker(trackerJson(suggestedVersion = INSTALLED + 1))
        assertTrue(above.repo.tracker().value().updateSuggested)

        for (suggested in listOf(INSTALLED, INSTALLED - 1, null)) {
            val env = Env()
            env.enqueueTracker(trackerJson(suggestedVersion = suggested))
            assertFalse(env.repo.tracker().value().updateSuggested, "suggested $suggested")
        }
    }

    @Test
    fun precedence_outage_then_blocked_then_update() = runTest {
        val all = Env()
        all.enqueueTracker(
            trackerJson(trackerStatus = 0, trackerMessage = "fuori servizio", appStatus = 0, appMessage = "bloccata", minimumVersion = INSTALLED + 10),
        )
        assertEquals(DataError.ServiceOutage("fuori servizio"), all.repo.tracker().error())

        val blockedAndOld = Env()
        blockedAndOld.enqueueTracker(trackerJson(appStatus = 0, appMessage = "bloccata", minimumVersion = INSTALLED + 10))
        assertEquals(DataError.AppBlocked("bloccata"), blockedAndOld.repo.tracker().error())

        val old = Env()
        old.enqueueTracker(trackerJson(minimumVersion = INSTALLED + 10))
        assertEquals(DataError.UpdateRequired(INSTALLED + 10), old.repo.tracker().error())
    }

    @Test
    fun a_blocking_rule_applies_to_the_cached_document_too() = runTest {
        // Cached while it only suggests an update; the rules run on every call, so the verdict of a cache hit is the same.
        val env = Env()
        env.enqueueTracker(trackerJson(minimumVersion = INSTALLED + 5))
        assertEquals(DataError.UpdateRequired(INSTALLED + 5), env.repo.tracker().error())
        assertEquals(DataError.UpdateRequired(INSTALLED + 5), env.repo.tracker().error())
        assertEquals(1, env.http.calls.size, "an update requirement does not change by asking again: cached")
    }

    @Test
    fun an_outage_or_a_blocked_app_is_not_cached_so_that_the_recovery_is_seen_at_once() = runTest {
        val outage = Env()
        outage.enqueueTracker(trackerJson(trackerStatus = 0, trackerMessage = "giu"))
        assertIs<DataError.ServiceOutage>(outage.repo.tracker().error())
        outage.enqueueTracker()
        outage.repo.tracker().value()
        assertEquals(2, outage.http.calls.size)

        val blocked = Env()
        blocked.enqueueTracker(trackerJson(appStatus = 0, appMessage = "stop"))
        assertIs<DataError.AppBlocked>(blocked.repo.tracker().error())
        blocked.enqueueTracker()
        blocked.repo.tracker().value()
        assertEquals(2, blocked.http.calls.size)
    }

    @Test
    fun a_forced_refresh_that_finds_an_outage_replaces_the_good_copy() = runTest {
        val env = Env()
        env.enqueueTracker()
        env.repo.tracker().value()
        env.enqueueTracker(trackerJson(trackerStatus = 0, trackerMessage = "giu"))
        assertEquals(DataError.ServiceOutage("giu"), env.repo.tracker(forceRefresh = true).error())

        // The cache must not answer with the copy from before the outage.
        env.enqueueTracker(trackerJson(trackerStatus = 0, trackerMessage = "ancora giu"))
        assertEquals(DataError.ServiceOutage("ancora giu"), env.repo.tracker().error())
        assertEquals(3, env.http.calls.size)
    }

    @Test
    fun concurrent_callers_share_the_verdict_of_an_outage() = runTest {
        val env = Env()
        val gate = env.enqueueTrackerGated(trackerJson(trackerStatus = 0, trackerMessage = "giu"))
        val results = mutableListOf<DataResult<TrackerSnapshot>>()
        repeat(4) { launch { results += env.repo.tracker() } }
        runCurrent()
        gate.open()
        advanceUntilIdle()

        assertEquals(1, env.http.calls.size)
        assertAllFail(4, DataError.ServiceOutage("giu"), results)
    }

    @Test
    fun tracker_needs_no_session_and_makes_only_one_get() = runTest {
        val env = Env()
        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(listOf("GET"), env.http.calls.map { it.method })
    }

    @Test
    fun the_snapshot_prints_only_the_number_of_provinces() = runTest {
        val env = Env()
        env.enqueueTracker(trackerJson(appMessage = "Testo riservato", suggestedVersion = INSTALLED + 1))
        val snapshot = env.repo.tracker().value()
        assertEquals("TrackerSnapshot(provinces=1)", snapshot.toString())
    }

    // ======================================================================================
    // Province selection and handshake
    // ======================================================================================

    @Test
    fun select_blocks_license_2_and_3_without_requests() = runTest {
        val env = Env()

        assertEquals(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.NOT_ENROLLED_MOBILE), env.repo.select(province(license = 2)).error())
        assertEquals(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.NOT_ENROLLED_SOFTWARE), env.repo.select(province(license = 3)).error())

        assertEquals(0, env.http.calls.size)
    }

    @Test
    fun select_allows_license_0_and_1_and_does_the_handshake() = runTest {
        for (license in listOf(0, 1)) {
            val env = Env()
            env.enqueueHandshake(body = handshakeReply(flags = mapOf("name" to "Avis Test")))

            val config = env.repo.select(province(license = license)).value()

            assertTrue(config.isEnabled)
            assertEquals("Avis Test", config.flag("name"))
            val call = env.http.calls.single()
            assertEquals("POST", call.method)
            assertEquals("https://example.test/avis/Server/WebServices/HandshakeWS.asmx/Handshake", call.url)
            assertEquals("{}", call.body)
        }
    }

    @Test
    fun the_license_of_the_chosen_province_decides_not_the_first_of_the_list() = runTest {
        // Legacy bug H (caleidoglb.js:211): it read the license of provinces[0]. Here `select` takes the entry itself.
        val env = Env()
        env.enqueueTracker(
            trackerJson(provinces = listOf(trackerProvince(id = "1", license = 3), trackerProvince(id = "2", root = ROOT_B, license = 1))),
        )
        val chosen = env.repo.tracker().value().info.provinces[1]
        env.enqueueHandshake(ROOT_B)

        env.repo.select(chosen).value()

        assertEquals(1, env.handshakeCalls(ROOT_B).size)
        assertEquals(0, env.handshakeCalls(ROOT_A).size)
    }

    @Test
    fun select_with_an_invalid_tracker_entry_makes_no_request_and_throws_nothing() = runTest {
        val invalid = listOf(
            province(root = "http://example.test/avis"),
            province(root = "ftp://example.test/avis"),
            province(root = ""),
            province(root = "   "),
            province(root = "avis"),
            province(root = "https://user:pw@example.test/avis"),
            province(root = "https:///avis"),
            province(id = ""),
            province(id = "  "),
        )
        for (entry in invalid) {
            val env = Env()

            val result = env.repo.select(entry)

            assertEquals(DataError.ProtocolChanged, result.error(), "root='${entry.webServiceRoot}' id='${entry.id}'")
            assertEquals(0, env.http.calls.size, "no request for an invalid entry")
        }
    }

    @Test
    fun an_invalid_entry_with_a_blocked_license_still_gets_the_license_verdict_without_requests() = runTest {
        val env = Env()
        assertEquals(
            DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.NOT_ENROLLED_MOBILE),
            env.repo.select(province(license = 2, root = "http://example.test/avis")).error(),
        )
        assertEquals(0, env.http.calls.size)
    }

    @Test
    fun select_always_does_a_fresh_handshake_and_the_result_feeds_the_cache() = runTest {
        val env = Env()
        env.enqueueHandshake()
        env.repo.select(province()).value()
        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        assertEquals(1, env.handshakeCalls().size, "config() right after select() uses what select() fetched")

        env.enqueueHandshake()
        env.repo.select(province()).value()
        assertEquals(2, env.handshakeCalls().size, "select() bypasses a valid cache")
    }

    @Test
    fun handshake_is_not_localized() = runTest {
        val env = Env()
        env.enqueueHandshake(body = handshakeReply(flags = mapOf("AllowUserLanguageSelection" to "1")))

        env.repo.config(SelectedProvince("12", ROOT_A)).value()

        val urls = env.http.calls.map { it.url }
        assertTrue(urls.all { it.endsWith("/HandshakeWS.asmx/Handshake") }, "only the plain handshake: $urls")
        assertTrue(urls.none { "HandshakeLocalized" in it })
        assertTrue(env.http.calls.none { "Language" in it.body })
    }

    @Test
    fun disabled_province_is_ProvinceDisabled_SERVICE_DISABLED() = runTest {
        for (status in listOf("0", "", "2", "abc", " ", null)) {
            val env = Env()
            env.enqueueHandshake(body = handshakeReply(provinceStatus = status, flags = mapOf("name" to "Avis Test")))

            assertEquals(
                DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED),
                env.repo.config(SelectedProvince("12", ROOT_A)).error(),
                "provinceStatus ${status?.let { "'$it'" } ?: "absent"}",
            )
        }
    }

    @Test
    fun disabled_province_is_not_cached() = runTest {
        val env = Env()
        env.enqueueHandshake(body = handshakeReply(provinceStatus = "0"))
        assertIs<DataError.ProvinceDisabled>(env.repo.config(SelectedProvince("12", ROOT_A)).error())

        env.enqueueHandshake()
        assertTrue(env.repo.config(SelectedProvince("12", ROOT_A)).value().isEnabled, "a restored license works at once")
        assertEquals(2, env.handshakeCalls().size)

        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        assertEquals(2, env.handshakeCalls().size, "the enabled one is cached")
    }

    @Test
    fun a_forced_refresh_that_finds_the_province_disabled_replaces_the_good_copy() = runTest {
        val env = Env()
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueHandshake()
        env.repo.config(province).value()
        env.enqueueHandshake(body = handshakeReply(provinceStatus = "0"))
        assertIs<DataError.ProvinceDisabled>(env.repo.config(province, forceRefresh = true).error())

        env.enqueueHandshake(body = handshakeReply(provinceStatus = "0"))
        assertIs<DataError.ProvinceDisabled>(env.repo.config(province).error(), "not the enabled copy from before")
        assertEquals(3, env.http.calls.size)
    }

    @Test
    fun config_cache_is_per_province_root() = runTest {
        val env = Env()
        env.enqueueHandshake(ROOT_A, handshakeReply(flags = mapOf("name" to "A")))
        env.enqueueHandshake(ROOT_B, handshakeReply(flags = mapOf("name" to "B")))
        val a = SelectedProvince("12", ROOT_A)
        val b = SelectedProvince("13", ROOT_B)

        assertEquals("A", env.repo.config(a).value().flag("name"))
        assertEquals("B", env.repo.config(b).value().flag("name"))
        assertEquals("A", env.repo.config(a).value().flag("name"))
        assertEquals("B", env.repo.config(b).value().flag("name"))

        assertEquals(1, env.handshakeCalls(ROOT_A).size)
        assertEquals(1, env.handshakeCalls(ROOT_B).size)
    }

    @Test
    fun a_trailing_slash_does_not_make_another_province() = runTest {
        val env = Env()
        env.enqueueHandshake(ROOT_A)

        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        env.repo.config(SelectedProvince("12", "$ROOT_A/")).value()

        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun config_cache_expires_and_force_refresh_bypasses_it() = runTest {
        val env = Env()
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueHandshake()
        env.repo.config(province).value()

        env.clock.advance(Duration.ofMinutes(59))
        env.repo.config(province).value()
        assertEquals(1, env.http.calls.size, "valid after 59 minutes")

        env.clock.advance(Duration.ofMinutes(2))
        env.enqueueHandshake()
        env.repo.config(province).value()
        assertEquals(2, env.http.calls.size, "expired after 61 minutes")

        env.enqueueHandshake()
        env.repo.config(province, forceRefresh = true).value()
        assertEquals(3, env.http.calls.size, "forceRefresh bypasses the cache")
    }

    @Test
    fun config_cache_expires_exactly_at_the_max_age_and_follows_the_configuration() = runTest {
        val env = Env(maxAge = Duration.ofMinutes(10))
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueHandshake()
        env.repo.config(province).value()

        env.clock.advance(Duration.ofMinutes(10).minusMillis(1))
        env.repo.config(province).value()
        assertEquals(1, env.http.calls.size)

        env.clock.advance(Duration.ofMillis(1))
        env.enqueueHandshake()
        env.repo.config(province).value()
        assertEquals(2, env.http.calls.size)

        env.clock.advance(Duration.ofHours(-5))
        env.enqueueHandshake()
        env.repo.config(province).value()
        assertEquals(3, env.http.calls.size, "a clock that went back does not extend the cache")
    }

    @Test
    fun config_single_flight_per_root() = runTest {
        val env = Env()
        val gate = env.enqueueHandshakeGated()
        val province = SelectedProvince("12", ROOT_A)
        val results = mutableListOf<DataResult<ProvinceConfig>>()
        val jobs = List(10) { launch { results += env.repo.config(province) } }

        runCurrent()

        assertEquals(1, env.http.calls.size, "exactly one handshake in flight")
        assertTrue(results.isEmpty())
        assertTrue(jobs.none { it.isCompleted })

        gate.open()
        advanceUntilIdle()

        assertEquals(1, env.http.calls.size)
        assertEquals(10, results.size)
        val configs = results.map { it.value() }
        assertTrue(configs.all { it === configs.first() })
    }

    @Test
    fun two_roots_are_loaded_together_each_with_its_own_single_flight() = runTest {
        val env = Env()
        val gateA = env.enqueueHandshakeGated(ROOT_A)
        val gateB = env.enqueueHandshakeGated(ROOT_B)
        val results = mutableListOf<DataResult<ProvinceConfig>>()
        repeat(5) { launch { results += env.repo.config(SelectedProvince("12", ROOT_A)) } }
        repeat(5) { launch { results += env.repo.config(SelectedProvince("13", ROOT_B)) } }

        runCurrent()

        assertEquals(1, env.handshakeCalls(ROOT_A).size, "one in flight for A")
        assertEquals(1, env.handshakeCalls(ROOT_B).size, "one in flight for B: a slow province does not block another")
        assertTrue(results.isEmpty())

        gateB.open()
        runCurrent()
        assertEquals(5, results.size, "B finished while A is still held")
        gateA.open()
        advanceUntilIdle()

        assertEquals(10, results.size)
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun callers_that_waited_for_a_failed_handshake_share_its_failure() = runTest {
        val env = Env()
        val gate = Gate()
        env.http.enqueue(handshakeUrl(ROOT_A)) {
            gate.await()
            throw TransportException(null, "t", TransportFailure(TransportFailureKind.TIMEOUT))
        }
        val results = mutableListOf<DataResult<ProvinceConfig>>()
        repeat(4) { launch { results += env.repo.config(SelectedProvince("12", ROOT_A)) } }
        runCurrent()
        gate.open()
        advanceUntilIdle()

        assertEquals(1, env.http.calls.size)
        assertAllFail(4, DataError.Timeout, results)
    }

    @Test
    fun a_cancelled_handshake_leaves_nothing_in_the_cache() = runTest {
        val env = Env()
        env.enqueueHandshakeGated()
        val only = launch { env.repo.config(SelectedProvince("12", ROOT_A)) }
        runCurrent()
        only.cancel()
        advanceUntilIdle()

        env.enqueueHandshake()
        env.repo.config(SelectedProvince("12", ROOT_A)).value()

        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun invalidate_while_a_handshake_is_in_flight_keeps_its_answer_out_of_the_cache() = runTest {
        val env = Env()
        val gate = env.enqueueHandshakeGated()
        var answer: DataResult<ProvinceConfig>? = null
        launch { answer = env.repo.config(SelectedProvince("12", ROOT_A)) }
        runCurrent()

        env.repo.invalidate()
        gate.open()
        advanceUntilIdle()

        assertIs<DataResult.Success<*>>(answer)
        env.enqueueHandshake()
        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun handshake_base_error_is_ServerMessage() = runTest {
        val env = Env()
        env.enqueueHandshake(body = handshakeBaseError("Servizio non disponibile"))

        assertEquals(DataError.ServerMessage("Servizio non disponibile"), env.repo.config(SelectedProvince("12", ROOT_A)).error())

        env.enqueueHandshake(body = handshakeBaseError(null))
        assertEquals(DataError.ServerMessage(null), env.repo.config(SelectedProvince("12", ROOT_A)).error())
    }

    @Test
    fun handshake_transport_failure_maps_through_dataCall() = runTest {
        for ((failure, expected) in listOf(
            TransportException(null, "t", TransportFailure(TransportFailureKind.TIMEOUT)) to DataError.Timeout,
            TransportException(500, "t", TransportFailure(TransportFailureKind.HTTP_STATUS)) to DataError.ServerUnavailable(500),
            TransportException(null, "t", TransportFailure(TransportFailureKind.NETWORK)) to DataError.Offline,
            TransportException(null, "t", TransportFailure(TransportFailureKind.TLS)) to DataError.SecureConnectionFailed,
        )) {
            val env = Env()
            env.http.enqueueFailure(handshakeUrl(ROOT_A), failure)

            assertEquals(expected, env.repo.config(SelectedProvince("12", ROOT_A)).error())

            env.enqueueHandshake()
            env.repo.config(SelectedProvince("12", ROOT_A)).value()
            assertEquals(2, env.http.calls.size, "a failed handshake is not cached")
        }
    }

    @Test
    fun handshake_malformed_is_ProtocolChanged() = runTest {
        for (body in listOf("", "{}", """{"d":"not an object"}""", """{"d":{"BaseOperationReply":1}}""")) {
            val env = Env()
            env.enqueueHandshake(body = body)
            assertEquals(DataError.ProtocolChanged, env.repo.config(SelectedProvince("12", ROOT_A)).error(), "body: $body")
        }
    }

    @Test
    fun a_handshake_with_98_long_string_flags_is_read_whole() = runTest {
        // B1 of the real verification: 98 flags, all strings, the longest 10160 characters.
        val flags = (1..97).associate { "flag$it" to "v$it" } + ("longText" to "x".repeat(10_160))
        val env = Env()
        env.enqueueHandshake(body = handshakeReply(flags = flags))

        val config = env.repo.config(SelectedProvince("12", ROOT_A)).value()

        assertEquals(10_160, config.flag("longText")?.length)
        assertEquals(99, config.flags.size, "98 flags + provinceStatus")
    }

    @Test
    fun handshake_minimum_version_blocks() = runTest {
        val province = SelectedProvince("12", ROOT_A)
        for (flag in listOf("2000", "1047", " 2000 ")) {
            val env = Env()
            env.enqueueHandshake(body = handshakeReply(flags = mapOf("AppMinimumVersion" to flag)))
            val expected = flag.trim().toInt()
            assertEquals(DataError.UpdateRequired(expected), env.repo.config(province).error(), "flag '$flag'")
        }
        for (flag in listOf("1046", "1", "0", "-1", "abc", "", " ", "10.5", null)) {
            val env = Env()
            env.enqueueHandshake(body = handshakeReply(flags = if (flag == null) emptyMap() else mapOf("AppMinimumVersion" to flag)))
            assertTrue(env.repo.config(province).value().isEnabled, "flag '$flag' must not block")
        }
    }

    @Test
    fun an_update_required_config_is_cached_like_any_enabled_one() = runTest {
        val env = Env()
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueHandshake(body = handshakeReply(flags = mapOf("AppMinimumVersion" to "2000")))

        assertEquals(DataError.UpdateRequired(2000), env.repo.config(province).error())
        assertEquals(DataError.UpdateRequired(2000), env.repo.config(province).error())

        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun a_disabled_province_is_reported_before_the_minimum_version() = runTest {
        val env = Env()
        env.enqueueHandshake(body = handshakeReply(provinceStatus = "0", flags = mapOf("AppMinimumVersion" to "2000")))

        assertEquals(
            DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED),
            env.repo.config(SelectedProvince("12", ROOT_A)).error(),
        )
    }

    @Test
    fun uses_max_of_tracker_and_handshake_minimum() = runTest {
        val province = SelectedProvince("12", ROOT_A)

        // Tracker 1500 in cache, handshake 1200, installed 1400: the tracker is the higher one.
        val trackerHigher = Env(installed = 1400)
        trackerHigher.enqueueTracker(trackerJson(minimumVersion = 1500))
        assertEquals(DataError.UpdateRequired(1500), trackerHigher.repo.tracker().error())
        trackerHigher.enqueueHandshake(body = handshakeReply(flags = mapOf("AppMinimumVersion" to "1200")))
        assertEquals(DataError.UpdateRequired(1500), trackerHigher.repo.config(province).error())

        // The other way round: the handshake is higher.
        val handshakeHigher = Env(installed = 1400)
        handshakeHigher.enqueueTracker(trackerJson(minimumVersion = 1100))
        handshakeHigher.repo.tracker().value()
        handshakeHigher.enqueueHandshake(body = handshakeReply(flags = mapOf("AppMinimumVersion" to "1600")))
        assertEquals(DataError.UpdateRequired(1600), handshakeHigher.repo.config(province).error())

        // Handshake without the flag, tracker above the installed one.
        val onlyTracker = Env(installed = 1400)
        onlyTracker.enqueueTracker(trackerJson(minimumVersion = 1500))
        onlyTracker.repo.tracker()
        onlyTracker.enqueueHandshake()
        assertEquals(DataError.UpdateRequired(1500), onlyTracker.repo.config(province).error())

        // No tracker was ever loaded, or it asks for nothing: only the handshake counts.
        val noTracker = Env(installed = 1400)
        noTracker.enqueueHandshake(body = handshakeReply(flags = mapOf("AppMinimumVersion" to "1300")))
        assertTrue(noTracker.repo.config(province).value().isEnabled)
        val noMinimum = Env(installed = 1400)
        noMinimum.enqueueTracker(trackerJson(minimumVersion = null))
        noMinimum.repo.tracker().value()
        noMinimum.enqueueHandshake()
        assertTrue(noMinimum.repo.config(province).value().isEnabled)
    }

    @Test
    fun the_tracker_minimum_is_read_at_every_call() = runTest {
        // The handshake is cached (enabled), but the verdict is recomputed each time with the tracker minimum.
        val env = Env(installed = 1400)
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueHandshake()
        assertTrue(env.repo.config(province).value().isEnabled)

        env.enqueueTracker(trackerJson(minimumVersion = 1500))
        env.repo.tracker()
        assertEquals(DataError.UpdateRequired(1500), env.repo.config(province).error(), "a tracker loaded later still counts on the cached handshake")
        assertEquals(1, env.http.calls.count { "Handshake" in it.url })
    }

    @Test
    fun a_minimum_the_provider_corrects_stops_blocking_once_the_tracker_copy_expires() = runTest {
        // T5-R10: the minimum of the tracker counts only while ITS copy is fresh. A provider that publishes a minimum
        // that is too high and then fixes it must not leave the user blocked for the whole life of the process.
        val env = Env(installed = 1400)
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueTracker(trackerJson(minimumVersion = 9999))
        assertEquals(DataError.UpdateRequired(9999), env.repo.tracker().error())
        env.enqueueHandshake()
        assertEquals(DataError.UpdateRequired(9999), env.repo.config(province).error(), "while the copy is fresh it counts")

        env.clock.advance(Duration.ofMinutes(61)) // the tracker copy (and the handshake) have expired
        env.enqueueHandshake()
        assertTrue(env.repo.config(province).value().isEnabled, "an expired copy does not block")
        assertEquals(1, env.http.calls.count { "tracker.json" in it.url }, "config() does not reload the tracker by itself")
    }

    @Test
    fun an_expired_tracker_copy_does_not_count_even_when_the_handshake_is_still_fresh() = runTest {
        val env = Env(installed = 1400)
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueTracker(trackerJson(minimumVersion = 1500))
        env.repo.tracker()
        env.clock.advance(Duration.ofMinutes(30))
        env.enqueueHandshake()
        assertEquals(DataError.UpdateRequired(1500), env.repo.config(province).error())

        env.clock.advance(Duration.ofMinutes(31)) // tracker 61 minutes old, handshake 31
        assertTrue(env.repo.config(province).value().isEnabled)
        assertEquals(1, env.http.calls.count { "Handshake" in it.url }, "the cached handshake answered")
    }

    @Test
    fun the_minimum_of_a_tracker_in_outage_or_with_the_app_blocked_does_not_count_for_config() = runTest {
        // Decision (T5-R11): only a tracker that is cached (service up, app enabled) lends its minimum to config().
        for (body in listOf(
            trackerJson(trackerStatus = 0, trackerMessage = "giu", minimumVersion = 1500),
            trackerJson(appStatus = 0, appMessage = "stop", minimumVersion = 1500),
        )) {
            val env = Env(installed = 1400)
            env.enqueueTracker(body)
            assertTrue(env.repo.tracker().error() !is DataError.UpdateRequired)
            env.enqueueHandshake()

            assertTrue(env.repo.config(SelectedProvince("12", ROOT_A)).value().isEnabled)
        }
    }

    @Test
    fun a_forced_refresh_that_finds_an_outage_makes_the_old_minimum_stop_counting() = runTest {
        val env = Env(installed = 1400)
        env.enqueueTracker(trackerJson(minimumVersion = 1500))
        env.repo.tracker()
        env.enqueueTracker(trackerJson(trackerStatus = 0, trackerMessage = "giu", minimumVersion = 1500))
        env.repo.tracker(forceRefresh = true)
        env.enqueueHandshake()

        assertTrue(env.repo.config(SelectedProvince("12", ROOT_A)).value().isEnabled)
    }

    // ---- invalidate is a full barrier ----

    @Test
    fun a_call_made_after_invalidate_does_not_join_a_request_that_started_before() = runTest {
        val env = Env()
        val oldGate = env.enqueueTrackerGated(trackerJson(appMessage = "OLD"))
        val newGate = env.enqueueTrackerGated(trackerJson(appMessage = "NEW"))
        val results = mutableMapOf<String, DataResult<TrackerSnapshot>>()
        launch { results["before"] = env.repo.tracker() }
        runCurrent()
        assertEquals(1, env.http.calls.size)

        env.repo.invalidate()
        launch { results["after"] = env.repo.tracker() }
        runCurrent()
        oldGate.open()
        runCurrent()
        newGate.open()
        advanceUntilIdle()

        assertEquals(2, env.http.calls.size, "the caller after the invalidation asked for its own copy")
        assertEquals("OLD", results.getValue("before").value().info.appMessage)
        assertEquals("NEW", results.getValue("after").value().info.appMessage)
    }

    @Test
    fun a_select_after_invalidate_does_not_join_a_handshake_that_started_before() = runTest {
        val env = Env()
        val oldGate = env.enqueueHandshakeGated(body = handshakeReply(flags = mapOf("name" to "OLD")))
        val newGate = env.enqueueHandshakeGated(body = handshakeReply(flags = mapOf("name" to "NEW")))
        val names = mutableMapOf<String, String?>()
        launch { names["before"] = env.repo.config(SelectedProvince("12", ROOT_A)).value().flag("name") }
        runCurrent()
        env.repo.invalidate()
        launch { names["after"] = env.repo.select(province()).value().flag("name") }
        runCurrent()
        oldGate.open()
        runCurrent()
        newGate.open()
        advanceUntilIdle()

        assertEquals(mapOf<String, String?>("before" to "OLD", "after" to "NEW"), names)
    }

    @Test
    fun invalidate_forgets_the_last_attempt_so_it_holds_no_old_result() {
        val cache = SingleFlightCache<String>(MutableClock(), Duration.ofHours(1))
        kotlinx.coroutines.runBlocking { cache.get(false, cacheable = { false }) { DataResult.Success("old") } }
        val field = SingleFlightCache::class.java.getDeclaredField("lastAttempt").apply { isAccessible = true }
        assertTrue(field.get(cache) != null, "precondition: an attempt is remembered")

        cache.invalidate()

        assertNull(field.get(cache), "after invalidate() no result of the old epoch is kept alive")
    }

    @Test
    fun an_invalidation_between_the_answer_and_the_cache_write_wins() = runTest {
        // The decision to cache and the write are one step: an invalidate() that lands in between (here, from
        // inside the `cacheable` callback) must not be undone by the write that follows.
        val cache = SingleFlightCache<String>(MutableClock(), Duration.ofHours(1))
        var loads = 0
        cache.get(false, cacheable = { cache.invalidate(); true }) { DataResult.Success("old${++loads}") }

        assertEquals("old2", cache.get(false, cacheable = { true }) { DataResult.Success("old${++loads}") }.value())
        assertEquals(2, loads)
    }

    // ---- texts of the server ----

    @Test
    fun blank_texts_of_the_tracker_are_no_text() = runTest {
        for (blank in listOf("", "   ", "\n\t")) {
            val outage = Env()
            outage.enqueueTracker(trackerJson(trackerStatus = 0, trackerMessage = blank))
            assertEquals(DataError.ServiceOutage(null), outage.repo.tracker().error(), "outage '$blank'")

            val blocked = Env()
            blocked.enqueueTracker(trackerJson(appStatus = 0, appMessage = blank))
            assertEquals(DataError.AppBlocked(null), blocked.repo.tracker().error(), "blocked '$blank'")
        }
    }

    @Test
    fun a_text_of_the_tracker_is_trimmed_capped_and_never_interpreted() = runTest {
        val html = "<a href=\"https://example.test/x\">tocca</a>"
        val markup = Env()
        markup.enqueueTracker(trackerJson(trackerStatus = 0, trackerMessage = "  $html  "))
        assertEquals(DataError.ServiceOutage(html), markup.repo.tracker().error(), "markup is left as text, only trimmed")

        val long = Env()
        long.enqueueTracker(trackerJson(appStatus = 0, appMessage = "x".repeat(2_000)))
        assertEquals(DataError.AppBlocked("x".repeat(500)), long.repo.tracker().error())

        val exact = Env()
        exact.enqueueTracker(trackerJson(appStatus = 0, appMessage = "y".repeat(500)))
        assertEquals(DataError.AppBlocked("y".repeat(500)), exact.repo.tracker().error(), "500 is kept whole")
    }

    @Test
    fun the_cap_never_leaves_half_a_surrogate_pair() = runTest {
        val emoji = "\uD83D\uDE00"
        val env = Env()
        env.enqueueTracker(trackerJson(trackerStatus = 0, trackerMessage = "a".repeat(499) + emoji + "tail"))

        val message = (env.repo.tracker().error() as DataError.ServiceOutage).message

        assertEquals("a".repeat(499), message)
    }

    // ---- province key ----

    @Test
    fun the_host_of_the_root_is_not_case_sensitive_for_the_cache() = runTest {
        val env = Env()
        env.enqueueHandshake(ROOT_A)

        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        env.repo.config(SelectedProvince("12", ROOT_A.replace("example", "EXAMPLE"))).value()

        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun the_path_of_the_root_is_case_sensitive() = runTest {
        val env = Env()
        env.enqueueHandshake(ROOT_A)
        env.enqueueHandshake("https://example.test/AVIS")

        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        env.repo.config(SelectedProvince("12", "https://example.test/AVIS")).value()

        assertEquals(2, env.http.calls.size)
    }

    @Test
    fun invalidate_clears_caches() = runTest {
        val env = Env(installed = 1400)
        val province = SelectedProvince("12", ROOT_A)
        env.enqueueTracker(trackerJson(minimumVersion = 1500))
        env.repo.tracker()
        env.enqueueHandshake()
        env.repo.config(province)

        env.repo.invalidate()

        env.enqueueHandshake()
        assertTrue(env.repo.config(province).value().isEnabled, "the minimum of the old tracker was forgotten: no tracker is known now")
        env.enqueueTracker()
        env.repo.tracker().value()
        assertEquals(2, env.http.calls.count { "tracker.json" in it.url })
        assertEquals(2, env.http.calls.count { "Handshake" in it.url })
    }

    @Test
    fun invalidate_clears_every_province() = runTest {
        val env = Env()
        env.enqueueHandshake(ROOT_A)
        env.enqueueHandshake(ROOT_B)
        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        env.repo.config(SelectedProvince("13", ROOT_B)).value()

        env.repo.invalidate()
        env.enqueueHandshake(ROOT_A)
        env.enqueueHandshake(ROOT_B)
        env.repo.config(SelectedProvince("12", ROOT_A)).value()
        env.repo.config(SelectedProvince("13", ROOT_B)).value()

        assertEquals(2, env.handshakeCalls(ROOT_A).size)
        assertEquals(2, env.handshakeCalls(ROOT_B).size)
    }

    // ======================================================================================
    // Surface and hygiene
    // ======================================================================================

    @Test
    fun the_repository_only_reads_and_every_suspend_function_returns_a_DataResult() {
        val names = publicApiMethods(ProvinceRepository::class.java).map { it.name }
        assertEquals(listOf("config", "invalidate", "select", "tracker"), names)
        assertEquals(emptyList(), suspendsNotReturningDataResult(ProvinceRepository::class.java))
        for (method in publicApiMethods(ProvinceRepository::class.java)) {
            val types = method.genericParameterTypes.map { it.typeName } + method.genericReturnType.typeName
            assertTrue(types.none { "okhttp" in it }, "${method.name} shows an OkHttp type: $types")
        }
    }

    private class FakeRepository {
        @Suppress("unused")
        suspend fun good(): DataResult<Int> = DataResult.Success(1)

        @Suppress("unused")
        suspend fun bad(): String = "raw"

        @Suppress("unused")
        suspend fun alsoBad(): List<Int> = emptyList()

        @Suppress("unused")
        fun notSuspend(): String = "not checked"
    }

    @Test
    fun the_DataResult_guard_fails_on_a_fake_class() {
        assertEquals(listOf("alsoBad", "bad"), suspendsNotReturningDataResult(FakeRepository::class.java))
    }

    private fun suspendsNotReturningDataResult(cls: Class<*>): List<String> =
        publicApiMethods(cls).filter { isSuspend(it) && rawClass(suspendResultType(it)) != DataResult::class.java }.map { it.name }

    @Test
    fun the_constructor_takes_the_port_the_clients_the_config_and_a_clock() {
        val constructor = ProvinceRepository::class.java.declaredConstructors.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) }
        val full = constructor.single { it.parameterCount == 4 }
        assertEquals(
            listOf(HttpPort::class.java, ProvinceClients::class.java, DataConfig::class.java, java.time.Clock::class.java),
            full.parameterTypes.toList(),
        )
    }
}
