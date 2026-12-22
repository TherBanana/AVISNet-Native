package dev.avisnet.next.protocol

/**
 * The donor identity used by the legacy protocol: section id plus donor number.
 * [toString] is redacted because both values are personal data.
 */
data class DonorIdentity(val sectionId: String, val donorNumber: String) {
    /** `"<sectionId>|<donorNumber>"`, the `UserName` of dialect D and the salt of [SaltedPassword]. */
    val userName: String get() = "$sectionId|$donorNumber"

    override fun toString(): String = "DonorIdentity(***)"
}

/**
 * What a signed request needs: the donor [identity] and the stored [saltedPassword].
 * [toString] never prints either of them.
 */
class Credentials(val identity: DonorIdentity, val saltedPassword: String) {
    override fun toString(): String = "Credentials(***)"
}

/** Derivation of the stored saltedPassword from the digit PIN typed by the user. */
object SaltedPassword {
    /**
     * Returns `sha512Base64(pin + identity.userName)`.
     *
     * This formula is INFERRED from the documented vectors, not confirmed against the legacy
     * client: the authoritative value is the one the server returns at login.
     */
    fun derive(pin: String, identity: DonorIdentity): String = sha512Base64(pin + identity.userName)
}
