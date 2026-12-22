package dev.avisnet.next.data

import dev.avisnet.next.protocol.DonorApi
import dev.avisnet.next.protocol.DonorProfile
import dev.avisnet.next.protocol.isFlagOn

/**
 * The Tesserino (the membership card screen): the whole [profile] of the donor and the name of the section that issued
 * the card.
 *
 * [profile] holds the full personal data of the donor (name, address, health data, ...) even when a screen shows only
 * part of it: the models of `:core:protocol` are used as they are (no second layer of models). Showing only what a
 * screen needs, and not copying the rest into UI state, is the job of `:app`.
 *
 * [sectionName] is `DonatoreWS`'s `Sezione`, or, when that is missing, the description fetched from `SezioneWS`; `null`
 * when neither is available. [sectionNameUnavailable] is `true` only when the name was MISSING and the lookup in `SezioneWS`
 * FAILED (network, server, an expired session...): then `null` means "could not be read", and the screen can offer a retry
 * (calling `tesserino()` again), instead of showing the card as if the section did not exist. It is `false` when the name was
 * there, when the lookup answered "not found", and when there was no section id to look for.
 *
 * [toString] is `"Tesserino(***)"`: nothing of the profile is ever printed.
 */
class Tesserino(val profile: DonorProfile, val sectionName: String?, val sectionNameUnavailable: Boolean = false) {
    override fun toString(): String = "Tesserino(***)"
}

/**
 * The donor's Tesserino. Reading only: it uses the saved session through [SignedAccess] and never logs in or touches
 * the session. The constructor is `internal`: `SignedAccess` carries the credentials, so only `DataLayer` builds this.
 *
 * No cache: every call asks the server (showing the last Tesserino offline is out of scope for this phase; if it is
 * wanted, a cache port goes UNDER this repository without changing its API).
 *
 * Every failure is a [DataError] (see [dataCall]); cancellation is never turned into a result. `SessionExpired` means the
 * UI must ask for the PIN again; `NotLoggedIn` means there is no session.
 */
class DonorRepository internal constructor(private val access: SignedAccess) {
    /**
     * `DonatoreWS.GetEntities` for the donor of the session, with `ConsideraDonazioniAnnullate` taken from the province's
     * handshake flag of the same name (`"1"`/`"true"` is on; absent or anything else is off).
     *
     * - A donor that is not there (`Result` empty, `null` or absent) is `Success(null)`: "tesserino non presente", an
     *   empty state for the UI, not an error.
     * - If the card has no section name but has the id of its section, `SezioneWS.ReadByKey` is asked for it. That second
     *   request is best effort: whatever its failure (network, server, a reply that is not valid, even an expired session),
     *   the profile that was already read is NOT lost: the result is a success with `sectionName == null` and
     *   [Tesserino.sectionNameUnavailable] set, so the screen can tell it from a section that does not exist. Only the
     *   cancellation of the caller is not hidden (it is rethrown by the inner `dataCall`).
     */
    suspend fun tesserino(): DataResult<Tesserino?> = access.run { signed ->
        val api = DonorApi(signed.client)
        val profile = api.fetchProfile(signed.credentials, includeCancelledDonations = signed.config.isFlagOn("ConsideraDonazioniAnnullate"))
        if (profile == null) {
            null
        } else {
            val known = profile.card.sectionName
            val sectionId = profile.card.cardSectionId
            if (known == null && sectionId != null) {
                // A nested dataCall: its Failure is looked at, not caught; a cancellation passes through it.
                val lookup = dataCall { api.fetchSectionName(signed.credentials, sectionId) }
                Tesserino(profile, lookup.getOrNull(), sectionNameUnavailable = lookup is DataResult.Failure)
            } else {
                Tesserino(profile, known)
            }
        }
    }
}
