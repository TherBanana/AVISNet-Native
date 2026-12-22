package dev.avisnet.next.protocol

import java.security.MessageDigest
import java.util.Base64

/**
 * `base64_standard_with_padding(SHA-512(UTF-8(input)))`, the digest used by the legacy
 * protocol both for request signatures and for the salted-password derivation.
 */
internal fun sha512Base64(input: String): String {
    val digest = MessageDigest.getInstance("SHA-512").digest(input.toByteArray(Charsets.UTF_8))
    return Base64.getEncoder().encodeToString(digest)
}

/**
 * Signs authenticated requests (every call after the first login) with the legacy PIN scheme.
 *
 * It is not used by the first login (plain PIN with `Timestamp:"00000000"`) nor by `SetDeviceID`.
 */
object PinSigner {
    /**
     * Returns `sha512Base64(pin + timestamp)`.
     *
     * @param pin the stored saltedPassword returned by the server at login, NOT the digit PIN
     *   typed by the user.
     * @param timestamp must be byte-identical to the `Timestamp` field sent in the same request,
     *   i.e. [ServerClock.timestamp] (the estimated server clock), not the raw GetTimestamp
     *   reading passed to [ServerClock.calibrate].
     */
    fun sign(pin: String, timestamp: String): String = sha512Base64(pin + timestamp)
}
