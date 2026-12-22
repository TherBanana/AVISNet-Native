package dev.avisnet.next.data

/**
 * The outcome of a data operation: the repositories return this instead of throwing. Failures of the
 * transport and of the protocol are [Failure]; the exceptions that must not be swallowed
 * (cancellation, `Error`) are never turned into a result (see [dataCall]).
 */
sealed interface DataResult<out T> {
    /**
     * The operation worked. [value] can hold personal data, so [toString] never prints it.
     */
    data class Success<out T>(val value: T) : DataResult<T> {
        override fun toString(): String = "DataResult.Success(***)"
    }

    /** The operation failed for the reason [error]. */
    data class Failure(val error: DataError) : DataResult<Nothing>
}

/** The value of a [DataResult.Success], `null` for a [DataResult.Failure]. */
fun <T> DataResult<T>.getOrNull(): T? = when (this) {
    is DataResult.Success -> value
    is DataResult.Failure -> null
}

/** The error of a [DataResult.Failure], `null` for a [DataResult.Success]. */
fun <T> DataResult<T>.errorOrNull(): DataError? = when (this) {
    is DataResult.Success -> null
    is DataResult.Failure -> error
}

/**
 * Transforms the value of a success; a failure is passed along as it is. An exception thrown by
 * [transform] is not caught: it is a programming error, not a data error.
 */
inline fun <T, R> DataResult<T>.map(transform: (T) -> R): DataResult<R> = when (this) {
    is DataResult.Success -> DataResult.Success(transform(value))
    is DataResult.Failure -> this
}

/** Chains an operation that can fail on the value of a success; a failure is passed along. [transform] is not guarded either. */
inline fun <T, R> DataResult<T>.flatMap(transform: (T) -> DataResult<R>): DataResult<R> = when (this) {
    is DataResult.Success -> transform(value)
    is DataResult.Failure -> this
}

/** Folds the result into one value: [onSuccess] for a success, [onFailure] for a failure. */
inline fun <T, R> DataResult<T>.fold(onSuccess: (T) -> R, onFailure: (DataError) -> R): R = when (this) {
    is DataResult.Success -> onSuccess(value)
    is DataResult.Failure -> onFailure(error)
}
