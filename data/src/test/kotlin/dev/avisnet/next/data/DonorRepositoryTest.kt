package dev.avisnet.next.data

import dev.avisnet.next.protocol.TransportException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The Tesserino: `DonatoreWS.GetEntities` and, only when the section name is missing, `SezioneWS.ReadByKey`. */
@OptIn(ExperimentalCoroutinesApi::class)
class DonorRepositoryTest {
    private companion object {
        const val TRAP = "TRAP-3392-DONOR"
        const val SERVER_TEXT = "Testo del server"
    }

    private fun DataResult<*>.error(): DataError = (this as? DataResult.Failure)?.error ?: error("expected a failure, got $this")

    private fun DataResult<Tesserino?>.tesserino(): Tesserino = (this as? DataResult.Success)?.value ?: error("expected a Tesserino, got $this")

    private class Env(store: SessionStore = InMemorySessionStore(readSession())) {
        val read = ReadEnv(store)
        val repo = DonorRepository(read.access)
        val donorUrl = read.entityUrl("Donatore", "GetEntities")
        val sectionUrl = read.entityUrl("Sezione", "ReadByKey")
    }

    // ======================================================================================
    // The call
    // ======================================================================================

    @Test
    fun tesserino_sends_ConsideraDonazioniAnnullate_from_the_handshake_flag() = guarded {
        val cases = listOf<Pair<Map<String, String>, Boolean>>(
            mapOf("ConsideraDonazioniAnnullate" to "1") to true,
            mapOf("ConsideraDonazioniAnnullate" to "true") to true,
            mapOf("ConsideraDonazioniAnnullate" to "0") to false,
            mapOf("ConsideraDonazioniAnnullate" to "") to false,
            emptyMap<String, String>() to false,
        )
        for ((flags, expected) in cases) {
            val env = Env()
            env.read.warmUp(handshakeReply(flags = flags))
            env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow())))

            env.repo.tesserino()

            val argument = sentArgument(env.read.requestsSinceWarmUp.single())
            assertEquals(expected, argument.getValue("ConsideraDonazioniAnnullate").jsonPrimitive.boolean, "flags $flags")
        }
    }

    @Test
    fun tesserino_asks_for_the_donor_of_the_session() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow())))

        env.repo.tesserino()

        val argument = sentArgument(env.read.requestsSinceWarmUp.single())
        val key = argument.getValue("DonatoreKey").jsonObject
        assertEquals(12, key.getValue("IDSezione").jsonPrimitive.content.toInt())
        assertEquals(3456, key.getValue("Numero").jsonPrimitive.content.toInt())
        assertEquals(1, argument.getValue("MaxRows").jsonPrimitive.content.toInt())
    }

    @Test
    fun tesserino_returns_the_profile() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow())))

        val result = env.repo.tesserino()

        val tesserino = result.tesserino()
        assertEquals("Mario", tesserino.profile.person.firstName)
        assertEquals("Rossi", tesserino.profile.person.lastName)
        assertEquals("AB/000123", tesserino.profile.card.displayNumber)
        assertEquals("Sezione di Prova", tesserino.sectionName)
        assertFalse(tesserino.sectionNameUnavailable)
        assertEquals(1, env.read.requestsSinceWarmUp.size, "one request: the section is there already")
    }

    @Test
    fun empty_null_or_absent_result_is_Success_null() = guarded {
        for (result in listOf("[]", "null", null, "\"\"")) {
            val env = Env()
            env.read.warmUp()
            env.read.http.enqueue(env.donorUrl, entityOk(result))

            val outcome = env.repo.tesserino()

            assertEquals(DataResult.Success(null), outcome, "Result = $result")
            assertEquals(1, env.read.requestsSinceWarmUp.size, "no section is asked for a donor that is not there")
        }
    }

    @Test
    fun a_result_of_the_wrong_shape_is_ProtocolChanged() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityOk("5"))
        env.read.http.enqueue(env.donorUrl, entityOk("[1, 2]"))

        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.repo.tesserino())
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.repo.tesserino())
    }

    // ======================================================================================
    // The section name
    // ======================================================================================

    @Test
    fun section_name_fallback_is_fetched_only_when_missing() = guarded {
        // Present: one request to DonatoreWS, none to SezioneWS.
        val present = Env()
        present.read.warmUp()
        present.read.http.enqueue(present.donorUrl, entityOk(resultOf(donorRow(section = "Sezione di Prova"))))
        assertEquals("Sezione di Prova", present.repo.tesserino().tesserino().sectionName)
        assertEquals(1, present.read.http.callsTo(present.donorUrl).size)
        assertEquals(0, present.read.http.callsTo(present.sectionUrl).size)

        // Missing, with the id of the section of the card: SezioneWS.ReadByKey, the argument is the bare number.
        val missing = Env()
        missing.read.warmUp()
        missing.read.http.enqueue(missing.donorUrl, entityOk(resultOf(donorRow(section = null, cardSectionId = 12))))
        missing.read.http.enqueue(missing.sectionUrl, entityOk("""{"Descrizione":"Sezione Letta"}"""))
        val looked = missing.repo.tesserino().tesserino()
        assertEquals("Sezione Letta", looked.sectionName)
        assertFalse(looked.sectionNameUnavailable)
        assertEquals(1, missing.read.http.callsTo(missing.donorUrl).size)
        val sectionCall = missing.read.http.callsTo(missing.sectionUrl).single()
        val argument = sentEntity(sectionCall).getValue("Argument")
        assertEquals(JsonPrimitive(12), argument, "the argument is the number, not an object")
    }

    @Test
    fun no_section_and_no_section_id_means_no_fallback() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow(section = null, cardSectionId = null))))

        val tesserino = env.repo.tesserino().tesserino()

        assertNull(tesserino.sectionName)
        assertFalse(tesserino.sectionNameUnavailable, "no lookup was needed or possible")
        assertEquals(0, env.read.http.callsTo(env.sectionUrl).size)
        assertEquals(1, env.read.requestsSinceWarmUp.size)
    }

    @Test
    fun a_section_that_is_not_found_leaves_the_name_null() = guarded {
        for (result in listOf("null", "\"\"", """{"Descrizione":"   "}""", """{"Altro":1}""")) {
            val env = Env()
            env.read.warmUp()
            env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow(section = null))))
            env.read.http.enqueue(env.sectionUrl, entityOk(result))

            val outcome = env.repo.tesserino()

            assertNull(outcome.tesserino().sectionName, "Result = $result")
            assertFalse(outcome.tesserino().sectionNameUnavailable, "Result = $result: the server answered, the section is just not there")
            assertEquals("Mario", outcome.tesserino().profile.person.firstName)
        }
    }

    @Test
    fun section_fallback_failure_keeps_the_profile() = guarded {
        val failures = listOf<Pair<String, (Env) -> Unit>>(
            "http 500" to { env -> env.read.http.enqueueFailure(env.sectionUrl, TransportException(500, "https://example.test/avis/x")) },
            "offline" to { env -> env.read.http.enqueueFailure(env.sectionUrl, TransportException(null, "https://example.test/avis/x")) },
            "application error" to { env -> env.read.http.enqueue(env.sectionUrl, entityApplicationError(SERVER_TEXT)) },
            "server error" to { env -> env.read.http.enqueue(env.sectionUrl, entityServerError(SERVER_TEXT)) },
            "section is not an object" to { env -> env.read.http.enqueue(env.sectionUrl, entityOk("5")) },
            "not json" to { env -> env.read.http.enqueue(env.sectionUrl, "not json") },
            "stray exception" to { env -> env.read.http.enqueueFailure(env.sectionUrl, IllegalStateException("body $TRAP")) },
            "credentials rejected twice" to { env ->
                env.read.http.enqueue(env.sectionUrl, entityLoginRejected(SERVER_TEXT))
                env.read.enqueueTimestamp()
                env.read.http.enqueue(env.sectionUrl, entityLoginRejected(SERVER_TEXT))
            },
        )
        for ((label, enqueue) in failures) {
            val env = Env()
            env.read.warmUp()
            env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow(section = null))))
            enqueue(env)

            val outcome = env.repo.tesserino()

            val tesserino = assertIs<DataResult.Success<Tesserino?>>(outcome, label).value
            assertNotNull(tesserino, label)
            assertNull(tesserino.sectionName, label)
            assertTrue(tesserino.sectionNameUnavailable, "$label: the screen can tell a failed lookup from a missing section")
            assertEquals("Mario", tesserino.profile.person.firstName, "$label: the profile is not lost")
            assertFalse(TRAP in outcome.toString() + tesserino, label)
        }
    }

    @Test
    fun section_fallback_cancellation_is_not_swallowed() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow(section = null))))
        val gate = env.read.http.enqueueGated(env.sectionUrl, entityOk("""{"Descrizione":"Sezione Letta"}"""))
        var outcome: DataResult<Tesserino?>? = null
        // backgroundScope: a fallback that cannot be cancelled must FAIL the assertions, not hang the cleanup.
        val job = backgroundScope.launch { outcome = env.repo.tesserino() }
        runCurrent()
        assertEquals(1, env.read.http.callsTo(env.sectionUrl).size, "the fallback is in flight")

        job.cancel()
        runCurrent()

        assertTrue(job.isCompleted)
        assertNull(outcome, "the cancellation is not turned into a Success without the section name")
        gate.open()
        advanceUntilIdle()
        assertNull(outcome)
    }

    // ======================================================================================
    // The session changes while the Tesserino is read
    // ======================================================================================

    @Test
    fun logout_while_the_profile_is_in_flight_returns_NotLoggedIn_and_no_Tesserino() = guarded {
        val env = Env()
        env.read.warmUp()
        val gate = env.read.http.enqueueGated(env.donorUrl, entityOk(resultOf(donorRow())))
        var outcome: DataResult<Tesserino?>? = null
        launch { outcome = env.repo.tesserino() }
        runCurrent()

        env.read.sessions.end()
        gate.open()
        advanceUntilIdle()

        assertEquals(DataResult.Failure(DataError.NotLoggedIn), outcome)
    }

    @Test
    fun logout_while_the_section_is_looked_up_returns_NotLoggedIn_and_no_Tesserino() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow(section = null))))
        val gate = env.read.http.enqueueGated(env.sectionUrl, entityOk("""{"Descrizione":"Sezione Letta"}"""))
        var outcome: DataResult<Tesserino?>? = null
        launch { outcome = env.repo.tesserino() }
        runCurrent()

        env.read.sessions.end()
        gate.open()
        advanceUntilIdle()

        assertEquals(DataResult.Failure(DataError.NotLoggedIn), outcome)
    }

    // ======================================================================================
    // Failures of the profile
    // ======================================================================================

    @Test
    fun profile_failure_is_a_Failure() = guarded {
        val cases = listOf<Pair<(Env) -> Unit, DataError>>(
            { env: Env -> env.read.http.enqueueFailure(env.donorUrl, TransportException(null, "https://example.test/avis/x")) } to DataError.Offline,
            { env: Env -> env.read.http.enqueueFailure(env.donorUrl, TransportException(503, "https://example.test/avis/x")) } to DataError.ServerUnavailable(503),
            { env: Env -> env.read.http.enqueue(env.donorUrl, entityApplicationError(SERVER_TEXT)) } to DataError.ServerMessage(SERVER_TEXT),
            { env: Env -> env.read.http.enqueue(env.donorUrl, entityServerError(SERVER_TEXT)) } to DataError.ServerMessage(SERVER_TEXT),
            { env: Env -> env.read.http.enqueue(env.donorUrl, "not json") } to DataError.ProtocolChanged,
            { env: Env ->
                env.read.http.enqueue(env.donorUrl, entityLoginRejected(SERVER_TEXT))
                env.read.enqueueTimestamp()
                env.read.http.enqueue(env.donorUrl, entityLoginRejected(SERVER_TEXT))
            } to DataError.SessionExpired(SERVER_TEXT),
        )
        for ((enqueue, expected) in cases) {
            val env = Env()
            env.read.warmUp()
            enqueue(env)

            assertEquals(DataResult.Failure(expected), env.repo.tesserino(), "$expected")
            assertEquals(0, env.read.http.callsTo(env.sectionUrl).size, "no fallback without a profile")
        }
    }

    @Test
    fun no_session_is_NotLoggedIn_without_requests() = guarded {
        val env = Env(InMemorySessionStore())

        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.repo.tesserino())
        assertEquals(0, env.read.http.calls.size)
    }

    @Test
    fun a_blocked_province_is_reported_before_any_signed_request() = guarded {
        val env = Env()
        env.read.enqueueHandshake(handshakeReply(provinceStatus = "0"))

        val error = env.repo.tesserino().error()

        assertIs<DataError.ProvinceDisabled>(error)
        assertEquals(listOf(env.read.handshakeUrl), env.read.http.calls.map { it.url })
    }

    @Test
    fun the_repository_never_logs_in_and_never_touches_the_session() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = Env(store)
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityOk(resultOf(donorRow(section = null))))
        env.read.http.enqueue(env.sectionUrl, entityApplicationError(SERVER_TEXT))
        env.read.http.enqueue(env.donorUrl, entityLoginRejected(SERVER_TEXT))
        env.read.enqueueTimestamp()
        env.read.http.enqueue(env.donorUrl, entityLoginRejected(SERVER_TEXT))

        env.repo.tesserino()
        env.repo.tesserino()

        assertEquals(0, store.saveCount)
        assertEquals(0, store.clearCount)
        assertEquals(emptyList(), env.read.loginRequests)
        val allowed = setOf(env.donorUrl, env.sectionUrl, env.read.timestampUrl)
        assertTrue(env.read.requestsSinceWarmUp.all { it.url in allowed }, "only DonatoreWS, SezioneWS and the clock")
        assertEquals(readSession(), env.read.sessions.current())
    }

    // ======================================================================================
    // Privacy and surface
    // ======================================================================================

    @Test
    fun toString_is_redacted() = guarded {
        val env = Env()
        env.read.warmUp()
        val row = donorRow(
            section = "Sezione $TRAP",
            extra = mapOf("Nome" to JsonPrimitive("Nome$TRAP"), "Email" to JsonPrimitive("mail$TRAP@x.it"), "TelefonoPortatile" to JsonPrimitive("333$TRAP")),
        )
        env.read.http.enqueue(env.donorUrl, entityOk(resultOf(row)))

        val result = env.repo.tesserino()
        val tesserino = result.tesserino()

        assertEquals("Tesserino(***)", tesserino.toString())
        assertEquals("DataResult.Success(***)", result.toString())
        // ...while the data are there for the screen.
        assertEquals("Sezione $TRAP", tesserino.sectionName)
        assertEquals("Nome$TRAP", tesserino.profile.person.firstName)
        for (text in listOf(tesserino.toString(), result.toString(), tesserino.profile.toString())) {
            assertFalse(TRAP in text, text)
            assertFalse("Mario" in text || "Rossi" in text || "3456" in text, text)
        }
    }

    @Test
    fun failures_never_print_the_text_of_the_server() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.donorUrl, entityApplicationError("Il donatore 12|3456 $TRAP non esiste"))

        val result = env.repo.tesserino()

        assertEquals("Failure(error=ServerMessage(***))", result.toString())
        assertEquals("Il donatore 12|3456 $TRAP non esiste", (result.error() as DataError.ServerMessage).text)
    }

    @Test
    fun the_surface_is_one_suspend_function_returning_DataResult_and_the_repository_keeps_only_the_access() {
        val methods = publicApiMethods(DonorRepository::class.java)
        assertEquals(listOf("tesserino"), methods.map { it.name })
        assertTrue(isSuspend(methods.single()))
        assertEquals(DataResult::class.java, rawClass(suspendResultType(methods.single())))
        assertEquals(listOf(SignedAccess::class.java), instanceFields(DonorRepository::class.java).map { it.type })
    }

    @Test
    fun Tesserino_keeps_the_profile_and_the_section_name_and_nothing_else() {
        assertEquals(
            setOf("profile", "sectionName", "sectionNameUnavailable"),
            instanceFields(Tesserino::class.java).map { it.name }.toSet(),
        )
    }
}
