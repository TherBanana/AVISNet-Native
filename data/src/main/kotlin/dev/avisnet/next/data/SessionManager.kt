package dev.avisnet.next.data

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The session in memory, backed by a [SessionStore].
 *
 * The first [current] loads from the store; afterwards the memory is the truth. [current], [start], [startIf] and
 * [end] never overlap (an internal [Mutex]): two readers cause a single `load`, and a logout waits for a save in
 * progress. It does not log, caches nothing but the [Session], and never sees the PIN.
 *
 * **A logout wins over a login that was in flight.** The mutex only serializes the calls to the store: a login lasts
 * much longer than any of them (the network request comes before the save), so a logout can run completely while a
 * login is waiting for the server. That is what the **generation** is for: [end] moves it, a login reads it
 * ([generation]) BEFORE it starts and saves with [startIf], which saves only if the generation is still the same,
 * the check being made inside the lock together with the save. A logout that happened in between means the user
 * asked to leave: the session of that login is dropped and the credentials do not come back to the disk.
 *
 * `internal`: it hands out the [Session] with the credentials, so it is not part of the public surface of the data
 * layer (the donor-facing type is [SessionInfo]). Only `DataLayer` builds it. (The [SessionStore] that `:app` implements
 * does hold the credentials, by contract: it is the one that persists them; see [SessionInfo].)
 *
 * Errors of the store are not mapped here: they propagate to the caller (the repository maps them with
 * `dataCall`).
 */
internal class SessionManager(private val store: SessionStore) {
    private val lock = Mutex()
    private var loaded = false
    private var session: Session? = null

    // Written only inside [lock] (by `end`); read without it, so that reading it never waits for a store call.
    @Volatile
    private var generation = 0L

    /**
     * The current session, or `null`. Loads from the store the first time. If `load()` throws the exception
     * propagates and the state is NOT marked as loaded: the next call tries again.
     */
    suspend fun current(): Session? = lock.withLock {
        if (!loaded) {
            session = store.load()
            loaded = true
        }
        session
    }

    /**
     * The generation of the session: a number that every [end] moves. A login reads it before it starts anything and
     * hands it back to [startIf]. It does not wait for the lock (a login must not queue behind a slow store).
     */
    fun generation(): Long = generation

    /**
     * Saves [session] in the store and then keeps it in memory, whatever the generation (see [startIf] for what a login
     * uses). If the save fails the exception propagates and the memory stays as it was.
     *
     * **Do not use it for a login**: it does not look at the generation, so a logout that ran while the login was in
     * flight would be undone (the credentials would come back to the disk). A login uses [startIf]. Nothing calls
     * this function today.
     *
     * Once the lock is held, the save and the assignment are NOT cancellable ([persist]).
     */
    suspend fun start(session: Session) {
        lock.withLock { persist(session) }
    }

    /**
     * Like [start], but only if no logout ([end]) happened since [expected] was read with [generation]: returns `true`
     * when the session was saved, `false` when it was NOT (the store is not even touched). The check and the save are
     * made under the same lock as [end], so a logout cannot slip in between: it waits for this save and then clears it.
     */
    suspend fun startIf(expected: Long, session: Session): Boolean = lock.withLock {
        if (generation != expected) return@withLock false
        persist(session)
        true
    }

    /**
     * The save and the assignment as ONE step that a cancellation cannot split: a real store writes inside
     * `withContext(Dispatchers.IO)`, and a cancellation during the write lets the file be written and then throws; if the
     * assignment came after, the disk would hold a session and the memory the old one. Only the work under the lock is
     * protected: waiting for the lock stays cancellable. So `store.save` must return in finite time, like `clear`
     * (see [SessionStore]): a `save` that never returns holds the lock for ever and blocks every later login AND the
     * logout ([end] also waits for the lock and for `clear`, and cannot be cancelled either).
     */
    private suspend fun persist(session: Session) {
        withContext(NonCancellable) {
            store.save(session)
            this@SessionManager.session = session
            loaded = true
        }
    }

    /**
     * Logout: moves the [generation], forgets the session in memory **first**, then calls `store.clear()`. If `clear()`
     * throws, the exception propagates (the memory is already empty and the generation already moved: the caller must
     * tell the user that the stored data were not deleted, and a login that was in flight will not save its session).
     *
     * It runs to completion even if the caller is cancelled once it has started (e.g. the user leaves the
     * screen): a cancelled logout must not leave credentials in the store. It still waits its turn behind a
     * save in progress.
     */
    suspend fun end() {
        withContext(NonCancellable) {
            lock.withLock {
                generation++
                session = null
                loaded = true
                store.clear()
            }
        }
    }
}
