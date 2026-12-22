package dev.avisnet.next.protocol

import java.time.LocalDate

/**
 * Code of the "a booking already exists" state (docs/api/10-v1-endpoints.md, sec. 6.10), the first
 * part of `CODICE|testo|yyyyMMdd|idSezione|numero|giorniLimite`. [OTHER] is any code not listed:
 * the state is the same, the raw code is kept in [ExistingBooking.rawCode] (D6) when it is shaped like
 * a code.
 */
enum class ExistingBookingCode {
    /** `ESISTEPROPOSTA`. */
    PROPOSAL,

    /** `ESISTEPROPOSTACONFERMATA`. */
    CONFIRMED_PROPOSAL,

    /** `ESISTEPRENOTAZIONEAVISNET(0)`: booked from AVISNet, proposal mode. */
    AVISNET_PROPOSAL_MODE,

    /** `ESISTEPRENOTAZIONEAVISNET(1)`: booked from AVISNet, direct appointment. */
    AVISNET_DIRECT_MODE,

    /** `ESISTEPRENOTAZIONEMOBILE`. */
    MOBILE,

    /** `ESISTECONVOCAZIONE`. */
    CONVOCATION,

    /** `ESISTEPRENOTAZIONE` (servers not updated). */
    LEGACY_BOOKING,

    /** `ESISTEPRENOTAZIONEAVISNET` (servers not updated). */
    LEGACY_AVISNET,

    /** Any other code. */
    OTHER,
}

/**
 * The state "the donor already has a booking, a proposal or a convocation". [rawCode] is the code as
 * the server wrote it (trimmed), kept only if it is shaped like a code (`[A-Z0-9_]+`, optionally
 * followed by `(digits)`, at most 64 characters) and `""` otherwise, so it never holds free text (a
 * sentence with the date or the place of the appointment) and is safe to log. [message] is the text to show, as the server wrote it (in the
 * language of the request, never altered), `null` for a missing or placeholder text. [date] is the
 * date of the future appointment and [key] its section and number, `null` for a missing or invalid
 * part (old servers do not send parts 3-6). [cancellationLimitDays] is part `[5]`, the days of notice
 * required to cancel.
 *
 * Date and keys of a booking are personal and health data: [toString] is redacted.
 *
 * Unverified: D6 (codes not listed), `[5]` as days only for apheresis.
 */
data class ExistingBooking(
    val code: ExistingBookingCode,
    val rawCode: String,
    val message: String?,
    val date: LocalDate?,
    val key: BookingKey?,
    val cancellationLimitDays: Int?,
    val kind: BookingKind = BookingKind.DONATION,
    /** Exams only: the department of the booking, the only one a replacement may be for. */
    val department: BookingOption? = null,
) {
    /** The booking to inspect, replace or cancel: [key] with `isProposal` only for [ExistingBookingCode.PROPOSAL]. */
    val target: BookingTarget?
        get() = key?.let { BookingTarget(it, code == ExistingBookingCode.PROPOSAL, kind) }

    override fun toString(): String = "ExistingBooking(***)"
}

/**
 * Reads `CODICE|testo|yyyyMMdd|idSezione|numero|giorniLimite` (parts 3-6 optional). Never throws and
 * never quotes the text: a part that is missing, empty, a placeholder or not interpretable is `null`
 * (RF3), unknown codes are [ExistingBookingCode.OTHER]. Text without `|` is read the same way: its
 * first part is the code, so a bare known code is recognised and anything else is [ExistingBookingCode.OTHER]
 * with no message. The parts beyond the sixth are ignored. For exams parts 6 and 7 are id and name of the department.
 */
internal object ExistingBookingParser {
    private const val MAX_CODE_LENGTH = 64
    private val CODE_SHAPE = Regex("[A-Z0-9_]+(\\([0-9]+\\))?")

    fun parse(text: String, kind: BookingKind = BookingKind.DONATION): ExistingBooking {
        val parts = text.split('|')
        val raw = parts[0].trim()
        return ExistingBooking(
            code = codeOf(raw),
            rawCode = raw.takeIf { it.length <= MAX_CODE_LENGTH && CODE_SHAPE.matches(it) } ?: "",
            message = parts.valuedPart(1),
            date = LegacyDates.parseDate8(parts.valuedPart(2)),
            key = key(parts.valuedPart(3), parts.valuedPart(4)),
            cancellationLimitDays = if (kind == BookingKind.EXAMS) null else parts.getOrNull(5)?.trim()?.toIntOrNull(),
            kind = kind,
            department = if (kind == BookingKind.EXAMS) parts.valuedPart(5)?.let { BookingOption(parts.valuedPart(6) ?: "", BookingId.of(it)) } else null,
        )
    }

    private fun List<String>.valuedPart(index: Int): String? = getOrNull(index)?.trim()?.takeIf { isValued(it) }

    private fun key(sectionId: String?, number: String?): BookingKey? =
        if (sectionId != null && number != null) BookingKey(sectionId, number) else null

    private fun codeOf(raw: String): ExistingBookingCode = when (raw) {
        "ESISTEPROPOSTA" -> ExistingBookingCode.PROPOSAL
        "ESISTEPROPOSTACONFERMATA" -> ExistingBookingCode.CONFIRMED_PROPOSAL
        "ESISTEPRENOTAZIONEAVISNET(0)" -> ExistingBookingCode.AVISNET_PROPOSAL_MODE
        "ESISTEPRENOTAZIONEAVISNET(1)" -> ExistingBookingCode.AVISNET_DIRECT_MODE
        "ESISTEPRENOTAZIONEMOBILE" -> ExistingBookingCode.MOBILE
        "ESISTECONVOCAZIONE" -> ExistingBookingCode.CONVOCATION
        "ESISTEPRENOTAZIONE" -> ExistingBookingCode.LEGACY_BOOKING
        "ESISTEPRENOTAZIONEAVISNET" -> ExistingBookingCode.LEGACY_AVISNET
        else -> ExistingBookingCode.OTHER
    }
}
