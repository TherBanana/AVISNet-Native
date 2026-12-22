package dev.avisnet.next.protocol

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/**
 * The donor and the membership card: `DonatoreWS.GetEntities` and `SezioneWS.ReadByKey`
 * (docs/api/10-v1-endpoints.md, sec. 4.1 and 4.2, dialect D). The two calls are independent: no
 * hidden network call, and a failure of the section fallback never loses a profile already read.
 *
 * Failures are the [ProtocolException] of [AvisClient.entity] (`Application` with the server's
 * own text, `Server`, `CredentialsRejected`), `Malformed` (fixed message, no cause, never quoting
 * the reply) for a `Result` of the wrong shape, plus [TransportException] and
 * [MalformedResponseException]. Replies hold personal and health data: this class does not log
 * and no exception it throws carries a value from a reply, except the server's own `Error` text
 * of an `Application` failure (see [ProtocolError]).
 *
 * Unverified: C5 (whether `GetEntities` always returns one element, and what
 * `ConsideraDonazioniAnnullate` changes), C6 (whether `Sezione` is always present in the donor),
 * C4 (`null` vs `""` vs placeholder per field: all are read as "no value").
 */
class DonorApi(private val client: AvisClient) {
    /**
     * `Donatore.GetEntities` for the donor of [credentials]: the profile of the first element of
     * `Result`, or `null` when there is none ("tesserino non presente": `Result` empty, `null` or absent).
     *
     * [includeCancelledDonations] is always sent explicitly; its value comes from the province's
     * `ConsideraDonazioniAnnullate` handshake flag, read by the caller.
     *
     * @throws ProtocolException `Malformed` if `Result` is not an array of objects.
     */
    suspend fun fetchProfile(credentials: Credentials, includeCancelledDonations: Boolean = false): DonorProfile? {
        val argument = listArgument(maxRows = 1, orderBy = "IDSezione ASC") {
            put("DonatoreKey", credentials.identity.keyObject())
            put("ConsideraDonazioniAnnullate", includeCancelledDonations)
        }
        val first = client.entity(credentials, "Donatore", "GetEntities", argument).resultObjects().firstOrNull()
        return first?.let(DonorParser::parse)
    }

    /**
     * `Sezione.ReadByKey`: the description of the section that issued the card, the fallback when
     * [MembershipCard.sectionName] is missing. The `Argument` is the bare number [cardSectionId]
     * (not an object). `null` when the section was not found (`Result` `null`, or a string that is not
     * valued) or has no description.
     *
     * @throws ProtocolException `Application` when the server refuses ("sezione non raggiungibile");
     * `Malformed` if `Result` is not an object.
     */
    suspend fun fetchSectionName(credentials: Credentials, cardSectionId: Int): String? {
        val result = client.entity(credentials, "Sezione", "ReadByKey", JsonPrimitive(cardSectionId))
        if (result is JsonNull || result.isNotValuedString()) return null
        val section = result as? JsonObject ?: throw malformedReply("section is not an object")
        return section.valued("Descrizione")
    }
}
