package dev.avisnet.next.data

import java.time.Duration

/**
 * Configuration injected by `:app` (nothing here is read from the environment).
 *
 * @property trackerLocation the tracker URL (`https`). The production URL is NOT in `:data`: `:app` injects
 * it from `BuildConfig`.
 * @property installedAppVersion the installed version as a number in the SAME UNIT as the `appMinimumVersion` /
 * `appSuggestedVersion` the tracker publishes and the `AppMinimumVersion` flag of the handshake: it is compared with
 * them directly. It is NOT any number (a `versionCode` of 1 against a minimum of four digits blocks every user with
 * `UpdateRequired`, with no way out). The mapping versionName/versionCode -> that number is still unverified (A11 of
 * `docs/api/99-open-questions.md`): `:app` must settle it with the real tracker before release. If `UpdateRequired`
 * shows up at the first start of a development build, check this first.
 * @property handshakeMaxAge how long an in-memory province handshake stays valid.
 * @property bookingWritesEnabled enables `book` and `cancel` (real bookings, with effects on a centre's
 * calendar and on the donor). Off by default.
 * @property deviceRegistrationEnabled enables `registerDevice` (the push token; the effect is limited to
 * the donor's own device). Off by default.
 * @property choiceWritesEnabled enables the writes of `ChoiceRepository` (personal choices and availability of the donor).
 * Off by default. The three switches are independent.
 *
 * **The order of the parameters is deliberate.** The write switches come LAST, after [handshakeMaxAge] (a `Duration`): a
 * stray `DataConfig(url, version, true)` does not compile, so a write cannot be switched on by a misplaced positional
 * argument. Pass the switches by NAME (`bookingWritesEnabled = true`), always.
 *
 * @throws IllegalArgumentException if [trackerLocation] is not an `https` URL, [installedAppVersion] is
 * negative or [handshakeMaxAge] is not positive (fixed messages: they never repeat the URL).
 *
 * [toString] is `"DataConfig(***)"` because it holds the tracker URL.
 */
class DataConfig(
    val trackerLocation: String,
    val installedAppVersion: Int,
    val handshakeMaxAge: Duration = Duration.ofHours(1),
    val bookingWritesEnabled: Boolean = false,
    val deviceRegistrationEnabled: Boolean = false,
    val choiceWritesEnabled: Boolean = false,
) {
    init {
        require(isHttpsUrl(trackerLocation)) { "tracker location must be an https URL" }
        require(installedAppVersion >= 0) { "installed app version must not be negative" }
        require(!handshakeMaxAge.isZero && !handshakeMaxAge.isNegative) { "handshake max age must be positive" }
    }

    override fun toString(): String = "DataConfig(***)"
}
