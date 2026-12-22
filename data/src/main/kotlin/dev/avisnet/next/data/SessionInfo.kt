package dev.avisnet.next.data

/**
 * What `:app` may know about the saved session: that there is one, and the [province] it belongs to. Nothing else.
 *
 * It is what [AuthRepository.currentSession] returns instead of the [Session]: the [Session] holds the credentials (the
 * identity of the donor and the `saltedPassword`), which are enough to sign ANY request to the server, a booking
 * included, with every switch off; the public surface of the data layer never hands them out (the only holder of the
 * credentials outside it is the [SessionStore] that `:app` implements, by contract: see [DataLayer]). The screens need only
 * this: whether to show the
 * login or the home (a `null` is "not logged in"), and the province (to say which AVIS the donor is logged in to, and to
 * ask for a confirmation before a login to another province replaces it). The donor's own data come from the Tesserino
 * (`DonorRepository.tesserino`), not from here.
 *
 * Built only by the layer (the constructor is `internal`). [toString] is `"SessionInfo(***)"`: the province root identifies
 * the donor's province.
 */
class SessionInfo internal constructor(val province: SelectedProvince) {
    override fun equals(other: Any?): Boolean = other is SessionInfo && province == other.province

    override fun hashCode(): Int = province.hashCode()

    override fun toString(): String = "SessionInfo(***)"
}

/** The reduced view of a session, without the credentials. */
internal fun Session.toInfo(): SessionInfo = SessionInfo(province)
