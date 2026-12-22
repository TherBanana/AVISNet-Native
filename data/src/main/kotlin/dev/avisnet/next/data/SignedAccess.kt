package dev.avisnet.next.data

import dev.avisnet.next.protocol.AvisClient
import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.FilePort
import dev.avisnet.next.protocol.FormFiles
import dev.avisnet.next.protocol.ProvinceConfig

/**
 * What a signed call needs, handed to the block of [SignedAccess.run]: the [credentials] of the saved session, the
 * [client] of its province and the [config] (the handshake) of that province. The credentials hold the
 * `saltedPassword`: this class is `internal` and prints nothing, and nothing public hands out a [Session], the credentials or
 * a client (`currentSession()` returns a `SessionInfo`; `PublicSurfaceTest` guards it), so they never reach `:app`.
 */
internal class Signed(
    val credentials: Credentials,
    val client: AvisClient,
    val config: ProvinceConfig,
    /** The same for the forms. */
    val forms: FormFiles? = null,
) {
    override fun toString(): String = "Signed(***)"
}

/**
 * The one door of the read repositories (Tesserino, appointments, donations, notifications) to the signed calls.
 * `internal` on purpose: it carries the credentials, which must never be visible to `:app`; that is why the
 * repositories that take it have an `internal` constructor and only `DataLayer` builds them.
 *
 * [run] does these things, in this order, and nothing else:
 * 1. reads the session from [sessions] (memory, or the store the first time). No session: [DataError.NotLoggedIn],
 *    and NOT A SINGLE request (not even the handshake). A store that throws is [DataError.Unknown];
 * 2. checks the province of the session with `provinces.config` (the cached handshake; a new one when it has
 *    expired). A disabled province, an app that is too old, or a failed handshake is the failure of that check
 *    and the signed call is not sent;
 * 3. reads the session AGAIN: if it is gone (logout) or is another one (another donor logged in) while the province was
 *    being checked, the result is [DataError.NotLoggedIn] and the signed call is not sent: nothing is signed with the
 *    credentials of a user who has left;
 * 4. runs the block with `dataCall`: every exception of the protocol becomes a [DataError];
 * 5. reads the session once more: if it changed while the request was running, the outcome (data or failure) is
 *    DISCARDED and the result is [DataError.NotLoggedIn]. The request has already left and cannot be taken back, but its
 *    answer is not handed to anybody: it belongs to a user who is not there any more, and must not be shown as the data
 *    of the new one. (Ruling T7-R9; "the same session" is `Session.equals`: province, identity and saltedPassword, so saving
 *    an equal session again does not discard anything.) A screen that gets `NotLoggedIn` reads `AuthRepository.currentSession()`
 *    again: a session that is there means "reload", none means the login screen.
 *
 * Residual, not closable here: the clock calibration happens INSIDE `AvisClient` (not modified), after the check of step 3,
 * so a logout during `GetTimestamp` can still let the method request leave; step 5 guarantees that its answer is dropped.
 *
 * What it does NOT do: it never logs in, never asks for a PIN, never saves, replaces or deletes the session (it only
 * reads it: [SessionManager.start] and [SessionManager.end] are not called here), and never retries. The only
 * retry that exists is the one of `AvisClient`: when the server rejects the credentials it recalibrates the clock and
 * sends the request again once. If the second try is rejected too, the result is [DataError.SessionExpired], the saved
 * session stays where it is, and the UI asks for the PIN (`AuthRepository.shortLogin`).
 *
 * `SessionExpired` is not remembered: while the session is saved and the PIN has not been asked, EVERY read pays again
 * two POSTs and a `GetTimestamp` before failing the same way. The UI must stop at the first `SessionExpired` (go to the PIN
 * screen) and not let the other screens read in a burst until a new login.
 *
 * The clock is calibrated by `AvisClient` on first use, serialized by its own lock: this class uses ONE client per
 * province (`ProvinceClients`), so concurrent first calls produce a single `GetTimestamp`. Cancellation is never turned
 * into a result (see [dataCall]).
 */
internal class SignedAccess(
    private val sessions: SessionManager,
    private val provinces: ProvinceRepository,
    private val clients: ProvinceClients,
) {
    /**
     * Runs [block] with the credentials, the client and the configuration of the session's province.
     *
     * The block runs inside `dataCall`, so it must not use `withTimeout` and may not catch exceptions to hide them.
     * A signed call that is rejected comes out as [DataError.SessionExpired]; an `Application` error as
     * [DataError.ServerMessage] (the block has no `loginAttempt`: nothing here is a login).
     */
    suspend fun <T> run(block: suspend (Signed) -> T): DataResult<T> =
        dataCall { sessions.current() }.flatMap { session ->
            if (session == null) {
                DataResult.Failure(DataError.NotLoggedIn)
            } else {
                provinces.config(session.province).flatMap { config ->
                    stillTheSame(session).flatMap { same ->
                        if (!same) {
                            DataResult.Failure(DataError.NotLoggedIn)
                        } else {
                            val outcome = dataCall {
                                block(
                                    Signed(
                                        session.credentials,
                                        clients.clientFor(session.province.webServiceRoot),
                                        config,
                                        clients.formsFor(session.province.webServiceRoot),
                                    ),
                                )
                            }
                            stillTheSame(session).flatMap { sameAfter ->
                                if (sameAfter) outcome else DataResult.Failure(DataError.NotLoggedIn)
                            }
                        }
                    }
                }
            }
        }

    /** Whether the session in memory is still [session] (same province, donor and saved password). */
    private suspend fun stillTheSame(session: Session): DataResult<Boolean> = dataCall { sessions.current() == session }
}
