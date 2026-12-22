package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

// Typed models of the booking wizard (`CalendarioDonatoreWS`, docs/api/10-v1-endpoints.md, sec. 6).
// "Wire" models: no dependency, no `JsonElement` in the public properties, text as the server wrote it.
// The option, week, day and slot models hold no personal data (they describe the agenda of a
// section), so they keep the default `toString`; keys of a booking and the booking itself are redacted.

/**
 * The value of a choice (donation type, place, month), with the JSON type it arrived with
 * **preserved**: an id that came as an integer goes back as an integer, one that came as a string
 * goes back as a string, as the legacy does by resending the value untouched. From JSON, an integral
 * number is a number id; any other primitive (a string, a decimal number, a boolean) is a string id.
 *
 * Ids are opaque: the protocol never interprets them.
 *
 * Unverified: D1 (format of the ids of `Mesi`), type of the ids of places and donation types (number vs string).
 */
class BookingId private constructor(val text: String, val isNumber: Boolean) {
    /** The id as it goes into a request: a JSON number if [isNumber], a JSON string otherwise. */
    internal val json: JsonPrimitive =
        if (isNumber) JsonPrimitive(text.toLong()) else JsonPrimitive(text)

    override fun equals(other: Any?): Boolean =
        other is BookingId && other.text == text && other.isNumber == isNumber

    override fun hashCode(): Int = 31 * text.hashCode() + isNumber.hashCode()

    override fun toString(): String = "BookingId($text${if (isNumber) ", number" else ""})"

    companion object {
        /**
         * An id with [text]; as a JSON number if [isNumber].
         *
         * @throws IllegalArgumentException if [isNumber] and [text] is not the canonical text of an
         * integer (no sign `+`, no leading zeros, no non-ASCII digits): [text] and [json] never diverge.
         */
        fun of(text: String, isNumber: Boolean = false): BookingId {
            require(!isNumber || text.toLongOrNull()?.toString() == text) { "a numeric id must be an integer" }
            return BookingId(text, isNumber)
        }

        /** An integral JSON number is a number id, any other primitive a string id (the text as written). */
        internal fun fromJson(p: JsonPrimitive): BookingId {
            val number = !p.isString && p !is JsonNull && p.content.toLongOrNull() != null
            return BookingId(p.content, number)
        }
    }
}

/** A choice of the wizard: [label] to show, [id] to send back (donation types, places, months). */
data class BookingOption(val label: String, val id: BookingId)

/**
 * What is booked. The lab exams (docs/api/20-v2-endpoints.md, sec. 6) follow the same steps with methods and fields of their
 * own: the department (`Reparto`) stands where the donation type is, the exam section (`SezioneEsami`) where the place is.
 */
enum class BookingKind { DONATION, EXAMS }

/**
 * The place and the type chosen so far; sent as `SedeDonatore` and `TipoDonazione` (for exams `SezioneEsami` and `Reparto`).
 * [kind] decides which method a booking goes to.
 */
data class BookingChoice(val place: BookingId, val type: BookingId, val kind: BookingKind = BookingKind.DONATION)

/** A week of the calendar: [label] to show, [start] and [end] (wall-clock dates of the province server). */
data class BookingWeek(val label: String, val start: LocalDate, val end: LocalDate)

/** A bookable day: [label] to show and its [date]. */
data class BookingDay(val label: String, val date: LocalDate)

/**
 * A time slot, from the **value** of the `FasceOrarie` map
 * (`TipoCalendario|IDSezioneCalendario|NumeroCalendario|IDPPFOD|HH:mm|NumeroMacchina`). The fields are
 * the raw texts, as `PrenotaOrario` sends them back. [timeText] is the raw field `[4]` (what
 * `FasciaOraria` needs); [time] its reading, `null` if it is not a time (the slot stays bookable).
 *
 * Unverified: D3 (whether key or value holds the six fields; the value is always read).
 */
data class TimeSlot(
    val time: LocalTime?,
    val timeText: String,
    val calendarType: String,
    val calendarSectionId: String,
    val calendarNumber: String,
    val ppfodId: String,
    val machineNumber: String,
)

/**
 * Section and number of an existing appointment, as the strings the booking calls send. Personal
 * data (it identifies the donor's record): [toString] is redacted.
 */
data class BookingKey(val sectionId: String, val number: String) {
    override fun toString(): String = "BookingKey(***)"
}

/**
 * The appointment a booking call refers to (to replace, to inspect or to cancel). [isProposal] is
 * the `Proposta` flag. [toString] is redacted.
 *
 * Unverified: D7 (the `P_` prefix of proposals is client only: here the key plus [isProposal] is sent).
 */
data class BookingTarget(val key: BookingKey, val isProposal: Boolean, val kind: BookingKind = BookingKind.DONATION) {
    override fun toString(): String = "BookingTarget(***)"
}

/**
 * The target of a booking call for this appointment. Types `1`, `6`, `7`, `8` are bookings
 * (`isProposal = false`), `4` is a proposal, `2` a booking of exams; `0`, `3`, `5`, or a missing [Appointment.key] give
 * `null`: there is nothing to replace or inspect.
 */
fun Appointment.toBookingTarget(): BookingTarget? {
    val recordKey = key ?: return null
    val proposal = when (type) {
        AppointmentType.SCHEDULED,
        AppointmentType.APPROVED_FROM_PROPOSAL,
        AppointmentType.APPROVED_FROM_CONVOCATION,
        AppointmentType.APPROVED_FROM_WAITING_LIST,
        AppointmentType.EXAMS,
        -> false
        AppointmentType.PROPOSAL -> true
        AppointmentType.NONE,
        AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT,
        AppointmentType.WAITING_LIST,
        -> return null
    }
    return BookingTarget(BookingKey(recordKey.sectionId.toString(), recordKey.number.toString()), proposal, if (type == AppointmentType.EXAMS) BookingKind.EXAMS else BookingKind.DONATION)
}

/** What `PrenotaOrario` made of the request: a confirmed booking, or a proposal the section still has to approve. */
enum class BookingStatus { CONFIRMED, PROPOSAL }

/**
 * The reply of a successful `PrenotaOrario`. [serverMessage] is the text the server sent as
 * `MessaggioPrenotazione` when that value is a text (not a boolean), `null` otherwise. It is the
 * server's own text and may name the date and place of the donation: [toString] is redacted.
 *
 * Unverified: D4 (type of `MessaggioPrenotazione`).
 */
data class BookingConfirmation(val status: BookingStatus, val serverMessage: String?) {
    override fun toString(): String = "BookingConfirmation(***)"
}

/**
 * Result of a call of the wizard: [Done] with the value, or [AlreadyExists] when the server answers
 * that the donor already has a booking, a proposal or a convocation (a normal state, not an error:
 * `MethodOR.OperationOK = false` with a `|` in `Error`, docs/api/10-v1-endpoints.md, sec. 6, `[O]`).
 */
sealed interface BookingOutcome<out T> {
    data class Done<T>(val value: T) : BookingOutcome<T>

    data class AlreadyExists(val booking: ExistingBooking) : BookingOutcome<Nothing>
}
