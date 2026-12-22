package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Typed model, parser and API of the lab exams with a result (`DonatoreEsameWS`, docs/api/20-v2-endpoints.md, sec. 1,
// dialect C). Reports are not downloaded: they are read in the official app.

/**
 * One exam. [key] is `null` unless both parts are numbers. Exams are health data:
 * [toString] is redacted.
 */
data class Exam(val key: RecordKey?, val date: LocalDate?, val collectionPoint: String?) {
    override fun toString(): String = "Exam(***)"
}

internal object ExamParser {
    /** The list writes `IdSezione`, the detail `IDSezione`; the place has two names too. */
    fun exam(o: JsonObject): Exam = Exam(
        key = o.recordKey("IDSezione", "Numero") ?: o.recordKey("IdSezione", "Numero"),
        date = LegacyDates.parseMoment(o.valued("DataEsecuzioneXCG"))?.date,
        collectionPoint = o.valued("DescrizionePuntoPrelievo") ?: o.valued("DisplayDescrizionePuntoPrelievo"),
    )
}

/**
 * The exams of the donor that have a result (`HasEsito`). Reading only; failures are those of [AvisClient.custom], plus
 * `Malformed` for a list of the wrong shape.
 *
 * Unverified: E1 (the detail is read both as an object and as an array with one object: the legacy handles both).
 */
class ExamsApi(private val client: AvisClient) {
    /** `GetElencoEsamiPerDonatore`: all of them, in the order of the server. */
    suspend fun list(credentials: Credentials): List<Exam> =
        (client.custom(credentials, SERVICE, "GetElencoEsamiPerDonatore", argument(credentials, maxRows = 0, last = false))["ListaEsami"] ?: JsonNull)
            .resultObjects()
            .map(ExamParser::exam)

    /** `GetElencoRefertiPerEsami` without a key: the last exam, `null` when there is none. Its reports are not read. */
    suspend fun last(credentials: Credentials): Exam? {
        val args = JsonObject(
            argument(credentials, maxRows = 1, last = true) + buildJsonObject {
                put("IDSezione", JsonNull)
                put("Numero", JsonNull)
            },
        )
        return when (val found = client.custom(credentials, SERVICE, "GetElencoRefertiPerEsami", args)["RefertiEsame"]) {
            is JsonObject -> found
            is JsonArray -> found.resultObjects().firstOrNull()
            else -> null
        }?.let(ExamParser::exam)
    }

    private fun argument(credentials: Credentials, maxRows: Int, last: Boolean): JsonObject = buildJsonObject {
        put("MaxRows", maxRows)
        put("OrderByExpression", "IDSezione ASC")
        put("StartPage", 0)
        put("StartRow", JsonNull)
        putDonorKey(credentials.identity)
        put("HasEsito", true)
        put("TipologiaEsame", 0)
        put("SoloUltimo", if (last) 1 else 0)
    }

    private companion object {
        const val SERVICE = "DonatoreEsameWS"
    }
}
