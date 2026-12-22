package dev.avisnet.next.data

import dev.avisnet.next.protocol.DeviceRegistration
import dev.avisnet.next.protocol.NotificationsApi
import dev.avisnet.next.protocol.ServerStateChange
import kotlinx.coroutines.sync.Mutex

/**
 * The registration of the device for push notifications (`SetDeviceID`). It is a WRITE on the server, but of the mildest
 * kind: it only tells the server where to send the notifications of this donor. For that reason it has its OWN run-time
 * switch, [DataConfig.deviceRegistrationEnabled] (off by default), independent from the one of the bookings: the
 * notifications need the token, and switching that on must not switch on real bookings. The compile-time opt-in
 * `@ServerStateChange` stays (the caller writes `@OptIn(ServerStateChange::class)`).
 *
 * `:data` does not depend on Firebase: the token is obtained by `:app` and handed over in a [DeviceRegistration]. The
 * constructor is `internal` (see [DonorRepository]): only `DataLayer` builds it.
 *
 * There is no de-registration: no endpoint that removes a token is known (A10/S7), so after a logout the notifications of
 * the account that left keep arriving on this device (to be told to the user, and decided by `:app`).
 */
class DeviceRepository internal constructor(
    private val access: SignedAccess,
    private val config: DataConfig,
) {
    /** Its OWN lock, independent from the one of the bookings (Ruling T8-R13): a different resource. */
    private val registerLock = Mutex()

    /**
     * Registers [device] for the donor of the saved session: `SetDeviceID`, dialect B (the saved password travels as it is
     * under `PIN`, no `Timestamp`, no calibration of the clock). With [DataConfig.deviceRegistrationEnabled] off the result is
     * `Failure(WritesDisabled)` and NOTHING is read or sent. No session is [DataError.NotLoggedIn]; a refusal of the server is
     * [DataError.ServerMessage] (the legacy never blocks on it: the caller may ignore it).
     *
     * It is single-flight with its OWN guard (a `Mutex` taken with `tryLock` after the check of the switch, released in a
 * `finally`): a second call while one runs is `Failure(AlreadyInProgress)`, nothing read, nothing sent. It does not share
 * the guard of the bookings (a different resource): registering the token never blocks a booking.
 *
 * It is not retried: after a transport failure the registration may or may not have happened; registering the same
     * token again is harmless, but it is the user's tap or the next start of the app that does it, never this class.
     */
    @ServerStateChange
    suspend fun register(device: DeviceRegistration): DataResult<Unit> {
        if (!config.deviceRegistrationEnabled) return DataResult.Failure(DataError.WritesDisabled)
        if (!registerLock.tryLock()) return DataResult.Failure(DataError.AlreadyInProgress)
        try {
            return access.run { signed -> NotificationsApi(signed.client).registerDevice(signed.credentials, device) }
        } finally {
            registerLock.unlock()
        }
    }
}
