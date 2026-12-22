package dev.avisnet.next.protocol

/**
 * Marks a call that changes state on the server (a booking, a cancellation, a device
 * registration, a language change). Callers must write `@OptIn(ServerStateChange::class)`,
 * declaring that the call is tied to an explicit user action: a forgotten reference to such a
 * function would really book a donation.
 */
@RequiresOptIn(
    message = "Changes server state: call only after an explicit user action",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class ServerStateChange
