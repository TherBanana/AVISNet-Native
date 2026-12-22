package dev.avisnet.next.data

import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.Province

/**
 * The province the donor logged in to: the tracker id and the `provinceWebServiceRoot`.
 *
 * [webServiceRoot] must be an `https` URL (the tracker is a remote file: a tampered entry must not make
 * credentials leave in clear text). [toString] is redacted because the root identifies the donor's province.
 *
 * @throws IllegalArgumentException if [id] is blank or [webServiceRoot] is not an `https` URL (the
 * message is fixed: it never repeats the value).
 */
data class SelectedProvince(val id: String, val webServiceRoot: String) {
    init {
        require(id.isNotBlank()) { "province id must not be blank" }
        require(isHttpsUrl(webServiceRoot)) { "province web service root must be an https URL" }
    }

    override fun toString(): String = "SelectedProvince(***)"
}

/**
 * Copies a tracker province into a [SelectedProvince].
 *
 * @throws IllegalArgumentException if the tracker entry has a blank id or a root that is not `https`:
 * the caller (the province repository) maps it to a user-facing error.
 */
fun Province.toSelected(): SelectedProvince = SelectedProvince(id, webServiceRoot)

/**
 * The logged-in donor: the [province] and the [credentials] (identity plus the `saltedPassword` the
 * server returned at login). In memory it is the only thing the data layer keeps about the donor.
 *
 * **Public only because [SessionStore] is implemented by `:app`**, which has to save and load it: the store DOES receive
 * and return it, credentials included, by contract (`SessionStore.load` returns a [Session], `InMemorySessionStore` too).
 * Nothing else hands it out: `AuthRepository.currentSession` returns a [SessionInfo] (no credentials), and a guard test
 * (`PublicSurfaceTest`) checks that no public member of `DataLayer` and of what it returns gives a [Session] or its
 * [Credentials] (the store port is not part of that graph). `:app` must treat it as an opaque value of its store and never
 * read `credentials` outside the serialization of the store: nothing but the review of `:app` enforces that.
 *
 * It holds **never** the PIN typed by the user (the PIN travels as an argument of `login` and nowhere
 * else; JVM strings cannot be zeroed, a known limit), nor the contact (phone/e-mail) nor name, surname or
 * birth date. [toString] is `"Session(***)"`.
 *
 * Equality compares the province, the identity and the `saltedPassword` (`Credentials` has no `equals`).
 */
class Session(val province: SelectedProvince, val credentials: Credentials) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Session) return false
        return province == other.province &&
            credentials.identity == other.credentials.identity &&
            credentials.saltedPassword == other.credentials.saltedPassword
    }

    override fun hashCode(): Int {
        var result = province.hashCode()
        result = 31 * result + credentials.identity.hashCode()
        result = 31 * result + credentials.saltedPassword.hashCode()
        return result
    }

    override fun toString(): String = "Session(***)"
}
