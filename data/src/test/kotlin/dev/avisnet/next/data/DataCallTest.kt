package dev.avisnet.next.data

import dev.avisnet.next.protocol.InvalidServerTimestampException
import dev.avisnet.next.protocol.MalformedResponseException
import dev.avisnet.next.protocol.ProtocolError
import dev.avisnet.next.protocol.ProtocolException
import dev.avisnet.next.protocol.TransportException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException

@OptIn(ExperimentalCoroutinesApi::class)
class DataCallTest {
    private val secret = "SECRET-TEXT"

    private suspend fun failureOf(loginAttempt: Boolean = false, throwable: Throwable): DataError {
        val result = dataCall<Unit>(loginAttempt) { throw throwable }
        return (result as DataResult.Failure).error
    }

    private suspend fun fails(error: ProtocolError, loginAttempt: Boolean = false): DataError =
        failureOf(loginAttempt, ProtocolException(error))

    // ---- success ----

    @Test
    fun success_wraps_the_value() = runTest {
        assertEquals(DataResult.Success(42), dataCall { 42 })
        assertEquals(DataResult.Success(Unit), dataCall { })
        assertEquals(DataResult.Success(null), dataCall<String?> { null })
        assertEquals(DataResult.Success(7), dataCall(loginAttempt = true) { 7 })
    }

    @Test
    fun dataCall_runs_the_block_once_and_never_retries() = runTest {
        var runs = 0
        val result = dataCall<Unit> {
            runs++
            throw TransportException(null, "Network failure with example.test/avis")
        }
        assertEquals(DataResult.Failure(DataError.Offline), result)
        assertEquals(1, runs)
        // It does not wait either: no virtual time passed.
        assertEquals(0L, testScheduler.currentTime)

        // Whatever the exception is, the block runs once (also a plain IOException from another transport).
        for (failure in listOf<Exception>(java.io.IOException("x"), IllegalStateException("x"), ProtocolException(ProtocolError.Server("x")))) {
            runs = 0
            dataCall<Unit> {
                runs++
                throw failure
            }
            assertEquals(1, runs, failure::class.java.simpleName)
        }
    }

    // ---- cancellation and Error [RF4] ----

    @Test
    fun cancellation_exception_is_rethrown_untouched() = runTest {
        val original = CancellationException("cancelled by the user")
        val thrown = assertFailsWith<CancellationException> { dataCall<Unit> { throw original } }
        assertTrue(original === thrown, "the same instance, not a copy and not a wrapper")
        // Also with loginAttempt, and for the subclasses that kotlinx and the JDK throw.
        val javaCancellation = java.util.concurrent.CancellationException("java")
        assertTrue(javaCancellation === assertFailsWith<CancellationException> { dataCall<Unit>(loginAttempt = true) { throw javaCancellation } })
    }

    @Test
    fun timeout_cancellation_is_rethrown() = runTest {
        assertFailsWith<TimeoutCancellationException> {
            dataCall<Unit> { withTimeout(10) { delay(1_000) } }
        }
        assertEquals(10L, testScheduler.currentTime, "the timeout fired on its own virtual time")
    }

    @Test
    fun cancelling_the_calling_coroutine_stops_the_block() = runTest {
        var finished = false
        var result: DataResult<String>? = null
        val job = launch {
            result = dataCall {
                delay(1_000)
                finished = true
                "late"
            }
        }
        runCurrent()
        assertFalse(job.isCompleted, "the block is still waiting")

        job.cancel()
        advanceUntilIdle()

        assertTrue(job.isCancelled)
        assertFalse(finished, "the block never resumed after the cancellation")
        assertNull(result, "no Failure, no Success: nothing is returned to a cancelled caller")
    }

    @Test
    fun a_cancellation_that_surfaces_after_a_suspension_is_still_rethrown() = runTest {
        val gate = CompletableDeferred<Unit>()
        var result: DataResult<Unit>? = null
        val job = launch { result = dataCall { gate.await() } }
        runCurrent()
        gate.cancel(CancellationException("from the callee"))
        advanceUntilIdle()
        assertNull(result)
        assertTrue(job.isCancelled)
    }

    @Test
    fun interrupted_exception_is_rethrown_untouched() = runTest {
        val interrupted = InterruptedException("stop")
        assertTrue(interrupted === assertFailsWith<InterruptedException> { dataCall<Unit> { throw interrupted } })
        assertTrue(interrupted === assertFailsWith<InterruptedException> { dataCall<Unit>(loginAttempt = true) { throw interrupted } })
        // After a suspension too.
        assertTrue(
            interrupted === assertFailsWith<InterruptedException> {
                dataCall<Unit> {
                    delay(1)
                    throw interrupted
                }
            },
        )
        // The module does not touch the interruption flag of the thread: nothing here restores or clears it.
        assertFalse(Thread.currentThread().isInterrupted)
    }

    @Test
    fun a_cancelled_caller_is_never_given_a_failure_even_if_the_block_wraps_the_cancellation() = runTest {
        var result: DataResult<Unit>? = null
        val job = launch {
            result = dataCall {
                try {
                    delay(1_000)
                } catch (cancellation: CancellationException) {
                    // A callee that converts the cancellation into another exception.
                    throw IllegalStateException("wrapped", cancellation)
                }
            }
        }
        runCurrent()
        job.cancel()
        advanceUntilIdle()
        assertNull(result, "a cancelled caller must not get a Failure")
        assertTrue(job.isCancelled)
    }

    @Test
    fun a_failure_of_a_live_caller_is_still_mapped_when_the_cause_is_a_cancellation() = runTest {
        // The cause is the cancellation of ANOTHER operation: the caller is alive, so this is an error like any other.
        val result = dataCall<Unit> { throw IllegalStateException("wrap", CancellationException("elsewhere")) }
        assertEquals(DataResult.Failure(DataError.Unknown("IllegalStateException")), result)
    }

    private class FakeFatal(text: String) : Error(text)

    @Test
    fun errors_are_not_caught() = runTest {
        val errors = listOf<Error>(
            OutOfMemoryError(),
            StackOverflowError(),
            AssertionError(secret),
            NotImplementedError(),
            FakeFatal(secret),
        )
        for (error in errors) {
            assertTrue(error === assertFailsWith<Error> { dataCall<Unit> { throw error } }, error::class.java.simpleName)
            assertTrue(error === assertFailsWith<Error> { dataCall<Unit>(loginAttempt = true) { throw error } })
            // After a suspension too.
            assertTrue(
                error === assertFailsWith<Error> {
                    dataCall<Unit> {
                        delay(1)
                        throw error
                    }
                },
            )
        }
    }

    // ---- Unknown keeps only the class name ----

    @Test
    fun unknown_exception_keeps_only_the_class_name() = runTest {
        val error = failureOf(throwable = IllegalStateException(secret))
        assertEquals(DataError.Unknown("IllegalStateException"), error)
        assertFalse(secret in error.toString())
        assertFalse(secret in DataResult.Failure(error).toString())
    }

    @Test
    fun an_exception_with_a_secret_in_its_cause_leaks_nothing() = runTest {
        val error = failureOf(throwable = RuntimeException("outer", IllegalArgumentException(secret)))
        assertEquals(DataError.Unknown("RuntimeException"), error)
        assertFalse(secret in error.toString())
    }

    @Test
    fun illegal_argument_and_serialization_leaks_become_Unknown_without_text() = runTest {
        for ((throwable, name) in listOf(
            IllegalArgumentException(secret) to "IllegalArgumentException",
            SerializationException(secret) to "SerializationException",
            NumberFormatException(secret) to "NumberFormatException",
            java.io.UncheckedIOException(secret, java.io.IOException(secret)) to "UncheckedIOException",
        )) {
            val error = failureOf(throwable = throwable)
            assertEquals(DataError.Unknown(name), error)
            assertFalse(secret in error.toString())
        }
    }

    @Test
    fun an_anonymous_exception_class_has_no_name_to_keep() = runTest {
        val anonymous = object : RuntimeException(secret) {}
        assertEquals(DataError.Unknown(null), failureOf(throwable = anonymous))
    }

    // ---- ProtocolError x loginAttempt [RF2] ----

    @Test
    fun protocol_errors_map_by_context() = runTest {
        val text = "testo del server"
        // (error, expected on a normal call, expected on a login attempt)
        val table = listOf(
            Triple(ProtocolError.Server(text), DataError.ServerMessage(text), DataError.ServerMessage(text)),
            Triple(ProtocolError.CredentialsRejected(text), DataError.SessionExpired(text), DataError.LoginRejected(text)),
            Triple(ProtocolError.Application(text), DataError.ServerMessage(text), DataError.LoginRejected(text)),
            Triple(ProtocolError.Malformed("Malformed reply: fixed reason"), DataError.ProtocolChanged, DataError.ProtocolChanged),
        )
        assertEquals(4, table.size)
        for ((error, normal, login) in table) {
            assertEquals(normal, fails(error, loginAttempt = false), "$error, loginAttempt=false")
            assertEquals(login, fails(error, loginAttempt = true), "$error, loginAttempt=true")
        }
    }

    @Test
    fun credentials_rejected_on_a_signed_call_is_SessionExpired_with_text() = runTest {
        val error = fails(ProtocolError.CredentialsRejected("PIN scaduto"))
        assertEquals(DataError.SessionExpired("PIN scaduto"), error)
        assertFalse("PIN scaduto" in error.toString())
    }

    @Test
    fun wrong_pin_at_login_is_LoginRejected_not_SessionExpired() = runTest {
        val login = fails(ProtocolError.Application("PIN errato"), loginAttempt = true)
        assertEquals(DataError.LoginRejected("PIN errato"), login)
        assertFalse(login is DataError.SessionExpired)
        // The same exception in another context is just a message from the server.
        assertEquals(DataError.ServerMessage("PIN errato"), fails(ProtocolError.Application("PIN errato")))
    }

    @Test
    fun a_rejection_at_login_is_never_SessionExpired() = runTest {
        // CredentialsRejected is also what a signed call raises when the session is stale; at login there is no session.
        assertEquals(DataError.LoginRejected("x"), fails(ProtocolError.CredentialsRejected("x"), loginAttempt = true))
        assertEquals(DataError.SessionExpired("x"), fails(ProtocolError.CredentialsRejected("x"), loginAttempt = false))
    }

    @Test
    fun application_without_text_gives_null_text() = runTest {
        assertEquals(DataError.ServerMessage(null), fails(ProtocolError.Application(null)))
        assertEquals(DataError.ServerMessage(null), fails(ProtocolError.Server(null)))
        assertEquals(DataError.SessionExpired(null), fails(ProtocolError.CredentialsRejected(null)))
        assertEquals(DataError.LoginRejected(null), fails(ProtocolError.Application(null), loginAttempt = true))
        assertEquals(DataError.LoginRejected(null), fails(ProtocolError.CredentialsRejected(null), loginAttempt = true))
    }

    @Test
    fun malformed_protocol_text_is_dropped() = runTest {
        val error = fails(ProtocolError.Malformed(secret))
        assertEquals(DataError.ProtocolChanged, error)
        assertFalse(secret in error.toString())
    }

    // ---- TransportException [RF1] ----

    private fun transport(kind: TransportFailureKind, status: Int? = null, type: String? = "SocketTimeoutException") =
        TransportException(status, "Network failure with example.test/avis", TransportFailure(kind, type))

    @Test
    fun every_TransportFailureKind_has_a_mapping() = runTest {
        val expected = mapOf(
            TransportFailureKind.TIMEOUT to DataError.Timeout,
            TransportFailureKind.NETWORK to DataError.Offline,
            TransportFailureKind.TLS to DataError.SecureConnectionFailed,
            TransportFailureKind.INSECURE_URL to DataError.SecureConnectionFailed,
            TransportFailureKind.HTTP_STATUS to DataError.ServerUnavailable(503),
            TransportFailureKind.RESPONSE_TOO_LARGE to DataError.ProtocolChanged,
            TransportFailureKind.INVALID_URL to DataError.ProtocolChanged,
            TransportFailureKind.UNEXPECTED to DataError.ServerUnavailable(null),
        )
        // A new kind must be decided here, not silently fall into a default.
        assertEquals(TransportFailureKind.entries.toSet(), expected.keys)
        for ((kind, error) in expected) {
            val status = if (kind == TransportFailureKind.HTTP_STATUS) 503 else null
            assertEquals(error, failureOf(throwable = transport(kind, status)), kind.name)
            assertEquals(error, failureOf(loginAttempt = true, throwable = transport(kind, status)), "$kind at login")
        }
    }

    @Test
    fun http_status_comes_from_the_exception() = runTest {
        for (status in listOf(301, 404, 429, 500, 503)) {
            assertEquals(DataError.ServerUnavailable(status), failureOf(throwable = transport(TransportFailureKind.HTTP_STATUS, status)))
        }
        assertEquals(DataError.ServerUnavailable(null), failureOf(throwable = transport(TransportFailureKind.HTTP_STATUS, null)))
    }

    @Test
    fun a_transport_exception_without_our_cause_is_read_by_status() = runTest {
        assertEquals(DataError.ServerUnavailable(503), failureOf(throwable = TransportException(503, "HTTP 503 from example.test/avis")))
        assertEquals(DataError.Offline, failureOf(throwable = TransportException(null, "Network failure with example.test/avis")))
        // A foreign cause (another HttpPort) is not ours: it is neither read nor leaked.
        val foreign = TransportException(null, "failure", java.io.IOException(secret))
        assertEquals(DataError.Offline, failureOf(throwable = foreign))
        val foreignWithStatus = TransportException(500, "failure", IllegalStateException(secret))
        assertEquals(DataError.ServerUnavailable(500), failureOf(throwable = foreignWithStatus))
    }

    @Test
    fun the_message_of_a_transport_exception_is_not_carried_over() = runTest {
        val error = failureOf(throwable = TransportException(502, "HTTP 502 from $secret/path"))
        assertEquals(DataError.ServerUnavailable(502), error)
        assertFalse(secret in error.toString())
    }

    @Test
    fun a_login_attempt_does_not_change_transport_errors() = runTest {
        // The UI shows a generic message for these at login (a retry is a new attempt, so no automatic retry).
        assertEquals(DataError.Timeout, failureOf(loginAttempt = true, throwable = transport(TransportFailureKind.TIMEOUT)))
        assertEquals(DataError.ServerUnavailable(500), failureOf(loginAttempt = true, throwable = transport(TransportFailureKind.HTTP_STATUS, 500)))
    }

    // ---- other exceptions of the protocol ----

    @Test
    fun malformed_and_invalid_timestamp_are_ProtocolChanged() = runTest {
        assertEquals(DataError.ProtocolChanged, failureOf(throwable = MalformedResponseException("Malformed ASMX response (not valid JSON)")))
        assertEquals(DataError.ProtocolChanged, failureOf(throwable = InvalidServerTimestampException(secret)))
        assertEquals(DataError.ProtocolChanged, failureOf(throwable = InvalidServerTimestampException(secret, IllegalStateException(secret))))
        assertEquals(DataError.ProtocolChanged, failureOf(loginAttempt = true, throwable = MalformedResponseException("x")))
        assertFalse(secret in failureOf(throwable = InvalidServerTimestampException(secret)).toString())
    }

    // ---- a real AvisClient over a fake transport ----

    private val method = "GetSomething"

    @Test
    fun real_client_failure_end_to_end() = runTest {
        // HTTP 500 from the transport: the client does not retry, and neither does dataCall.
        run {
            val env = DataTestEnv()
            val url = env.serviceUrl("DonatoreWS", method)
            env.http.enqueueFailure(url, TransportException(500, "HTTP 500 from example.test/avis/Server/WebServices/DonatoreWS.asmx/$method"))
            val result = dataCall { env.client.custom(env.credentials, "DonatoreWS", method) }
            assertEquals(DataResult.Failure(DataError.ServerUnavailable(500)), result)
            assertEquals(1, env.http.callsTo(url).size)
        }
        // A network failure.
        run {
            val env = DataTestEnv()
            val url = env.serviceUrl("DonatoreWS", method)
            env.http.enqueueFailure(url, TransportException(null, "Network failure with example.test/avis"))
            val result = dataCall { env.client.custom(env.credentials, "DonatoreWS", method) }
            assertEquals(DataResult.Failure(DataError.Offline), result)
            assertEquals(1, env.http.callsTo(url).size)
        }
        // LoginOR rejected twice: the client recalibrates and retries ONCE (two calls, not three), then SessionExpired.
        run {
            val env = DataTestEnv()
            val url = env.serviceUrl("DonatoreWS", method)
            env.http.enqueue(url, customLoginRejected("Account bloccato"))
            env.http.enqueue(env.timestampUrl, timestampReply())
            env.http.enqueue(url, customLoginRejected("Account bloccato"))
            val result = dataCall { env.client.custom(env.credentials, "DonatoreWS", method) }
            assertEquals(DataResult.Failure(DataError.SessionExpired("Account bloccato")), result)
            assertEquals(2, env.http.callsTo(url).size, "one retry, not two")
            assertEquals(1, env.http.callsTo(env.timestampUrl).size)
            assertEquals(3, env.http.calls.size)
            assertFalse("Account bloccato" in result.toString())
        }
    }

    @Test
    fun real_client_login_rejection_and_application_errors() = runTest {
        // The same envelopes at a login attempt.
        run {
            val env = DataTestEnv()
            val url = env.serviceUrl("DonatoreWS", method)
            env.http.enqueue(url, customLoginRejected("PIN scaduto"))
            env.http.enqueue(env.timestampUrl, timestampReply())
            env.http.enqueue(url, customLoginRejected("PIN scaduto"))
            val result = dataCall(loginAttempt = true) { env.client.custom(env.credentials, "DonatoreWS", method) }
            assertEquals(DataResult.Failure(DataError.LoginRejected("PIN scaduto")), result)
        }
        // MethodOR failed: a message from the server, one request.
        run {
            val env = DataTestEnv()
            val url = env.serviceUrl("DonatoreWS", method)
            env.http.enqueue(url, customMethodError("Nessuna disponibilita"))
            val result = dataCall { env.client.custom(env.credentials, "DonatoreWS", method) }
            assertEquals(DataResult.Failure(DataError.ServerMessage("Nessuna disponibilita")), result)
            assertEquals(1, env.http.calls.size)
        }
    }

    @Test
    fun real_client_malformed_bodies_are_ProtocolChanged() = runTest {
        val env = DataTestEnv()
        val url = env.serviceUrl("DonatoreWS", method)
        env.http.enqueue(url, "this is not json $secret")
        val garbled = dataCall { env.client.custom(env.credentials, "DonatoreWS", method) }
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), garbled)
        assertFalse(secret in garbled.toString())

        // An invalid server timestamp during calibration.
        val uncalibrated = DataTestEnv(calibrated = false)
        uncalibrated.http.enqueue(uncalibrated.timestampUrl, """{"d":"not-a-timestamp"}""")
        val badClock = dataCall { uncalibrated.client.custom(uncalibrated.credentials, "DonatoreWS", method) }
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), badClock)
    }

    @Test
    fun real_client_success_returns_the_reply() = runTest {
        val env = DataTestEnv()
        env.http.enqueue(env.serviceUrl("DonatoreWS", method), customOk("""{"Result":["12|3456"]}"""))
        val result = dataCall { env.client.custom(env.credentials, "DonatoreWS", method) }
        assertTrue(result is DataResult.Success)
        assertEquals("""["12|3456"]""", result.value.getValue("Result").toString())
        assertEquals("DataResult.Success(***)", result.toString())
    }
}
