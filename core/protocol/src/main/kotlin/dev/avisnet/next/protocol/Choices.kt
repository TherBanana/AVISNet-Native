package dev.avisnet.next.protocol

import java.time.DayOfWeek
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The choices a donor can change (`DonatoreWS`, docs/api/10-v1-endpoints.md, sec. 4.4 and 4.5, dialect C, signed). They are
 * read with the profile ([DonorProfile.choices], [DonorProfile.availability]); here there are only the WRITES.
 *
 * Each one sets a whole value, so sending the same one twice changes nothing more: unlike the bookings, a call whose
 * credentials were rejected is signed again once by [AvisClient.custom]. A [TransportException] is still ambiguous: read the
 * profile again. All three levels of the reply are checked (the legacy checks only `BaseOR` for the two flags).
 */
class ChoicesApi(private val client: AvisClient) {
    /**
     * `SetDisponibilita`. The server takes the WHOLE state every time: [days] are the only days left available and [type] is
     * sent even if it did not change, so both must come from a profile just read.
     */
    @ServerStateChange
    suspend fun setAvailability(credentials: Credentials, days: Set<DayOfWeek>, type: ConvocationType) = send(
        credentials,
        "SetDisponibilita",
        buildJsonObject {
            for ((name, day) in DAYS) put(name, day in days)
            put("tipoConvocazione", type.code.toString())
        },
    )

    /** `SetInvioReferto`: whether the report also comes on paper. */
    @ServerStateChange
    suspend fun setPaperReport(credentials: Credentials, on: Boolean) = send(credentials, "SetInvioReferto", flag("InvioReferto", on))

    /** `SetRinunciaBenemerenze`. */
    @ServerStateChange
    suspend fun setWaivesMerits(credentials: Credentials, on: Boolean) =
        send(credentials, "SetRinunciaBenemerenze", flag("RinunciaBenemerenze", on))

    private fun flag(name: String, on: Boolean) = JsonObject(mapOf(name to JsonPrimitive(on)))

    private suspend fun send(credentials: Credentials, method: String, args: JsonObject) {
        client.custom(credentials, "DonatoreWS", method, args)
    }

    private companion object {
        val DAYS = listOf("lunedi", "martedi", "mercoledi", "giovedi", "venerdi", "sabato", "domenica").zip(DayOfWeek.entries)
    }
}
