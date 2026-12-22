package dev.avisnet.next.data

/**
 * Why a data operation failed, in terms the UI can act on. The only place where the exceptions of
 * the protocol become one of these is [dataCall]; no text for the user lives here (messages and
 * strings are the job of the app module, `strings.xml`).
 *
 * Privacy: no subtype holds a `Throwable`, a cause or a stack trace. The five subtypes that carry
 * text written by the server ([SessionExpired], [LoginRejected], [ServerMessage], [ServiceOutage],
 * [AppBlocked]) have a redacted `toString()`: that text is meant to be SHOWN to the user and must
 * never be logged (it is the one documented exception to the privacy rule of the project). All five hold it in the same
 * form (`toDisplayText()`: trimmed, `null` when blank, at most 500 characters, never cutting a surrogate pair): it is
 * untrusted PLAIN text, to be shown as text, never as HTML (`Html.fromHtml`, `WebView`).
 *
 * **After a WRITE** (`BookingRepository.book`/`cancel`, `DeviceRepository.register`) some failures are AMBIGUOUS: the request
 * may have reached the server and done its job. They are [Offline], [Timeout], [ServerUnavailable], [ProtocolChanged],
 * [Unknown] and [NotLoggedIn] when a session existed (it changed while the write ran). The UI must not offer an
 * automatic "Riprova" for them and must reread the state (the appointments) before proposing the same write again.
 * [WritesDisabled], [AlreadyInProgress], [ProvinceDisabled], [UpdateRequired], [ServiceOutage], [AppBlocked] and a
 * [NotLoggedIn] without a session come from the checks BEFORE the request: nothing was sent.
 */
sealed interface DataError {
    /**
     * No connection with the server: no network, DNS failure, connection refused or dropped. From
     * here "the device is offline" cannot be told from "the server is down": the finer distinction
     * (through `ConnectivityManager`) belongs to the app module.
     *
     * After a write ([BookingRepository.book]/`cancel`, [DeviceRepository.register]) the connection may have dropped AFTER
     * the request left: the outcome is AMBIGUOUS, so never retry by itself (see the interface description).
     */
    data object Offline : DataError

    /**
     * A timeout (connect, read or overall) elapsed. After a write ([BookingRepository.book]/`cancel`,
     * [DeviceRepository.register]) the outcome is AMBIGUOUS: do not retry by itself (see the interface description).
     */
    data object Timeout : DataError

    /**
     * The certificate or the identity of the server was not accepted (TLS), or an `http` URL was
     * refused. A network drop during the TLS handshake is [Offline], not this.
     */
    data object SecureConnectionFailed : DataError

    /**
     * The server answered with a status other than 2xx (5xx, 429, 3xx, 404, ...), or the transport
     * failed in an unexpected way ([httpStatus] is `null` then). After a write ([BookingRepository.book]/`cancel`,
     * [DeviceRepository.register]) the outcome is AMBIGUOUS (the server may have done the work before answering with an
     * error): never retry by itself (see the interface description).
     */
    data class ServerUnavailable(val httpStatus: Int?) : DataError

    /**
     * There is no saved session. Also what a LOGIN returns when the user logged out while it was in flight: the logout wins,
     * nothing was saved (see `AuthRepository.login`).
     */
    data object NotLoggedIn : DataError

    /**
     * A SIGNED call was rejected (`CredentialsRejected`) even after the one recalibration and retry
     * of the client: the session is expired or the saved password is no longer valid, and the PIN is
     * needed again. [serverMessage] is the server's text (`LoginOR.Error`), which tells an expired PIN
     * from a blocked account: trimmed, `null` when blank or missing, at most 500 characters, PLAIN text (never HTML).
     *
     * The text is shown to the user and never logged: [toString] is redacted.
     */
    data class SessionExpired(val serverMessage: String?) : DataError {
        override fun toString(): String = "SessionExpired(***)"
    }

    /**
     * A login attempt (`login`, `shortLogin`) was not accepted: wrong PIN or wrong data
     * (`Application`, or `CredentialsRejected`). [serverMessage] is the server's text: trimmed, `null` when blank or missing,
     * at most 500 characters, PLAIN text (never HTML).
     *
     * The text is shown to the user and never logged: [toString] is redacted.
     */
    data class LoginRejected(val serverMessage: String?) : DataError {
        override fun toString(): String = "LoginRejected(***)"
    }

    /**
     * Any other `Application` or `Server` error of the protocol, with the server's text ([text]:
     * trimmed, at most 500 characters, PLAIN text (never HTML); `null` means no text, also for a blank one: the UI shows a
     * generic message).
     *
     * The text is shown to the user and never logged: [toString] is redacted.
     */
    data class ServerMessage(val text: String?) : DataError {
        override fun toString(): String = "ServerMessage(***)"
    }

    /**
     * The reply is not what the protocol promises (malformed, invalid server timestamp, invalid URL,
     * response over the size cap): the server probably changed, an app update is the likely fix.
     */
    data object ProtocolChanged : DataError

    /**
     * The tracker says the service is out (`trackerStatus != 1`); [message] is the text it carries: trimmed, `null`
     * when blank, at most 500 characters. It is PLAIN text from a remote file (untrusted): show it as text, never as
     * HTML (`Html.fromHtml`, `WebView`).
     *
     * The text is shown to the user and never logged: [toString] is redacted.
     */
    data class ServiceOutage(val message: String?) : DataError {
        override fun toString(): String = "ServiceOutage(***)"
    }

    /**
     * The tracker says this app is blocked (`appStatus != 1`); [message] is the text it carries: trimmed, `null`
     * when blank, at most 500 characters. It is PLAIN text from a remote file (untrusted): show it as text, never as
     * HTML (`Html.fromHtml`, `WebView`).
     *
     * The text is shown to the user and never logged: [toString] is redacted.
     */
    data class AppBlocked(val message: String?) : DataError {
        override fun toString(): String = "AppBlocked(***)"
    }

    /** The installed version is older than [minimumVersion]. */
    data class UpdateRequired(val minimumVersion: Int) : DataError

    /**
     * The province cannot be used, for the [reason]. The legacy app shows three different texts
     * (as in the legacy app), so the reason is part of the type; the app module writes the texts.
     */
    data class ProvinceDisabled(val reason: Reason) : DataError {
        enum class Reason {
            /** Tracker license 2: the province does not take part in the mobile initiative. */
            NOT_ENROLLED_MOBILE,

            /** Tracker license 3: the province does not take part in the software. */
            NOT_ENROLLED_SOFTWARE,

            /** The handshake reports `provinceStatus != 1`: the app is temporarily disabled there. */
            SERVICE_DISABLED,
        }
    }

    /**
     * A write was asked while its run-time switch is off (`bookingWritesEnabled` for booking and
     * cancelling, `deviceRegistrationEnabled` for device registration): no request was sent.
     */
    data object WritesDisabled : DataError

    /**
     * Another operation of the same kind is already running, so this one was refused with NOTHING sent and nothing read.
     * Two families are single-flight on purpose:
     * - the access operations (`requestPin`, `login`, `shortLogin`, one guard for the three): each one can send an SMS or an
     *   e-mail, regenerate the PIN or count as a login attempt;
     * - the writes: `BookingRepository.book` and `cancel` share ONE guard (one change of the booking at a time, so a double
     *   tap on "Prenota" or a "Cancella" during a "Prenota" cannot book twice), `DeviceRepository.register` has its own.
     *
     * The first operation is still running: the UI ignores this error (it is NOT a failure of the operation the user asked
     * for). It must NOT be retried, neither at once nor after a delay, and not queued: a second try would be exactly the
     * double request the guard exists to prevent. It is not automatically retriable. After the first operation ends, only
     * a new, explicit action of the user may start another one (and after an ambiguous write, only once the state has been
     * reread).
     */
    data object AlreadyInProgress : DataError

    /**
     * Any other `Exception`. [exceptionType] is only the simple name of the exception class (`null`
     * for an anonymous class): never its message, never its cause, because the text of an exception
     * can quote the data it was parsing. With code shrinking the name can be obfuscated: a debugging
     * aid, not something to show or to match on.
     */
    data class Unknown(val exceptionType: String?) : DataError
}
