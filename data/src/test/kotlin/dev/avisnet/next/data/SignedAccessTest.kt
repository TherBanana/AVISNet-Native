package dev.avisnet.next.data

import dev.avisnet.next.protocol.AvisClient
import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import dev.avisnet.next.protocol.FormFiles
import dev.avisnet.next.protocol.ProvinceConfig
import dev.avisnet.next.protocol.ProvinceServer
import dev.avisnet.next.protocol.TransportException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The signed access: read the saved session (never write it), check the province (cached), run a signed call.
 *
 * The concurrency tests follow the technique of the plan (single-threaded `runTest`): the response is held by a
 * [Gate], the callers are started with `launch` + `runCurrent()`, the test asserts that ONE request is in flight and
 * nobody has finished, then opens the gate. The lock that serializes the calibration lives in `AvisClient`
 * (`:core:protocol`, not modified here): these tests prove that `:data` does not break it (one client per
 * province, shared by every caller). Removing that lock, or building a client per call, turns them red (see the
 * report of the task).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SignedAccessTest {
    private companion object {
        const val ROOT_B = "https://example.test/avis-b"
        const val TRAP = "TRAP-7741-SECRET"
        const val SERVER_TEXT = "Testo del server"
    }

    /** A signed call with nothing interesting in it: `ProbeWS.Get`, which answers the number 1. */
    private suspend fun SignedAccess.probe(): DataResult<String> =
        run { signed -> signed.client.entity(signed.credentials, "Probe", "Get").toString() }

    private fun ReadEnv.probeUrl(): String = entityUrl("Probe", "Get")

    private fun failure(error: DataError) = DataResult.Failure(error)

    private val threeSuccesses: List<DataResult<String>> = List(3) { DataResult.Success("1") }

    private fun DataResult<*>.error(): DataError = (this as? DataResult.Failure)?.error ?: error("expected a failure, got $this")

    /** A store that throws, with a message that must never come out. */
    private class ThrowingStore : SessionStore {
        var failLoad = true
        val inner = InMemorySessionStore(readSession())

        override suspend fun load(): Session? = if (failLoad) throw IllegalStateException("store failure $TRAP") else inner.load()

        override suspend fun save(session: Session) = inner.save(session)

        override suspend fun clear() = inner.clear()
    }

    // ======================================================================================
    // No session, blocked province
    // ======================================================================================

    @Test
    fun no_session_is_NotLoggedIn_without_any_request() = guarded {
        val env = ReadEnv(InMemorySessionStore())

        val result = env.access.probe()

        assertEquals(failure(DataError.NotLoggedIn), result)
        assertEquals(0, env.http.calls.size, "not even the handshake")
    }

    @Test
    fun no_session_stays_NotLoggedIn_on_every_call_and_the_login_screen_can_start() = guarded {
        val env = ReadEnv(InMemorySessionStore())

        repeat(3) { assertEquals(failure(DataError.NotLoggedIn), env.access.probe()) }

        assertEquals(0, env.http.calls.size)
    }

    @Test
    fun disabled_province_blocks_signed_calls() = guarded {
        val env = ReadEnv()
        env.enqueueHandshake(handshakeReply(provinceStatus = "0"))

        val result = env.access.probe()

        assertEquals(failure(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED)), result)
        assertEquals(listOf(env.handshakeUrl), env.http.calls.map { it.url }, "only the handshake: no timestamp, no method")
    }

    @Test
    fun an_app_that_is_too_old_for_the_province_blocks_signed_calls() = guarded {
        val env = ReadEnv()
        env.enqueueHandshake(handshakeReply(flags = mapOf("AppMinimumVersion" to "${READ_INSTALLED + 1}")))

        val result = env.access.probe()

        assertEquals(failure(DataError.UpdateRequired(READ_INSTALLED + 1)), result)
        assertEquals(listOf(env.handshakeUrl), env.http.calls.map { it.url })
    }

    @Test
    fun a_handshake_failure_is_a_Failure_with_its_own_kind() = guarded {
        val env = ReadEnv()
        env.http.enqueueFailure(env.handshakeUrl, TransportException(null, "https://example.test/avis/x"))
        assertEquals(failure(DataError.Offline), env.access.probe())

        env.http.enqueueFailure(env.handshakeUrl, TransportException(503, "https://example.test/avis/x"))
        assertEquals(failure(DataError.ServerUnavailable(503)), env.access.probe())

        env.http.enqueue(env.handshakeUrl, handshakeBaseError("Servizio in manutenzione"))
        assertEquals(failure(DataError.ServerMessage("Servizio in manutenzione")), env.access.probe())

        assertEquals(0, env.http.callsTo(env.probeUrl()).size)
        assertEquals(0, env.http.callsTo(env.timestampUrl).size)
    }

    // ======================================================================================
    // The sequence of requests
    // ======================================================================================

    @Test
    fun signed_call_sequence_is_handshake_then_timestamp_then_method() = guarded {
        val env = ReadEnv()
        env.enqueueHandshake()
        env.enqueueTimestamp()
        env.http.enqueue(env.probeUrl(), entityOk("1"))
        env.http.enqueue(env.probeUrl(), entityOk("2"))

        val first = env.access.probe()
        assertEquals(DataResult.Success("1"), first)
        assertEquals(listOf(env.handshakeUrl, env.timestampUrl, env.probeUrl()), env.http.calls.map { it.url })

        val second = env.access.probe()
        assertEquals(DataResult.Success("2"), second)
        assertEquals(
            listOf(env.handshakeUrl, env.timestampUrl, env.probeUrl(), env.probeUrl()),
            env.http.calls.map { it.url },
            "the second call is only the method: the handshake is cached and the clock is calibrated",
        )
    }

    @Test
    fun the_request_is_signed_with_the_credentials_of_the_saved_session() = guarded {
        val env = ReadEnv()
        env.warmUp()
        env.http.enqueue(env.probeUrl(), entityOk("1"))

        env.access.probe()

        val sent = sentEntity(env.requestsSinceWarmUp.single())
        val login = sent.getValue("LoginRequest").jsonObject
        assertEquals("12|3456", login.getValue("UserName").jsonPrimitive.content)
        assertEquals("it-IT", sent.getValue("Locale").jsonPrimitive.content)
    }

    @Test
    fun the_block_receives_the_credentials_the_client_and_the_config_of_the_province() = guarded {
        val env = ReadEnv()
        env.enqueueHandshake(handshakeReply(flags = mapOf("Marker" to "yes")))
        env.enqueueTimestamp()
        var credentials: Credentials? = null
        var config: ProvinceConfig? = null
        var client: AvisClient? = null

        val result = env.access.run { signed ->
            credentials = signed.credentials
            config = signed.config
            client = signed.client
        }

        assertEquals(DataResult.Success(Unit), result)
        assertEquals("12|3456", credentials?.identity?.userName)
        assertEquals(TEST_SALTED, credentials?.saltedPassword)
        assertEquals("yes", config?.flag("Marker"))
        assertSame(env.clients.clientFor(READ_ROOT), client, "the client of the province is the shared one")
    }

    @Test
    fun the_province_of_the_saved_session_decides_the_server() = guarded {
        val other = Session(SelectedProvince("99", ROOT_B), Credentials(DonorIdentity("99", "0001"), TEST_SALTED))
        val env = ReadEnv(InMemorySessionStore(other))
        val serverB = ProvinceServer(ROOT_B)
        env.http.enqueue(serverB.serviceUrl("HandshakeWS", "Handshake"), handshakeReply())
        env.http.enqueue(serverB.serviceUrl("LoginWS", "GetTimestamp"), timestampReply())
        env.http.enqueue(serverB.entityUrl("Probe", "Get"), entityOk("1"))

        assertEquals(DataResult.Success("1"), env.access.probe())

        assertEquals(
            listOf(
                serverB.serviceUrl("HandshakeWS", "Handshake"),
                serverB.serviceUrl("LoginWS", "GetTimestamp"),
                serverB.entityUrl("Probe", "Get"),
            ),
            env.http.calls.map { it.url },
        )
    }

    @Test
    fun an_expired_handshake_is_asked_again() = guarded {
        val env = ReadEnv()
        env.warmUp()
        env.http.enqueue(env.probeUrl(), entityOk("1"))
        assertEquals(DataResult.Success("1"), env.access.probe())

        env.clock.advance(Duration.ofHours(2))
        env.enqueueHandshake()
        env.http.enqueue(env.probeUrl(), entityOk("2"))
        assertEquals(DataResult.Success("2"), env.access.probe())

        assertEquals(2, env.http.callsTo(env.handshakeUrl).size)
        assertEquals(1, env.http.callsTo(env.timestampUrl).size, "the clock stays calibrated")
    }

    // ======================================================================================
    // Errors of the signed call
    // ======================================================================================

    @Test
    fun credentials_rejected_after_the_client_retry_is_SessionExpired() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = ReadEnv(store)
        env.enqueueHandshake()
        env.enqueueTimestamp()
        env.http.enqueue(env.probeUrl(), entityLoginRejected(SERVER_TEXT))
        env.enqueueTimestamp()
        env.http.enqueue(env.probeUrl(), entityLoginRejected(SERVER_TEXT))

        val result = env.access.probe()

        assertEquals(failure(DataError.SessionExpired(SERVER_TEXT)), result)
        assertEquals(2, env.http.callsTo(env.probeUrl()).size, "the client retries once")
        assertEquals(2, env.http.callsTo(env.timestampUrl).size, "first calibration + the recalibration of the retry")
        assertEquals(5, env.http.calls.size)
        // The session is NOT deleted: the user needs only the PIN again, not to choose the province again.
        assertEquals(readSession(), store.load())
        assertEquals(readSession(), env.sessions.current())
        assertEquals(0, store.clearCount)
        assertEquals(0, store.saveCount)
        assertEquals(emptyList(), env.loginRequests)
    }

    @Test
    fun credentials_rejected_once_then_ok_succeeds() = guarded {
        val env = ReadEnv()
        env.enqueueHandshake()
        env.enqueueTimestamp()
        env.http.enqueue(env.probeUrl(), entityLoginRejected(SERVER_TEXT))
        env.enqueueTimestamp()
        env.http.enqueue(env.probeUrl(), entityOk("1"))

        val result = env.access.probe()

        assertEquals(DataResult.Success("1"), result)
        assertEquals(2, env.http.callsTo(env.probeUrl()).size, "retried by the client once: not doubled here")
        assertEquals(2, env.http.callsTo(env.timestampUrl).size)
    }

    @Test
    fun an_application_error_is_ServerMessage_and_is_not_retried() = guarded {
        val env = ReadEnv()
        env.warmUp()
        env.http.enqueue(env.probeUrl(), entityApplicationError(SERVER_TEXT))

        val result = env.access.probe()

        assertEquals(failure(DataError.ServerMessage(SERVER_TEXT)), result)
        assertEquals(1, env.requestsSinceWarmUp.size)
    }

    @Test
    fun a_server_error_is_ServerMessage_and_is_not_retried() = guarded {
        val env = ReadEnv()
        env.warmUp()
        env.http.enqueue(env.probeUrl(), entityServerError(SERVER_TEXT))

        assertEquals(failure(DataError.ServerMessage(SERVER_TEXT)), env.access.probe())
        assertEquals(1, env.requestsSinceWarmUp.size)
    }

    @Test
    fun transport_failures_keep_their_kind_and_are_not_retried() = guarded {
        val env = ReadEnv()
        env.warmUp()
        env.http.enqueueFailure(env.probeUrl(), TransportException(null, "https://example.test/avis/x"))
        env.http.enqueueFailure(env.probeUrl(), TransportException(500, "https://example.test/avis/x"))
        env.http.enqueue(env.probeUrl(), "not json")

        assertEquals(failure(DataError.Offline), env.access.probe())
        assertEquals(failure(DataError.ServerUnavailable(500)), env.access.probe())
        assertEquals(failure(DataError.ProtocolChanged), env.access.probe())
        assertEquals(3, env.requestsSinceWarmUp.size)
    }

    @Test
    fun the_block_runs_inside_dataCall_so_a_stray_exception_is_Unknown_without_text() = guarded {
        val env = ReadEnv()
        env.warmUp()

        val result = env.access.run<String> { throw IllegalArgumentException("boom $TRAP") }

        assertEquals(failure(DataError.Unknown("IllegalArgumentException")), result)
        assertFalse(TRAP in result.toString())
    }

    // ======================================================================================
    // The signed access never logs in and never touches the session
    // ======================================================================================

    @Test
    fun it_never_logs_in_and_never_saves_or_clears_the_session() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = ReadEnv(store)
        env.enqueueHandshake()
        env.enqueueTimestamp()
        env.http.enqueue(env.probeUrl(), entityOk("1"))
        env.http.enqueue(env.probeUrl(), entityApplicationError(SERVER_TEXT))
        env.http.enqueue(env.probeUrl(), entityLoginRejected(SERVER_TEXT))
        env.enqueueTimestamp()
        env.http.enqueue(env.probeUrl(), entityLoginRejected(SERVER_TEXT))
        env.http.enqueueFailure(env.probeUrl(), TransportException(null, "https://example.test/avis/x"))

        assertIs<DataResult.Success<*>>(env.access.probe())
        assertIs<DataError.ServerMessage>(env.access.probe().error())
        assertIs<DataError.SessionExpired>(env.access.probe().error())
        assertEquals(failure(DataError.Offline), env.access.probe())

        assertEquals(0, store.saveCount)
        assertEquals(0, store.clearCount)
        assertEquals(emptyList(), env.loginRequests, "no login, no PIN request, ever")
        assertEquals(readSession(), env.sessions.current())
    }

    @Test
    fun a_missing_session_does_not_create_one() = guarded {
        val store = InMemorySessionStore()
        val env = ReadEnv(store)

        env.access.probe()

        assertEquals(0, store.saveCount)
        assertEquals(0, store.clearCount)
        assertNull(env.sessions.current())
        assertEquals(emptyList(), env.http.calls)
    }

    // ======================================================================================
    // Concurrency (technique of the plan: Gate + runCurrent)
    // ======================================================================================

    @Test
    fun concurrent_first_calls_calibrate_once() = guarded {
        val env = ReadEnv()
        env.enqueueHandshake()
        // The handshake is in the cache; the clock is NOT calibrated: the first signed calls race for GetTimestamp.
        assertIs<DataResult.Success<*>>(env.provinces.config(READ_PROVINCE))
        val timestamp = env.http.enqueueGated(env.timestampUrl, timestampReply())
        repeat(3) { env.http.enqueue(env.probeUrl(), entityOk("1")) }
        val results = mutableListOf<DataResult<String>>()

        repeat(3) { launch { results += env.access.probe() } }
        runCurrent()

        assertEquals(1, env.http.callsTo(env.timestampUrl).size, "ONE GetTimestamp in flight")
        assertEquals(0, env.http.callsTo(env.probeUrl()).size, "no method before the clock is calibrated")
        assertTrue(results.isEmpty(), "nobody has finished")

        timestamp.open()
        advanceUntilIdle()

        assertEquals(threeSuccesses, results)
        assertEquals(1, env.http.callsTo(env.timestampUrl).size, "one GetTimestamp in total")
        assertEquals(3, env.http.callsTo(env.probeUrl()).size)
    }

    @Test
    fun concurrent_first_calls_make_one_handshake_and_one_calibration() = guarded {
        val env = ReadEnv()
        val handshake = env.http.enqueueGated(env.handshakeUrl, handshakeReply())
        env.enqueueTimestamp()
        repeat(3) { env.http.enqueue(env.probeUrl(), entityOk("1")) }
        val results = mutableListOf<DataResult<String>>()

        repeat(3) { launch { results += env.access.probe() } }
        runCurrent()

        assertEquals(1, env.http.calls.size, "one handshake in flight, nothing else")
        assertEquals(1, env.http.callsTo(env.handshakeUrl).size)
        assertTrue(results.isEmpty())

        handshake.open()
        advanceUntilIdle()

        assertEquals(threeSuccesses, results)
        assertEquals(1, env.http.callsTo(env.handshakeUrl).size)
        assertEquals(1, env.http.callsTo(env.timestampUrl).size)
        assertEquals(3, env.http.callsTo(env.probeUrl()).size)
    }

    @Test
    fun concurrent_rejected_calls_recalibrate_once() = guarded {
        val env = ReadEnv()
        env.warmUp()
        // Three calls in flight together; the server rejects all three (stale clock), then accepts the retries.
        val rejections = List(3) { env.http.enqueueGated(env.probeUrl(), entityLoginRejected(SERVER_TEXT)) }
        repeat(3) { env.http.enqueue(env.probeUrl(), entityOk("1")) }
        val recalibration = env.http.enqueueGated(env.timestampUrl, timestampReply())
        val results = mutableListOf<DataResult<String>>()

        repeat(3) { launch { results += env.access.probe() } }
        runCurrent()
        assertEquals(3, env.requestsSinceWarmUp.count { it.url == env.probeUrl() }, "three requests in flight")
        rejections.forEach { it.open() }
        runCurrent()

        assertEquals(1, env.requestsSinceWarmUp.count { it.url == env.timestampUrl }, "ONE recalibration in flight, not three")
        assertTrue(results.isEmpty(), "nobody has finished")

        recalibration.open()
        advanceUntilIdle()

        assertEquals(threeSuccesses, results)
        assertEquals(2, env.http.callsTo(env.timestampUrl).size, "the warm-up and one recalibration for the three callers")
        assertEquals(6, env.http.callsTo(env.probeUrl()).size, "each caller retried once")
    }

    // ======================================================================================
    // The session changes while a read is running (logout, another donor)
    // ======================================================================================

    private fun otherDonor() = Session(READ_PROVINCE, Credentials(DonorIdentity("12", "9999"), TEST_SALTED))

    @Test
    fun logout_while_the_province_is_checked_sends_no_signed_request() = guarded {
        val env = ReadEnv()
        val handshake = env.http.enqueueGated(env.handshakeUrl, handshakeReply())
        var outcome: DataResult<String>? = null
        launch { outcome = env.access.probe() }
        runCurrent()
        assertEquals(1, env.http.calls.size, "the handshake is in flight")

        env.sessions.end()
        handshake.open()
        advanceUntilIdle()

        assertEquals(failure(DataError.NotLoggedIn), outcome)
        assertEquals(listOf(env.handshakeUrl), env.http.calls.map { it.url }, "no GetTimestamp, no method: nothing is signed with the credentials of a user who left")
    }

    @Test
    fun another_donor_logging_in_while_the_province_is_checked_sends_no_signed_request() = guarded {
        val env = ReadEnv()
        val handshake = env.http.enqueueGated(env.handshakeUrl, handshakeReply())
        var outcome: DataResult<String>? = null
        launch { outcome = env.access.probe() }
        runCurrent()

        env.sessions.start(otherDonor())
        handshake.open()
        advanceUntilIdle()

        assertEquals(failure(DataError.NotLoggedIn), outcome)
        assertEquals(listOf(env.handshakeUrl), env.http.calls.map { it.url })
    }

    @Test
    fun logout_while_the_signed_request_is_in_flight_discards_the_response() = guarded {
        val env = ReadEnv()
        env.warmUp()
        val gate = env.http.enqueueGated(env.probeUrl(), entityOk("1"))
        var outcome: DataResult<String>? = null
        launch { outcome = env.access.probe() }
        runCurrent()
        assertEquals(1, env.requestsSinceWarmUp.size, "the request left before the logout: it cannot be taken back")

        env.sessions.end()
        gate.open()
        advanceUntilIdle()

        assertEquals(failure(DataError.NotLoggedIn), outcome, "the data of a user who left are not handed to anyone")
        assertEquals(1, env.requestsSinceWarmUp.size)
        assertNull(env.sessions.current())
    }

    @Test
    fun another_donor_logging_in_while_the_signed_request_is_in_flight_discards_the_response() = guarded {
        val env = ReadEnv()
        env.warmUp()
        val gate = env.http.enqueueGated(env.probeUrl(), entityOk("1"))
        var outcome: DataResult<String>? = null
        launch { outcome = env.access.probe() }
        runCurrent()

        env.sessions.start(otherDonor())
        gate.open()
        advanceUntilIdle()

        assertEquals(failure(DataError.NotLoggedIn), outcome, "the answer of the old donor is not shown as the new donor's")
        assertEquals(otherDonor(), env.sessions.current())
    }

    @Test
    fun the_failure_of_a_user_who_left_is_discarded_too() = guarded {
        val env = ReadEnv()
        env.warmUp()
        val gate = env.http.enqueueGated(env.probeUrl(), entityApplicationError(SERVER_TEXT))
        var outcome: DataResult<String>? = null
        launch { outcome = env.access.probe() }
        runCurrent()

        env.sessions.end()
        gate.open()
        advanceUntilIdle()

        assertEquals(failure(DataError.NotLoggedIn), outcome, "not the text of the server to a screen of nobody")
    }

    @Test
    fun the_same_session_saved_again_while_a_read_runs_does_not_discard_it() = guarded {
        val env = ReadEnv()
        env.warmUp()
        val gate = env.http.enqueueGated(env.probeUrl(), entityOk("1"))
        var outcome: DataResult<String>? = null
        launch { outcome = env.access.probe() }
        runCurrent()

        env.sessions.start(readSession())
        gate.open()
        advanceUntilIdle()

        assertEquals(DataResult.Success("1"), outcome, "an equal session is the same user")
    }

    @Test
    fun logout_while_the_clock_is_calibrated_discards_the_response() = guarded {
        // Residual of the design: the calibration is inside AvisClient (not modified), so the method request may leave
        // after the logout; what is guaranteed is that its answer is not delivered.
        val env = ReadEnv()
        env.enqueueHandshake()
        val timestamp = env.http.enqueueGated(env.timestampUrl, timestampReply())
        env.http.enqueue(env.probeUrl(), entityOk("1"))
        var outcome: DataResult<String>? = null
        launch { outcome = env.access.probe() }
        runCurrent()

        env.sessions.end()
        timestamp.open()
        advanceUntilIdle()

        assertEquals(failure(DataError.NotLoggedIn), outcome)
    }

    // ======================================================================================
    // Cancellation
    // ======================================================================================

    private suspend fun TestScope.assertCancelledAt(stage: String, env: ReadEnv, gate: Gate) {
        var outcome: DataResult<String>? = null
        // backgroundScope: a call that could not be cancelled must FAIL the assertions, not hang the test cleanup.
        val job = backgroundScope.launch { outcome = env.access.probe() }
        runCurrent()
        assertFalse(job.isCompleted, "$stage: the call is waiting for the server")
        val before = env.http.calls.size

        job.cancel()
        runCurrent()

        assertTrue(job.isCompleted, "$stage: cancelled at once")
        assertNull(outcome, "$stage: a cancelled call returns nothing, not a Failure nobody reads")
        gate.open()
        advanceUntilIdle()
        assertEquals(before, env.http.calls.size, "$stage: no request after the cancellation")
    }

    @Test
    fun cancellation_propagates() = guarded {
        // While the method is in flight.
        val inMethod = ReadEnv()
        inMethod.warmUp()
        val methodGate = inMethod.http.enqueueGated(inMethod.probeUrl(), entityOk("1"))
        assertCancelledAt("method", inMethod, methodGate)

        // While the clock is being calibrated.
        val inTimestamp = ReadEnv()
        inTimestamp.enqueueHandshake()
        val timestampGate = inTimestamp.http.enqueueGated(inTimestamp.timestampUrl, timestampReply())
        assertCancelledAt("timestamp", inTimestamp, timestampGate)

        // While the province is being checked.
        val inHandshake = ReadEnv()
        val handshakeGate = inHandshake.http.enqueueGated(inHandshake.handshakeUrl, handshakeReply())
        assertCancelledAt("handshake", inHandshake, handshakeGate)
    }

    @Test
    fun cancellation_does_not_poison_the_next_call() = guarded {
        val env = ReadEnv()
        env.warmUp()
        val gate = env.http.enqueueGated(env.probeUrl(), entityOk("1"))
        val job = backgroundScope.launch { env.access.probe() }
        runCurrent()
        job.cancel()
        runCurrent()
        gate.open()
        advanceUntilIdle()

        env.http.enqueue(env.probeUrl(), entityOk("2"))
        assertEquals(DataResult.Success("2"), env.access.probe())
    }

    @Test
    fun a_cancelled_waiter_for_the_session_returns_nothing() = guarded {
        // The store is slow (the load waits for a gate): a cancelled caller must not get a Failure.
        val release = CompletableDeferred<Unit>()
        val slow = object : SessionStore {
            override suspend fun load(): Session? {
                release.await()
                return readSession()
            }

            override suspend fun save(session: Session) = error("a read access never saves")

            override suspend fun clear() = error("a read access never clears")
        }
        val env = ReadEnv(slow)
        var outcome: DataResult<String>? = null
        val job = backgroundScope.launch { outcome = env.access.probe() }
        runCurrent()
        job.cancel()
        runCurrent()
        release.complete(Unit)
        advanceUntilIdle()

        assertTrue(job.isCompleted)
        assertNull(outcome)
        assertEquals(0, env.http.calls.size)
    }

    // ======================================================================================
    // The store
    // ======================================================================================

    @Test
    fun session_store_failure_is_Unknown() = guarded {
        val store = ThrowingStore()
        val env = ReadEnv(store)

        val result = env.access.probe()

        assertEquals(failure(DataError.Unknown("IllegalStateException")), result)
        assertFalse(TRAP in result.toString())
        assertEquals(0, env.http.calls.size, "no request without a session")

        // The failure is not remembered: when the store works again the call works.
        store.failLoad = false
        env.warmUp()
        env.http.enqueue(env.probeUrl(), entityOk("1"))
        assertEquals(DataResult.Success("1"), env.access.probe())
    }

    // ======================================================================================
    // Timestamp in both forms (A1)
    // ======================================================================================

    @Test
    fun timestamp_reply_in_both_forms_calibrates() = guarded {
        for (quoted in listOf(false, true)) {
            val env = ReadEnv()
            env.enqueueHandshake()
            env.enqueueTimestamp(quotedLiteral = quoted)
            env.http.enqueue(env.probeUrl(), entityOk("1"))

            assertEquals(DataResult.Success("1"), env.access.probe(), "quoted literal = $quoted")
            assertEquals(listOf(env.handshakeUrl, env.timestampUrl, env.probeUrl()), env.http.calls.map { it.url })
        }
    }

    @Test
    fun a_timestamp_that_is_not_a_timestamp_is_ProtocolChanged_and_sends_no_method() = guarded {
        val env = ReadEnv()
        env.enqueueHandshake()
        env.http.enqueue(env.timestampUrl, """{"d":"not-a-timestamp"}""")

        assertEquals(failure(DataError.ProtocolChanged), env.access.probe())
        assertEquals(0, env.http.callsTo(env.probeUrl()).size)
    }

    // ======================================================================================
    // Privacy and surface
    // ======================================================================================

    @Test
    fun results_and_errors_never_print_the_secrets() = guarded {
        val env = ReadEnv()
        env.warmUp()
        env.http.enqueue(env.probeUrl(), entityApplicationError("Il donatore 12|3456 $TRAP non esiste"))
        env.http.enqueueFailure(env.probeUrl(), TransportException(500, "x", IllegalStateException("body $TRAP $TEST_SALTED")))
        env.http.enqueueFailure(env.probeUrl(), IllegalStateException("body $TRAP $TEST_SALTED"))

        val results = listOf(env.access.probe(), env.access.probe(), env.access.probe())

        assertEquals("Failure(error=ServerMessage(***))", results[0].toString())
        assertEquals(failure(DataError.ServerUnavailable(500)), results[1])
        assertEquals(failure(DataError.Unknown("IllegalStateException")), results[2])
        for (result in results) {
            for (secret in listOf(TRAP, TEST_SALTED, "12|3456", "3456")) {
                assertFalse(secret in result.toString(), "$secret leaked in $result")
            }
        }
    }

    @Test
    fun Signed_prints_nothing() {
        val env = ReadEnv()
        val signed = Signed(readSession().credentials, env.clients.clientFor(READ_ROOT), ProvinceConfig(1, mapOf("k" to TRAP)))

        val text = signed.toString()

        assertEquals("Signed(***)", text)
    }

    @Test
    fun the_access_keeps_only_its_collaborators() {
        assertEquals(
            setOf(SessionManager::class.java, ProvinceRepository::class.java, ProvinceClients::class.java),
            instanceFields(SignedAccess::class.java).map { it.type }.toSet(),
        )
        assertEquals(3, instanceFields(SignedAccess::class.java).size)
        assertEquals(
            setOf(Credentials::class.java, AvisClient::class.java, ProvinceConfig::class.java, FormFiles::class.java),
            instanceFields(Signed::class.java).map { it.type }.toSet(),
        )
        assertEquals(emptyList(), instanceFields(SignedAccess::class.java).filter { it.type == String::class.java })
    }

    @Test
    fun the_surface_is_one_suspend_function_returning_DataResult() {
        val methods = publicApiMethods(SignedAccess::class.java)
        assertEquals(listOf("run"), methods.map { it.name })
        assertTrue(isSuspend(methods.single()))
        assertEquals(DataResult::class.java, rawClass(suspendResultType(methods.single())))
    }
}
