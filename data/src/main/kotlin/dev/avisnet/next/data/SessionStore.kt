package dev.avisnet.next.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Persistence port of the [Session]. `:data` only defines it (and an in-memory implementation): the
 * encrypted one belongs to `:app`, which also owns the serialization format of a [Session].
 *
 * Contract for the implementation in `:app`:
 * - Encryption **at rest** with a key of the Android Keystore (not exportable; e.g. AES-GCM;
 *   `setUserAuthenticationRequired` is up to `:app`).
 * - `allowBackup="false"` and/or `dataExtractionRules` / `fullBackupContent` that exclude the file
 *   (docs/api/00-overview.md sec. 9).
 * - [clear] really **deletes** the file and the keys (logout) and must succeed even if the file is corrupt. Like [save], it
 *   returns in finite time (see there): a `clear()` that hangs blocks the logins.
 * - [load] does **not** throw for an unreadable file, an invalidated key or an unknown format version: it
 *   returns `null` and deletes the leftover (the user logs in again). A key store that fails for a moment is different:
 *   `null` too, but nothing is deleted, so the session is back at the next start.
 * - [save] is atomic (temporary file + rename).
 * - No logging, not even the type of an exception together with its message.
 * - The PIN is never saved (a [Session] does not hold it).
 * - The calls are `suspend` and use the I/O dispatcher of the implementation: `:data` assumes none.
 */
interface SessionStore {
    /** The saved session, or `null` if there is none. */
    suspend fun load(): Session?

    /**
     * Saves [session]. The caller does NOT cancel it halfway: once the lock of the session is held, the save and the
     * update of the memory are one non-cancellable step (a cancellation during the write must not leave the disk with a
     * session and the memory with the old one). So it must return in finite time, also on error: never wait for the user or
     * for the network. A `save` that never returns holds the lock of the session for ever: it blocks every later login
     * AND the logout, and nothing can cancel it.
     */
    suspend fun save(session: Session)

    /**
     * Deletes whatever [save] wrote. It MUST return in finite time, also on error: never wait for the user, the network or
     * anything that can hang. The logout runs it under the lock of the session and is not cancellable (a cancelled logout
     * must not leave the credentials behind): a `clear()` that never returns blocks every later read of the session and every
     * login, and the login that is stuck behind it keeps the guard of the access operations, so every later `requestPin`,
     * `login` and `shortLogin` answers `AlreadyInProgress` for ever.
     */
    suspend fun clear()
}

/**
 * A [SessionStore] that keeps the session in memory only (tests, and a first `:app` without persistence).
 * Thread-safe.
 */
class InMemorySessionStore(initial: Session? = null) : SessionStore {
    private val lock = Mutex()
    private var session: Session? = initial

    // Written only while holding [lock]; read lock-free by the tests.
    @Volatile
    internal var saveCount: Int = 0
        private set

    @Volatile
    internal var clearCount: Int = 0
        private set

    override suspend fun load(): Session? = lock.withLock { session }

    override suspend fun save(session: Session) {
        lock.withLock {
            this.session = session
            saveCount++
        }
    }

    override suspend fun clear() {
        lock.withLock {
            session = null
            clearCount++
        }
    }
}
