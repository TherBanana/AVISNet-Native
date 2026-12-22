package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

// Suspensions, merits and section of the donor (docs/api/20-v2-endpoints.md, sec. 2-4, dialect D). Reading only. Models are
// "wire" models like Donation: missing or placeholder values are null, texts are the server's. Failures are those of
// AvisClient.entity, plus Malformed for a Result of the wrong shape.

/** Where a suspension stands on a day. The server has no such field: the legacy computes it too (`Sospensioni.js`). */
enum class SuspensionStatus {
    ACTIVE,

    /** Still active (no real end), but the expected end has passed. */
    ACTIVE_OVERDUE,
    PLANNED,
    ENDED,
}

/** A period in which the donor cannot donate. Health data: [toString] is redacted. */
data class Suspension(
    val key: RecordKey?,
    val start: LocalDate?,
    val end: LocalDate?,
    val expectedEnd: LocalDate?,
    val description: String?,
) {
    /**
     * As the legacy: the first and the last day count as active, and only [end] ends a suspension, never [expectedEnd]. Without
     * a [start] (the legacy would say "planned") it counts as already started: better one warning too many.
     */
    fun status(today: LocalDate): SuspensionStatus {
        val started = start == null || start <= today
        return when {
            start == today || end == today || (started && (end == null || end > today)) ->
                if (expectedEnd != null && expectedEnd < today) SuspensionStatus.ACTIVE_OVERDUE else SuspensionStatus.ACTIVE
            started -> SuspensionStatus.ENDED
            else -> SuspensionStatus.PLANNED
        }
    }

    override fun toString(): String = "Suspension(***)"
}

/** An award of the donor. [collected]: whether it was handed over. [toString] is redacted. */
data class Merit(val key: RecordKey?, val date: LocalDate?, val description: String?, val collected: Boolean?) {
    override fun toString(): String = "Merit(***)"
}

/** The section the donor belongs to. It tells where the donor lives: [toString] is redacted. */
data class Section(
    val name: String?,
    val nationalCode: String?,
    val address: String?,
    val town: String?,
    val postalCode: String?,
    val email: String?,
    val phone: String?,
    val mobile: String?,
    val fax: String?,
) {
    override fun toString(): String = "Section(***)"
}

/** `DonatoreSospensioneWS`. */
class SuspensionsApi(private val client: AvisClient) {
    /** Up to [maxRows], the latest start first. */
    suspend fun list(credentials: Credentials, maxRows: Int): List<Suspension> =
        client.entity(credentials, "DonatoreSospensione", "GetEntities", listArgument(maxRows, "DataInizio DESC") { putDonorKey(credentials.identity) })
            .resultObjects()
            .map { o ->
                Suspension(
                    key = o.recordKey(),
                    start = LegacyDates.parseMoment(o.valued("DataInizioXCG"))?.date,
                    end = LegacyDates.parseMoment(o.valued("DataFineXCG"))?.date,
                    expectedEnd = LegacyDates.parseMoment(o.valued("DataFinePrevistaXCG"))?.date,
                    description = o.valued("DescrizioneSospensione"),
                )
            }
}

/** `DonatoreBenemerenzaWS`. */
class MeritsApi(private val client: AvisClient) {
    /** Up to [maxRows], the most recent first. */
    suspend fun list(credentials: Credentials, maxRows: Int): List<Merit> = read(
        credentials,
        listArgument(maxRows, "Data DESC") {
            putDonorKey(credentials.identity)
            put("SoloUltimo", 0)
        },
    )

    /** The last one (`SoloUltimo` 1, with the key as explicit `null` like [DonationsApi.latest]). */
    suspend fun latest(credentials: Credentials): Merit? = read(
        credentials,
        listArgument(1, "IDSezione ASC") {
            putDonorKey(credentials.identity)
            put("IDSezione", JsonNull)
            put("Numero", JsonNull)
            put("SoloUltimo", 1)
        },
    ).firstOrNull()

    private suspend fun read(credentials: Credentials, argument: JsonObject): List<Merit> =
        client.entity(credentials, "DonatoreBenemerenza", "GetEntities", argument).resultObjects().map { o ->
            Merit(o.recordKey(), LegacyDates.parseMoment(o.valued("DataXCG"))?.date, o.valued("DescrizioneBenemerenza"), o.bool("Ritirata"))
        }
}

/** `SezioneWS`. */
class SectionApi(private val client: AvisClient) {
    /** The section of the donor, `null` when the server knows none. */
    suspend fun mine(credentials: Credentials): Section? =
        client.entity(
            credentials,
            "Sezione",
            "GetEntities",
            listArgument(1, "ID ASC") { putDonorKey(credentials.identity, "IDSezioneDonatoreAppartenente", "NumeroDonatoreAppartenente") },
        ).resultObjects().firstOrNull()?.let { o ->
            Section(
                name = o.valued("Descrizione"),
                nationalCode = o.valued("CodiceNazionale"),
                address = o.valued("Indirizzo"),
                town = o.valued("DescrizioneComune"),
                postalCode = o.valued("Cap"),
                email = o.valued("EMail"),
                phone = o.valued("Telefono"),
                mobile = o.valued("Cellulare"),
                fax = o.valued("Fax"),
            )
        }
}
