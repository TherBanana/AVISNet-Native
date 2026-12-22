package dev.avisnet.next.data

import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.LoginApi
import dev.avisnet.next.protocol.PersonalData
import kotlinx.coroutines.sync.Mutex

/**
 * Access to the account: asking for a PIN, logging in with it, logging out, and the session in memory.
 *
 * **One access operation at a time.** [requestPin], [login] and [shortLogin] share ONE guard (a `Mutex` taken
 * with `tryLock`): while one of them runs (its province check included), another one does not wait, does not
 * queue and sends nothing: it returns [DataError.AlreadyInProgress] at once. Why: a PIN typed wrong counts as an
 * attempt and repeated attempts can lock the account (A5), and a PIN request sends an SMS or an e-mail and can
 * regenerate the PIN the user is about to type (A6/A8), so a double tap is as harmful on "Send PIN" as on
 * "Log in". The guard is released in a `finally`, so a failure or a cancellation does not leave it taken.
 * The guard belongs to the INSTANCE: two `AuthRepository` over the same collaborators have two guards and let two
 * requests through. There is ONE instance per app, the one that the root of the data layer (`DataLayer`) builds
 * and hands out (a test pins that it always hands out the same one); the constructor is `internal`, so `:app` cannot
 * construct its own and end up with two guards.
 *
 * **Never a second attempt.** Nothing here retries a login, and nothing waits and tries again: every request
 * is the answer to a tap of the user. The login does not calibrate the clock (`LoginApi` does not: the PIN
 * travels with a fixed timestamp), so it never asks for `GetTimestamp`.
 *
 * **The PIN.** It is an argument of [login]/[shortLogin] and goes to `LoginApi` and nowhere else: it is not
 * saved in the [Session] nor in the store, not held in a field of this class, not in a result, an exception or
 * a `toString()`. (A JVM `String` cannot be zeroed: a known limit.) The person's data and the contact are not
 * kept either, and a successful login does not hand the profile (name, surname, birth date) back: the screens
 * read the Tesserino after logging in.
 *
 * **What the UI must do with the errors of an access operation:**
 * - [DataError.LoginRejected]: the PIN or the data were refused; show the text of the server, if any.
 * - [DataError.ServerUnavailable], [DataError.Timeout], [DataError.Offline] during a login: do NOT retry by itself and
 *   show a generic text ("Accesso non riuscito: controlla il PIN e riprova"), not "no connection": every attempt can
 *   count in the counter of wrong PINs, and a wrong PIN answered with an HTTP 500 is not ruled out. "Riprova" is
 *   always an explicit tap of the user. (Product note: that text pushes the user to retype a PIN the server may have
 *   seen already; something like "Non sappiamo se l'accesso è riuscito: se il PIN risulta rifiutato, richiedine uno
 *   nuovo" is more honest. A decision for the app module, not for this layer.)
 * - [DataError.Unknown] after a login, or a login whose caller was cancelled: the server may HAVE ACCEPTED the PIN
 *   even if no session was saved (e.g. the store failed after the reply). Do not say "wrong PIN" and do not retry by
 *   itself (it is not known whether a PIN can be used twice: a second submission may be refused and counted as a
 *   wrong attempt); offer "Richiedi un nuovo PIN". Start the login in a scope that outlives the screen (not in the
 *   scope that is cancelled when the user leaves it), so that leaving the screen does not drop a login the server
 *   has already accepted. A login cancelled WHILE the session was being saved has saved it anyway (the save is not
 *   cancellable once the lock is held): before offering a new PIN, read the current session again
 *   ([currentSession]) instead of assuming that the login failed.
 * - [DataError.NotLoggedIn] from a login: the user logged out ([logout]) while the login was in flight, so the login was
 *   DROPPED and nothing was saved (the logout wins). It is not "wrong PIN" and it is not retried by itself. If the server
 *   had already received the PIN it may have been used up: the screen offers "Richiedi un nuovo PIN" if the user logs in
 *   again.
 * - [DataError.AlreadyInProgress]: ignore it (the first request is still running). It is NOT retried, not even
 *   automatically after a delay, and not queued; the "Accedi" / "Invia PIN" buttons should be disabled while it runs.
 * - [DataError.ProvinceDisabled], [DataError.UpdateRequired] (and the blocks of the tracker): they come from the check
 *   of the province, before anything was sent: they are not "PIN refused".
 * - [DataError.ServerMessage] (the refusal of a PIN request), [DataError.ProtocolChanged]: show the text of the server
 *   or a generic "update the app" message, respectively.
 * - A login that would REPLACE the session of ANOTHER province replaces it without asking (see [login]): the screen
 *   must ask the user to confirm before, and warn about the local data (the legacy app does: "Cambia AVIS").
 *
 * Every failure is a [DataError] (see [dataCall]); cancellation is never turned into a result.
 *
 * @param provinces the province check that comes before every access operation.
 * @param clients the `AvisClient` of each province.
 * @param sessions the session in memory, backed by the store.
 */
class AuthRepository internal constructor(
    private val provinces: ProvinceRepository,
    private val clients: ProvinceClients,
    private val sessions: SessionManager,
) {
    private val accessLock = Mutex()

    /**
     * The saved session as [SessionInfo] (the province only, NO credentials: see there), or `null` if there is none (the
     * first call loads it from the store). A store that throws is [DataError.Unknown]; the failure is not remembered: the
     * next call asks the store again.
     */
    suspend fun currentSession(): DataResult<SessionInfo?> = dataCall { sessions.current()?.toInfo() }

    /**
     * `CreaUtente`: asks the server to send a PIN to [contact] (SMS or e-mail), also for donors that exist
     * already. It saves no session and makes no login. It shares the guard of [login] and [shortLogin].
     *
     * The province is checked first, like for a login (the cached handshake, or a new one): a disabled province or
     * an app version that is too old gets no SMS sent. A refusal of the server (`Application`) is
     * [DataError.ServerMessage] with its text, not a login failure.
     *
     * After [DataError.Timeout], [DataError.Offline] or [DataError.ServerUnavailable] the SMS or e-mail MAY ALREADY BE ON
     * ITS WAY, and a second request can generate a new PIN that invalidates the one that is arriving (A6/A8): the UI must
     * not retry by itself, and says something like "se non ricevi il PIN, riprova tra qualche minuto" instead of
     * "nessuna connessione".
     */
    suspend fun requestPin(province: SelectedProvince, person: PersonalData, contact: Contact): DataResult<Unit> =
        exclusive {
            provinces.config(province).flatMap {
                dataCall { LoginApi(clients.clientFor(province.webServiceRoot)).requestPin(person, contact) }
            }
        }

    /**
     * `AvisNetMobileShortLogin`: logs in with the [contact] and the [pin] received. On success the [Session] is
     * saved (replacing any previous one, of this or another province, without asking) and the result is `Unit`.
     *
     * The province is checked first (see [requestPin]); if it fails, that failure is returned and the login is
     * not even sent. The reply is accepted only when the server said OK, and only then the session is saved:
     * a refusal, a transport failure, a reply that is not valid or a store that fails leave the stored session
     * as it was and save nothing. One request, never repeated.
     *
     * **A logout wins.** If [logout] runs while this login is in flight (during the province check or while the request is
     * waiting for the server) the session is NOT saved and the result is [DataError.NotLoggedIn]: the credentials of a
     * user who asked to leave never come back to the disk. A logout during the province check also stops the request.
     * A login that STARTS after the logout is not affected by the logout itself, but the dropped login keeps the
     * guard of this repository until its own reply (or its timeout, up to about 60 s) arrives: in that window a new
     * login or PIN request gets [DataError.AlreadyInProgress]. Once the guard is free a new login works normally.
     *
     * Contract for the UI: see the class description (no automatic retry, generic text on network errors, what to do
     * on `Unknown`, confirmation before replacing the session of another province).
     *
     * @param pin the digits the user typed, as they are. Not checked here: a blank PIN is a request that counts
     * as an attempt, so the form must not allow it.
     */
    suspend fun shortLogin(province: SelectedProvince, contact: Contact, pin: String): DataResult<Unit> =
        exclusive {
            val generation = sessions.generation()
            provinces.config(province).flatMap {
                if (sessions.generation() != generation) return@flatMap loggedOutMeanwhile()
                dataCall(loginAttempt = true) {
                    val result = LoginApi(clients.clientFor(province.webServiceRoot)).shortLogin(contact, pin)
                    sessions.startIf(generation, Session(province, result.credentials))
                }.flatMap { saved -> if (saved) DataResult.Success(Unit) else loggedOutMeanwhile() }
            }
        }

    /**
     * `AvisNetMobileLogin`: like [shortLogin], for a donor who gives name, surname and birth date ([person]) too.
     * The same rules apply: one guard, one request, nothing saved unless the server said OK, and a [logout] that runs
     * while it is in flight wins ([DataError.NotLoggedIn], nothing saved; see [shortLogin]).
     */
    suspend fun login(province: SelectedProvince, person: PersonalData, contact: Contact, pin: String): DataResult<Unit> =
        exclusive {
            val generation = sessions.generation()
            provinces.config(province).flatMap {
                if (sessions.generation() != generation) return@flatMap loggedOutMeanwhile()
                dataCall(loginAttempt = true) {
                    val result = LoginApi(clients.clientFor(province.webServiceRoot)).login(person, contact, pin)
                    sessions.startIf(generation, Session(province, result.credentials))
                }.flatMap { saved -> if (saved) DataResult.Success(Unit) else loggedOutMeanwhile() }
            }
        }

    /**
     * Logout: forgets the session in memory and clears the store. It does NOT call the server: no endpoint that
     * revokes a login or the push token is known (S7), so the `saltedPassword` that was issued stays valid on the
     * server; this is to be told to the user. It does not empty the caches of [ProvinceRepository] (they hold nothing
     * personal) and does not take the guard of the access operations: a login that is in flight is not blocked by it, it
     * is DROPPED when its answer arrives ([login], [shortLogin]: [DataError.NotLoggedIn], nothing saved).
     *
     * If the store fails to clear, the result is a failure and the memory is already empty: the session would come
     * back at the next start (the disk was not cleaned). The UI must show the error and offer "Riprova", which is
     * this same call again.
     */
    suspend fun logout(): DataResult<Unit> = dataCall { sessions.end() }

    /** The user logged out while a login was in flight: the logout wins (see [login]). Nothing was saved. */
    private fun loggedOutMeanwhile(): DataResult<Nothing> = DataResult.Failure(DataError.NotLoggedIn)

    /** Runs [block] only if no other access operation is running; otherwise [DataError.AlreadyInProgress], with no request. */
    private suspend fun <T> exclusive(block: suspend () -> DataResult<T>): DataResult<T> {
        if (!accessLock.tryLock()) return DataResult.Failure(DataError.AlreadyInProgress)
        try {
            return block()
        } finally {
            accessLock.unlock()
        }
    }
}
