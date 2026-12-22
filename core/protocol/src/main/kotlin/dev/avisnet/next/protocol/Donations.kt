package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

// Typed model, parser and API of the donor's donations (`DonazioneWS`, docs/api/10-v1-endpoints.md,
// sec. 7.1, dialect D). "Wire" model like those of the donor and the appointments: no dependency,
// no `JsonElement`, text as the server wrote it (only trimmed, no recasing).

/**
 * One donation. [key] is `null` unless both `IDSezione` and `Numero` are numbers (the item is kept
 * anyway). [date] and [time] come from `DataOraXCG`: 14 digits (`yyyyMMddHHmmss`) give date and time,
 * 8 digits (`yyyyMMdd`) give the date only and [time] is `null`; no other length is accepted.
 * Both are wall-clock values of the province server, without a zone, and `null` when the server sent
 * no real value (`00000000`, `00010101`, any year before 1900, other shapes, placeholders).
 * [collectionPoint] (`DisplayPuntoPrelievo`) and [donationType] (`DisplayTipoDonazione`) are `null`
 * for a missing value or the "Nessun valore" placeholder: the "no value" text belongs to the UI.
 *
 * Date, place, type and key of a donation are personal and health data: [toString] is redacted.
 *
 * Unverified: C10 (whether `DataOraXCG` is `yyyyMMddHHmmss` or only `yyyyMMdd`: both are read).
 */
data class Donation(
    val key: RecordKey?,
    val date: LocalDate?,
    val time: LocalTime?,
    val collectionPoint: String?,
    val donationType: String?,
) {
    override fun toString(): String = "Donation(***)"
}

/**
 * Reads one `Donazione` object into a [Donation].
 *
 * Tolerant by design: a missing, null, empty or placeholder field is `null`, never an exception;
 * unknown keys are ignored. The only failure of the callers is a `Result` or an item of the wrong
 * shape, reported as `Malformed`.
 */
internal object DonationParser {
    fun parse(o: JsonObject): Donation {
        val moment = LegacyDates.parseMoment(o.valued("DataOraXCG"))
        return Donation(
            key = o.recordKey("IDSezione", "Numero"),
            date = moment?.date,
            time = moment?.time,
            collectionPoint = o.valued("DisplayPuntoPrelievo"),
            donationType = o.valued("DisplayTipoDonazione"),
        )
    }
}

/**
 * The donor's donations: `DonazioneWS.GetEntitiesCount` and `GetEntities` (docs/api/10-v1-endpoints.md,
 * sec. 7.1). The same operation serves the list, the last donation and the detail of one donation;
 * what changes is the `Argument`.
 *
 * The list comes back in the order of the server (`Data DESC`). Paging is the legacy's: `StartPage`
 * 0 and a `MaxRows` that grows by [DEFAULT_PAGE_SIZE] on each "load more"; [count] says how many
 * remain.
 *
 * Failures are the [ProtocolException] of [AvisClient.entity] (`Application` with the server's
 * own text, `Server`, `CredentialsRejected`), `Malformed` (fixed message, no cause, never quoting
 * the reply) for a `Result` of the wrong shape, plus [TransportException] and
 * [MalformedResponseException]. Replies hold personal and health data: this class does not log
 * and no exception it throws carries a value from a reply, except the server's own `Error` text
 * of an `Application` failure (see [ProtocolError]).
 *
 * Unverified: C7 (`latest` sends `IDSezione` and `Numero` as explicit JSON `null`, like the
 * legacy's serialized `NaN`: the server is not confirmed to accept it), C10 (format of
 * `DataOraXCG`), C1 (`MaxRows`/`StartPage`/`StartRow`: real server paging, `MaxRows` 0 meaning "all").
 */
class DonationsApi(private val client: AvisClient) {
    /**
     * `GetEntitiesCount`: how many donations the donor has in total. A `null` or absent `Result`
     * is 0, a negative one too. The same `Argument` as [list] is sent, with the default page size
     * (the server is not known to look at `MaxRows` for a count, C1).
     *
     * @throws ProtocolException `Malformed` if `Result` is neither a number nor a numeric string.
     */
    suspend fun count(credentials: Credentials): Int =
        client.entity(credentials, "Donazione", "GetEntitiesCount", pageArgument(credentials, DEFAULT_PAGE_SIZE))
            .resultCount()

    /**
     * `GetEntities`: up to [maxRows] donations, in the server's order (`Data DESC`). An empty,
     * `null` or absent `Result` is an empty list.
     *
     * @throws IllegalArgumentException if [maxRows] is not positive (nothing is sent).
     * @throws ProtocolException `Malformed` if `Result` is not an array of objects.
     */
    suspend fun list(credentials: Credentials, maxRows: Int = DEFAULT_PAGE_SIZE): List<Donation> =
        client.entity(credentials, "Donazione", "GetEntities", pageArgument(credentials, maxRows))
            .resultObjects()
            .map(DonationParser::parse)

    /**
     * `GetEntities` with `SoloUltimo` 1: the last donation, or `null` when the donor has none
     * (`Result` empty, `null` or absent). `IDSezione` and `Numero` are sent as explicit JSON `null`
     * (C7); `MaxRows` is 1 and the order `IDSezione ASC`, as the legacy sends them.
     *
     * @throws ProtocolException `Malformed` if `Result` is not an array of objects.
     */
    suspend fun latest(credentials: Credentials): Donation? {
        val argument = listArgument(maxRows = 1, orderBy = "IDSezione ASC") {
            putDonorKey(credentials.identity)
            put("IDSezione", JsonNull)
            put("Numero", JsonNull)
            put("SoloUltimo", 1)
        }
        return first(credentials, argument)
    }

    /**
     * `GetEntities` for one donation: [key] (`IDSezione`/`Numero` of the donation, not of the donor)
     * is sent as two integers, with `SoloUltimo` 0. `MaxRows` is 1 and the order `IDSezione ASC`, as
     * the legacy's detail page sends them: the contract only says "same parameters", but a detail
     * with `MaxRows` 10 ordered by date could return another donation. `null` when not found.
     *
     * @throws ProtocolException `Malformed` if `Result` is not an array of objects.
     */
    suspend fun detail(credentials: Credentials, key: RecordKey): Donation? {
        val argument = listArgument(maxRows = 1, orderBy = "IDSezione ASC") {
            putDonorKey(credentials.identity)
            put("IDSezione", key.sectionId)
            put("Numero", key.number)
            put("SoloUltimo", 0)
        }
        return first(credentials, argument)
    }

    private suspend fun first(credentials: Credentials, argument: JsonObject): Donation? =
        client.entity(credentials, "Donazione", "GetEntities", argument)
            .resultObjects()
            .firstOrNull()
            ?.let(DonationParser::parse)

    private fun pageArgument(credentials: Credentials, maxRows: Int): JsonObject =
        listArgument(maxRows, "Data DESC") {
            putDonorKey(credentials.identity)
            put("SoloUltimo", 0)
        }

    companion object {
        /** `MaxRows` of the first page, and the step of the legacy's "load more". */
        const val DEFAULT_PAGE_SIZE = 10
    }
}
