package dev.avisnet.next.data

import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.DonorIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Every concurrency test here follows the same technique (single-threaded `runTest`): the store calls are
 * held by a [Gate], the callers are started with `launch` + `runCurrent()`, the test asserts what has (and
 * has NOT) started, then opens the gate. Each of them turns red if the `Mutex` of [SessionManager] is removed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {
    private fun sessionOf(number: Int) = Session(
        SelectedProvince("12", "https://example.test/avis"),
        Credentials(DonorIdentity("12", "$number"), TEST_SALTED),
    )

    private val s1 = sessionOf(1)
    private val s2 = sessionOf(2)

    /**
     * A store that records every call (`load:start`, `load:end`, ...), can fail the next call of a kind and can
     * hold each call at a [Gate]. Used only under `runTest` (single thread: the lists are not thread-safe).
     */
    private class ScriptedStore(var stored: Session? = null) : SessionStore {
        val events = mutableListOf<String>()
        val loadGates = ArrayDeque<Gate>()
        val saveGates = ArrayDeque<Gate>()
        val clearGates = ArrayDeque<Gate>()
        var failNextLoad: Throwable? = null
        var failNextSave: Throwable? = null
        var failNextClear: Throwable? = null

        fun count(kind: String) = events.count { it == "$kind:start" }

        private fun consume(error: Throwable?, reset: () -> Unit) {
            if (error != null) {
                reset()
                throw error
            }
        }

        override suspend fun load(): Session? {
            events += "load:start"
            loadGates.removeFirstOrNull()?.await()
            consume(failNextLoad) { failNextLoad = null }
            events += "load:end"
            return stored
        }

        override suspend fun save(session: Session) {
            events += "save:start"
            saveGates.removeFirstOrNull()?.await()
            consume(failNextSave) { failNextSave = null }
            stored = session
            events += "save:end"
        }

        override suspend fun clear() {
            events += "clear:start"
            clearGates.removeFirstOrNull()?.await()
            consume(failNextClear) { failNextClear = null }
            stored = null
            events += "clear:end"
        }
    }

    // ---- sequential behaviour ----

    @Test
    fun current_loads_from_the_store_once() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        assertEquals(s1, manager.current())
        assertEquals(s1, manager.current())
        assertEquals(1, store.count("load"))
    }

    @Test
    fun an_empty_store_is_loaded_once_too() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        assertNull(manager.current())
        assertNull(manager.current())
        assertEquals(1, store.count("load"))
    }

    @Test
    fun start_saves_then_caches() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        manager.start(s1)
        assertEquals(listOf("save:start", "save:end"), store.events)
        assertEquals(s1, store.stored)
        // The memory is the truth after a start: no load.
        assertEquals(s1, manager.current())
        assertEquals(0, store.count("load"))
    }

    @Test
    fun start_failure_keeps_previous_state() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        manager.start(s1)
        store.failNextSave = IllegalStateException("disk full")
        // Not `assertSame`: the save crosses a `withContext(NonCancellable)`, where the coroutines debug mode (on under
        // tests) re-creates the exception to enrich its stack trace. The type and the text are what the caller sees.
        assertEquals("disk full", assertFailsWith<IllegalStateException> { manager.start(s2) }.message)
        assertEquals(s1, manager.current())
        assertEquals(s1, store.stored)
        // The lock was released: a later start works.
        manager.start(s2)
        assertEquals(s2, manager.current())
    }

    @Test
    fun a_failed_first_start_does_not_hide_the_stored_session() = runTest {
        // Never loaded, the save fails: the memory is untouched, so the stored session is still what `current()` loads.
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        store.failNextSave = IllegalStateException("disk full")
        assertFailsWith<IllegalStateException> { manager.start(s2) }
        assertEquals(s1, manager.current())
    }

    @Test
    fun end_clears_memory_even_if_the_store_fails() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        manager.start(s1)
        store.failNextClear = IllegalStateException("cannot delete")
        // Not `assertSame`: `end()` crosses a `withContext`, where the coroutines debug mode (on under tests)
        // re-creates the exception to enrich its stack trace. The type and the text are what the caller sees.
        val error = assertFailsWith<IllegalStateException> { manager.end() }
        assertEquals("cannot delete", error.message)
        assertNull(manager.current())
        // The data were NOT deleted from the store (the caller tells the user), and the store is not re-read.
        assertEquals(s1, store.stored)
        assertEquals(0, store.count("load"))
        // The lock was released: a retry succeeds.
        manager.end()
        assertNull(store.stored)
    }

    @Test
    fun end_clears_memory_even_if_the_store_fails_before_any_load() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        store.failNextClear = IllegalStateException("cannot delete")
        assertFailsWith<IllegalStateException> { manager.end() }
        // Never loaded before the logout: the old session must not come back from the store.
        assertNull(manager.current())
        assertEquals(0, store.count("load"))
    }

    @Test
    fun end_then_current_is_null_and_store_is_empty() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        manager.start(s1)
        manager.end()
        assertNull(manager.current())
        assertNull(store.stored)
        assertEquals(1, store.count("clear"))
        assertEquals(0, store.count("load"))
    }

    @Test
    fun end_on_a_manager_that_never_loaded_clears_the_store() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        manager.end()
        assertNull(store.stored)
        assertNull(manager.current())
        assertEquals(0, store.count("load"))
    }

    @Test
    fun current_retries_after_a_failed_load() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val failure = IllegalStateException("unreadable")
        store.failNextLoad = failure
        assertSame(failure, assertFailsWith<IllegalStateException> { manager.current() })
        assertEquals(s1, manager.current())
        assertEquals(2, store.count("load"))
        // Now it is loaded: no third load.
        assertEquals(s1, manager.current())
        assertEquals(2, store.count("load"))
    }

    // ---- concurrency (Gate + runCurrent) ----

    @Test
    fun end_waits_for_a_start_in_progress() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        val saveGate = Gate().also { store.saveGates += it }
        val start = launch { manager.start(s1) }
        runCurrent()
        assertEquals(listOf("save:start"), store.events)
        val end = launch { manager.end() }
        runCurrent()
        // The save is still in flight and the logout has not touched the store.
        assertEquals(listOf("save:start"), store.events)
        assertFalse(start.isCompleted)
        assertFalse(end.isCompleted)
        saveGate.open()
        advanceUntilIdle()
        assertEquals(listOf("save:start", "save:end", "clear:start", "clear:end"), store.events)
        assertNull(manager.current())
        assertNull(store.stored)
    }

    @Test
    fun start_waits_for_a_logout_in_progress() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val clearGate = Gate().also { store.clearGates += it }
        val end = launch { manager.end() }
        val start = launch(start = CoroutineStart.LAZY) { manager.start(s2) }
        try {
            runCurrent()
            assertEquals(listOf("clear:start"), store.events)
            start.start()
            runCurrent()
            assertEquals(listOf("clear:start"), store.events)
            assertFalse(start.isCompleted)
        } finally {
            // `end()` is not cancellable: if an assertion above fails the gate must still open, or `runTest` waits forever.
            clearGate.open()
        }
        advanceUntilIdle()
        assertTrue(end.isCompleted && start.isCompleted)
        assertEquals(listOf("clear:start", "clear:end", "save:start", "save:end"), store.events)
        assertEquals(s2, manager.current())
    }

    @Test
    fun two_starts_do_not_overlap() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        val first = Gate().also { store.saveGates += it }
        val second = Gate().also { store.saveGates += it }
        launch { manager.start(s1) }
        launch { manager.start(s2) }
        runCurrent()
        // Exactly one save in flight.
        assertEquals(listOf("save:start"), store.events)
        first.open()
        runCurrent()
        assertEquals(listOf("save:start", "save:end", "save:start"), store.events)
        second.open()
        advanceUntilIdle()
        assertEquals(listOf("save:start", "save:end", "save:start", "save:end"), store.events)
        assertEquals(s2, manager.current())
    }

    @Test
    fun concurrent_current_calls_cause_one_load() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val gate = Gate().also { store.loadGates += it }
        val callers = List(5) { async { manager.current() } }
        runCurrent()
        // One load, still in flight; nobody has finished.
        assertEquals(listOf("load:start"), store.events)
        assertTrue(callers.none { it.isCompleted })
        gate.open()
        advanceUntilIdle()
        assertEquals(1, store.count("load"))
        assertEquals(List(5) { s1 }, callers.map { it.await() })
    }

    @Test
    fun current_waits_for_a_start_in_progress() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        val saveGate = Gate().also { store.saveGates += it }
        launch { manager.start(s1) }
        runCurrent()
        val reader = async { manager.current() }
        runCurrent()
        // The reader must not answer `null` (the state before the start) while the save is in flight.
        assertFalse(reader.isCompleted)
        assertEquals(listOf("save:start"), store.events)
        saveGate.open()
        advanceUntilIdle()
        assertEquals(s1, reader.await())
        assertEquals(0, store.count("load"))
    }

    // ---- cancellation ----

    @Test
    fun a_start_cancelled_while_waiting_for_the_lock_leaves_the_state_and_releases_the_lock() = runTest {
        // The wait for the lock stays cancellable: only the save and the assignment, once the lock is held, are not.
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        assertEquals(s1, manager.current())
        val saveGate = Gate().also { store.saveGates += it }
        val first = launch { manager.start(s2) }
        runCurrent()
        assertEquals(1, store.count("save"))
        // `backgroundScope` and a `finally` for the gate: if the wait could NOT be cancelled the test must fail on the
        // assertion below, not hang in the cleanup of `runTest` waiting for a call that cannot be cancelled.
        val waiting = backgroundScope.launch { manager.start(sessionOf(3)) }
        try {
            runCurrent()
            waiting.cancel()
            runCurrent()
            // The cancelled caller is gone at once, while the save of the first one is still in flight.
            assertTrue(waiting.isCancelled && waiting.isCompleted)
            assertFalse(first.isCompleted)
        } finally {
            saveGate.open()
        }
        advanceUntilIdle()
        assertEquals(1, store.count("save"), "the cancelled start never reached the store")
        assertEquals(s2, manager.current())
        assertEquals(s2, store.stored)
        // The lock is free again.
        manager.start(s1)
        assertEquals(s1, manager.current())
    }

    @Test
    fun a_start_cancelled_during_the_save_completes_it_and_memory_and_disk_agree() = runTest {
        // A real store writes inside `withContext(IO)` and a cancellation during the write lets the file be written and
        // then throws: without `NonCancellable` the disk would hold the new session and the memory the old one.
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        assertEquals(s1, manager.current())
        val saveGate = Gate().also { store.saveGates += it }
        val start = backgroundScope.launch { manager.start(s2) }
        try {
            runCurrent()
            assertEquals(1, store.count("save"))
            start.cancel()
            runCurrent()
        } finally {
            saveGate.open()
        }
        // `runCurrent`, not `advanceUntilIdle`: the latter does not wait for the work of the `backgroundScope`.
        runCurrent()
        assertTrue(start.isCompleted)
        assertEquals(s2, store.stored)
        assertEquals(s2, manager.current(), "the memory follows the disk")
        assertEquals(0, store.count("clear"))
        // The lock was released.
        manager.start(s1)
        assertEquals(s1, manager.current())
    }

    @Test
    fun a_cancelled_load_is_not_marked_as_loaded() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        store.loadGates += Gate()
        val reader = launch { manager.current() }
        runCurrent()
        reader.cancel()
        advanceUntilIdle()
        assertEquals(s1, manager.current())
        assertEquals(2, store.count("load"))
    }

    @Test
    fun end_runs_to_completion_when_its_caller_is_cancelled() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        assertEquals(s1, manager.current())
        val clearGate = Gate().also { store.clearGates += it }
        val end = launch { manager.end() }
        try {
            runCurrent()
            assertEquals("clear:start", store.events.last())
            end.cancel()
            runCurrent()
        } finally {
            // The user left the screen, but the credentials must still go (and an assertion failure must not hang the test).
            clearGate.open()
        }
        advanceUntilIdle()
        assertEquals("clear:end", store.events.last())
        assertNull(store.stored)
        assertNull(manager.current())
    }

    @Test
    fun a_logout_cancelled_while_waiting_for_the_lock_still_logs_out() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        val saveGate = Gate().also { store.saveGates += it }
        launch { manager.start(s1) }
        runCurrent()
        val end = launch { manager.end() }
        runCurrent()
        end.cancel()
        runCurrent()
        saveGate.open()
        advanceUntilIdle()
        assertEquals(listOf("save:start", "save:end", "clear:start", "clear:end"), store.events)
        assertNull(store.stored)
        assertNull(manager.current())
    }

    // ---- the generation: a logout wins over a login that was in flight ----

    @Test
    fun the_generation_moves_only_with_a_logout() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val first = manager.generation()
        manager.current()
        manager.start(s2)
        assertEquals(first, manager.generation(), "reading and starting a session do not change it")
        manager.end()
        val afterOne = manager.generation()
        assertTrue(afterOne != first)
        manager.end()
        assertTrue(manager.generation() != afterOne, "every logout moves it, even on an empty session")
    }

    @Test
    fun a_failed_logout_moves_the_generation_too() = runTest {
        // The memory is already empty when `clear()` throws: a login that was in flight must not bring a session back.
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val before = manager.generation()
        store.failNextClear = IllegalStateException("cannot delete")
        assertFailsWith<IllegalStateException> { manager.end() }
        assertTrue(manager.generation() != before)
    }

    @Test
    fun startIf_saves_when_no_logout_happened() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        assertTrue(manager.startIf(manager.generation(), s1))
        assertEquals(listOf("save:start", "save:end"), store.events)
        assertEquals(s1, manager.current())
        assertEquals(s1, store.stored)
        assertEquals(0, store.count("load"))
    }

    @Test
    fun startIf_does_nothing_after_a_logout() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val expected = manager.generation()
        manager.end()
        store.events.clear()
        assertFalse(manager.startIf(expected, s2))
        assertEquals(emptyList(), store.events, "the store is not even touched")
        assertNull(store.stored)
        assertNull(manager.current())
        // A fresh generation works again.
        assertTrue(manager.startIf(manager.generation(), s2))
        assertEquals(s2, manager.current())
    }

    @Test
    fun startIf_checks_the_generation_inside_the_lock() = runTest {
        // `current()` holds the lock (its load is held); a logout and then a `startIf` queue behind it. When the lock
        // is free the logout runs first: the check of `startIf` must be made NOW, with the lock, not before waiting.
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val loadGate = Gate().also { store.loadGates += it }
        val reader = launch { manager.current() }
        runCurrent()
        val expected = manager.generation()
        val end = launch { manager.end() }
        runCurrent()
        var saved: Boolean? = null
        val late = launch { saved = manager.startIf(expected, s2) }
        runCurrent()
        assertFalse(end.isCompleted || late.isCompleted || reader.isCompleted)
        loadGate.open()
        advanceUntilIdle()
        assertEquals(false, saved)
        assertEquals(0, store.count("save"), "nothing was saved after the logout")
        assertNull(store.stored)
        assertNull(manager.current())
    }

    @Test
    fun a_logout_queued_behind_a_startIf_in_progress_comes_after_it() = runTest {
        // The opposite order: the save is under way when the logout arrives; the logout waits, and the end state is empty.
        val store = ScriptedStore()
        val manager = SessionManager(store)
        val saveGate = Gate().also { store.saveGates += it }
        val expected = manager.generation()
        var saved: Boolean? = null
        launch { saved = manager.startIf(expected, s1) }
        runCurrent()
        val end = launch { manager.end() }
        runCurrent()
        assertFalse(end.isCompleted)
        saveGate.open()
        advanceUntilIdle()
        assertEquals(true, saved)
        assertEquals(listOf("save:start", "save:end", "clear:start", "clear:end"), store.events)
        assertNull(store.stored)
        assertNull(manager.current())
    }

    @Test
    fun startIf_failure_keeps_the_previous_state_and_releases_the_lock() = runTest {
        val store = ScriptedStore()
        val manager = SessionManager(store)
        manager.start(s1)
        store.failNextSave = IllegalStateException("disk full")
        val error = assertFailsWith<IllegalStateException> { manager.startIf(manager.generation(), s2) }
        assertEquals("disk full", error.message)
        assertEquals(s1, manager.current())
        assertEquals(s1, store.stored)
        assertTrue(manager.startIf(manager.generation(), s2))
        assertEquals(s2, manager.current())
    }

    @Test
    fun a_startIf_cancelled_during_the_save_completes_it() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        assertEquals(s1, manager.current())
        val saveGate = Gate().also { store.saveGates += it }
        val expected = manager.generation()
        val start = backgroundScope.launch { manager.startIf(expected, s2) }
        try {
            runCurrent()
            start.cancel()
            runCurrent()
        } finally {
            saveGate.open()
        }
        runCurrent()
        assertEquals(s2, store.stored)
        assertEquals(s2, manager.current())
    }

    @Test
    fun a_startIf_cancelled_while_waiting_for_the_lock_saves_nothing() = runTest {
        val store = ScriptedStore(stored = s1)
        val manager = SessionManager(store)
        val loadGate = Gate().also { store.loadGates += it }
        launch { manager.current() }
        runCurrent()
        val expected = manager.generation()
        val waiting = backgroundScope.launch { manager.startIf(expected, s2) }
        try {
            runCurrent()
            waiting.cancel()
            runCurrent()
            assertTrue(waiting.isCompleted, "the wait for the lock is cancellable")
        } finally {
            loadGate.open()
        }
        advanceUntilIdle()
        assertEquals(0, store.count("save"))
        assertEquals(s1, manager.current())
    }

    // ---- InMemorySessionStore and the public surface ----

    @Test
    fun InMemorySessionStore_roundtrip() = runTest {
        val store = InMemorySessionStore()
        assertNull(store.load())
        store.save(s1)
        assertEquals(s1, store.load())
        store.save(s2)
        assertEquals(s2, store.load())
        store.clear()
        assertNull(store.load())
        assertEquals(2, store.saveCount)
        assertEquals(1, store.clearCount)
        assertEquals(s1, InMemorySessionStore(s1).load())
        // Wired to the manager end to end.
        val manager = SessionManager(InMemorySessionStore(s1))
        assertEquals(s1, manager.current())
        manager.end()
        assertNull(manager.current())
    }

    @Test
    fun the_public_surface_of_the_session_port_and_manager() {
        fun names(cls: Class<*>) = publicApiMethods(cls).map { it.name }
        assertEquals(listOf("clear", "load", "save"), names(SessionStore::class.java))
        assertEquals(listOf("current", "end", "generation", "start", "startIf"), names(SessionManager::class.java))
        assertEquals(listOf("clear", "load", "save"), names(InMemorySessionStore::class.java))
        for (cls in listOf(SessionStore::class.java, SessionManager::class.java, InMemorySessionStore::class.java)) {
            for (method in publicApiMethods(cls)) {
                // The generation is a plain read of a number (never waits for the lock: a login must not queue behind a store).
                if (cls == SessionManager::class.java && method.name == "generation") {
                    assertEquals(Long::class.javaPrimitiveType, method.returnType)
                    assertEquals(0, method.parameterTypes.size)
                    continue
                }
                assertTrue(isSuspend(method), "${cls.simpleName}.${method.name} is not suspend")
                // Nothing that could carry a PIN: only a Session goes in.
                assertTrue(method.parameterTypes.none { it == String::class.java }, "${method.name} takes a String")
            }
        }
        // Nothing but the store, the lock and the cached state: no PIN, no contact.
        assertEquals(
            setOf("store", "lock", "loaded", "session", "generation"),
            instanceFields(SessionManager::class.java).map { it.name }.toSet(),
        )
    }
}
