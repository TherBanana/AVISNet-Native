package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

// Typed models, parser and API of the donor's appointments (`DonatoreAppuntamentoWS`,
// docs/api/10-v1-endpoints.md, sec. 5.1, dialect D). "Wire" models like those of the donor: no
// dependency, no `JsonElement`, text as the server wrote it (only trimmed, no recasing).

/**
 * Which appointments a request asks for: [UPCOMING] (`Prossimi` = `1`) or [PAST] (`-1`). The server
 * takes `Prossimi` as a JSON **number**, neither a boolean nor a string.
 *
 * Unverified: C2 (type of `Prossimi` on the server and the semantics of `-1`: the legacy only sends
 * `1` and `-1`, and its own label for `-1` is wrong, so the value is taken from the contract).
 */
enum class AppointmentDirection(internal val wire: Int) {
    UPCOMING(1),
    PAST(-1),
}

/**
 * `Tipo` of an appointment (`0..8`, docs/api/10-v1-endpoints.md sec. 5.1). A missing value, a
 * negative one or one beyond `8` is [NONE]: "not recognised", as in the contract. What a tap does
 * for each type (open the donation, the booking, nothing) is a decision of the UI, not of the protocol.
 *
 * Unverified: values above 8 (the server may add types; they read as [NONE] until documented).
 */
enum class AppointmentType(val code: Int) {
    NONE(0),
    SCHEDULED(1),
    EXAMS(2),
    CONVOCATION_WITHOUT_APPOINTMENT(3),
    PROPOSAL(4),
    WAITING_LIST(5),
    APPROVED_FROM_PROPOSAL(6),
    APPROVED_FROM_CONVOCATION(7),
    APPROVED_FROM_WAITING_LIST(8),
    ;

    companion object {
        /** The type with [code]; `null`, a negative code or one beyond `8` is [NONE]. */
        fun fromCode(code: Int?): AppointmentType = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/**
 * One row of the appointments list. [key] is `null` unless both `IDSezione` and `Numero` are
 * numbers (the item is kept anyway). [date] and [time] are wall-clock values of the province
 * server, without a zone, `null` when the server sent no real value (`00000000`, other shapes,
 * placeholders). [place] and [activity] are `null` for a missing value or the "Nessun valore"
 * placeholder: the "no place" text belongs to the UI. [isPast] is `false` when `Passato` is missing.
 * [examKey] and [donationKey] are the keys of the linked exam and donation, when present.
 *
 * Date, place and keys of an appointment are personal and health data: [toString] is redacted.
 */
data class Appointment(
    val key: RecordKey?,
    val type: AppointmentType,
    val isPast: Boolean,
    val date: LocalDate?,
    val time: LocalTime?,
    val place: String?,
    val activity: String?,
    val isMobile: Boolean,
    val hasExam: Boolean,
    val hasDonation: Boolean,
    val examKey: RecordKey?,
    val donationKey: RecordKey?,
) {
    override fun toString(): String = "Appointment(***)"
}

/**
 * Reads one `DonatoreAppuntamento` object into an [Appointment].
 *
 * Tolerant by design: a missing, null, empty or placeholder field is `null` (or `false` for a
 * flag, [AppointmentType.NONE] for `Tipo`), never an exception; unknown keys are ignored. The only
 * failure of the callers is a `Result` or an item of the wrong shape, reported as `Malformed`.
 */
internal object AppointmentParser {
    fun parse(o: JsonObject): Appointment = Appointment(
        key = o.recordKey("IDSezione", "Numero"),
        type = AppointmentType.fromCode(o.int("Tipo")),
        isPast = o.bool("Passato") ?: false,
        // Strict on purpose: DataXCG must be exactly 8 digits, otherwise null (the legacy reads the first 8
        // digits of any length; to be checked on the real server, docs/api/99-open-questions.md, C10).
        date = LegacyDates.parseDate8(o.valued("DataXCG")),
        time = LegacyDates.parseTime(o.valued("OraXCG")),
        place = o.valued("Dove"),
        activity = o.valued("Cosa"),
        isMobile = o.bool("Mobile") ?: false,
        hasExam = o.bool("ConEsame") ?: false,
        hasDonation = o.bool("ConDonazione") ?: false,
        examKey = o.recordKey("IDSezioneEsame", "NumeroEsame"),
        donationKey = o.recordKey("IDSezioneDonazione", "NumeroDonazione"),
    )
}

/**
 * The donor's appointments: `DonatoreAppuntamentoWS.GetEntitiesCount` and `GetEntities`
 * (docs/api/10-v1-endpoints.md, sec. 5.1). Future appointments are the same list with
 * [AppointmentDirection.UPCOMING]; there is no separate "my bookings" call.
 *
 * The list comes back in the order of the server (`Data DESC`). The legacy re-sorts it by distance
 * from today (`OrdinaAppuntamenti`); that is presentation and needs an injected "today", so it is
 * left to the layers above (`:data`/UI). Paging is the legacy's: `StartPage` 0 and a `MaxRows`
 * that grows by [DEFAULT_PAGE_SIZE] on each "load more"; [count] says how many remain.
 *
 * Failures are the [ProtocolException] of [AvisClient.entity] (`Application` with the server's
 * own text, `Server`, `CredentialsRejected`), `Malformed` (fixed message, no cause, never quoting
 * the reply) for a `Result` of the wrong shape, plus [TransportException] and
 * [MalformedResponseException]. Replies hold personal and health data: this class does not log
 * and no exception it throws carries a value from a reply, except the server's own `Error` text
 * of an `Application` failure (see [ProtocolError]).
 *
 * Unverified: C1 (`MaxRows`/`StartPage`/`StartRow`: real server paging, `MaxRows` 0 meaning "all"),
 * C2 (type and semantics of `Prossimi` `-1`), C3 (`OrderByExpression`: only the observed
 * `"Data DESC"` is sent, never another value), `Tipo` above 8.
 */
class AppointmentsApi(private val client: AvisClient) {
    /**
     * `GetEntitiesCount`: how many appointments of [direction] the donor has in total. A `null` or
     * absent `Result` is 0, a negative one too. The same `Argument` as [list] is sent, with the
     * default page size (the server is not known to look at `MaxRows` for a count, C1).
     *
     * @throws ProtocolException `Malformed` if `Result` is neither a number nor a numeric string.
     */
    suspend fun count(credentials: Credentials, direction: AppointmentDirection): Int =
        client.entity(credentials, "DonatoreAppuntamento", "GetEntitiesCount", argument(credentials, direction, DEFAULT_PAGE_SIZE))
            .resultCount()

    /**
     * `GetEntities`: up to [maxRows] appointments of [direction], in the server's order. An empty,
     * `null` or absent `Result` is an empty list.
     *
     * @throws IllegalArgumentException if [maxRows] is not positive (nothing is sent).
     * @throws ProtocolException `Malformed` if `Result` is not an array of objects.
     */
    suspend fun list(
        credentials: Credentials,
        direction: AppointmentDirection,
        maxRows: Int = DEFAULT_PAGE_SIZE,
    ): List<Appointment> =
        client.entity(credentials, "DonatoreAppuntamento", "GetEntities", argument(credentials, direction, maxRows))
            .resultObjects()
            .map(AppointmentParser::parse)

    private fun argument(credentials: Credentials, direction: AppointmentDirection, maxRows: Int): JsonObject =
        listArgument(maxRows, "Data DESC") {
            put("Prossimi", direction.wire)
            putDonorKey(credentials.identity)
        }

    companion object {
        /** `MaxRows` of the first page, and the step of the legacy's "load more". */
        const val DEFAULT_PAGE_SIZE = 10
    }
}
