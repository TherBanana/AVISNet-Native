package dev.avisnet.next.data

import dev.avisnet.next.protocol.InvalidServerTimestampException
import dev.avisnet.next.protocol.MalformedResponseException
import dev.avisnet.next.protocol.ProtocolError
import dev.avisnet.next.protocol.ProtocolException
import dev.avisnet.next.protocol.TransportException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Runs [block] and returns its value as a [DataResult.Success], or the failure as a
 * [DataResult.Failure]. This is the ONLY place where the exceptions of the protocol layer become a
 * [DataError]; the repositories call it instead of letting exceptions out.
 *
 * What it never does:
 * - It never catches a `CancellationException` (`TimeoutCancellationException` included): it is
 *   rethrown as it is, so cancelling the caller really cancels it and is never reported as a failure.
 * - It never catches an `Error` (`OutOfMemoryError`, `StackOverflowError`, `AssertionError`, ...):
 *   only `Exception` is caught.
 * - It rethrows an `InterruptedException` as it is (a stop signal like the cancellation, not a data
 *   error): it does not convert it, does not restore the interruption flag of the thread.
 * - If the CALLER has been cancelled meanwhile, a failure of the block is not returned to it: the
 *   cancellation is rethrown (a callee may have wrapped the cancellation in another exception).
 * - It does not retry, does not wait, does not log.
 *
 * The text that the server attaches to a refusal ([DataError.ServerMessage], [DataError.LoginRejected],
 * [DataError.SessionExpired]) is passed on as `toDisplayText()` (trimmed, `null` when blank, at most 500 characters).
 *
 * Any exception that is not one of the protocol's own becomes [DataError.Unknown] carrying only the
 * class name: the text of an exception (kotlinx quotes the input it was parsing) is never kept. The
 * callers validate their own arguments with `require` BEFORE entering this function, so that a
 * programming error of ours fails loudly in the tests instead of turning into an `Unknown`.
 *
 * @param loginAttempt `true` for `login`/`shortLogin`: there `ProtocolError.Application` and
 * `ProtocolError.CredentialsRejected` mean "PIN or data not accepted" ([DataError.LoginRejected]).
 * On a signed call `CredentialsRejected` is a stale session ([DataError.SessionExpired]) and
 * `Application` is a message from the server ([DataError.ServerMessage]); the exception type is the
 * same, so only the caller can tell which context it is. The flag is a property of the whole [block]:
 * give it only to the block that contains `login`/`shortLogin`, and run the signed calls that follow
 * in a separate `dataCall`, or their `Application`/`CredentialsRejected` would be reported as a wrong PIN.
 *
 * Do not put a `withTimeout` inside [block]: its `TimeoutCancellationException` is a cancellation, so it
 * is rethrown out of `dataCall` while the caller is still alive. A deadline goes outside
 * (`withTimeout(...) { dataCall { ... } }`); the real network timeouts are those of the transport and
 * arrive as [DataError.Timeout].
 */
suspend fun <T> dataCall(loginAttempt: Boolean = false, block: suspend () -> T): DataResult<T> =
    try {
        DataResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: InterruptedException) {
        throw e
    } catch (e: Exception) {
        // A cancelled caller gets the cancellation, not a Failure it will never read.
        currentCoroutineContext().ensureActive()
        DataResult.Failure(e.toDataError(loginAttempt))
    }

/**
 * Maps an exception of the protocol layer to a [DataError]. Never reads the message of [this] nor
 * the text of its causes (only the class names and the typed fields of the protocol exceptions).
 * Private on purpose: it would turn a `CancellationException` or an `Error` into `Unknown`, so the
 * only caller is [dataCall], which never passes them.
 */
private fun Throwable.toDataError(loginAttempt: Boolean): DataError = when (this) {
    is ProtocolException -> error.toDataError(loginAttempt)
    is TransportException -> toDataError()
    is MalformedResponseException, is InvalidServerTimestampException -> DataError.ProtocolChanged
    else -> DataError.Unknown(this::class.java.simpleName.ifEmpty { null })
}

private fun ProtocolError.toDataError(loginAttempt: Boolean): DataError = when (this) {
    is ProtocolError.Server -> DataError.ServerMessage(message.toDisplayText())
    is ProtocolError.CredentialsRejected ->
        if (loginAttempt) DataError.LoginRejected(message.toDisplayText()) else DataError.SessionExpired(message.toDisplayText())
    is ProtocolError.Application ->
        if (loginAttempt) DataError.LoginRejected(message.toDisplayText()) else DataError.ServerMessage(message.toDisplayText())
    is ProtocolError.Malformed -> DataError.ProtocolChanged
}

/**
 * A `TransportException` produced by [OkHttpHttpPort] carries a [TransportFailure] as its cause: that
 * is what tells a timeout from a refused connection. Another `HttpPort` (a fake, another client) has
 * no such cause: then only the status is known. The message of the exception is never read.
 */
private fun TransportException.toDataError(): DataError {
    val failure = cause as? TransportFailure ?: return statusError()
    return when (failure.kind) {
        TransportFailureKind.TIMEOUT -> DataError.Timeout
        TransportFailureKind.NETWORK -> DataError.Offline
        TransportFailureKind.TLS, TransportFailureKind.INSECURE_URL -> DataError.SecureConnectionFailed
        TransportFailureKind.HTTP_STATUS -> DataError.ServerUnavailable(httpStatus)
        TransportFailureKind.RESPONSE_TOO_LARGE, TransportFailureKind.INVALID_URL -> DataError.ProtocolChanged
        TransportFailureKind.UNEXPECTED -> DataError.ServerUnavailable(null)
    }
}

private fun TransportException.statusError(): DataError =
    httpStatus?.let { DataError.ServerUnavailable(it) } ?: DataError.Offline
