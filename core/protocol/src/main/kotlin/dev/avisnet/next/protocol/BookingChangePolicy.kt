package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Outcome of [BookingChangePolicy.evaluate]: whether the user may cancel or replace a booking. */
sealed interface BookingChangeDecision {
    /** The client offers "Cancella" and "Modifica" (the server checks again). */
    data object Allowed : BookingChangeDecision

    /** The booking cannot be changed from the app (flags of the province, or a convocation). */
    data object NotAllowed : BookingChangeDecision

    /**
     * Allowed by the flags but the appointment is less than [minimumDaysBefore] days away (or already
     * past): [notice] is the province's text to show, `null` when it has none.
     */
    data class TooLate(val minimumDaysBefore: Int, val notice: String?) : BookingChangeDecision
}

/**
 * The client-side rule on when a donor may cancel ("Cancella") or replace ("Modifica") an existing
 * booking (docs/api/10-v1-endpoints.md, sec. 6.10). The server verifies the flags and the notice again
 * and has the last word: this only decides what the app offers. It reads no clock: "today" is a
 * parameter, the wall-clock date of the province server as the caller knows it (D8).
 *
 * Unverified: D4 (type of `MessaggioPrenotazione`), D5 (is `ESISTECONVOCAZIONE` cancellable? the legacy
 * falls through to "yes" by a missing `break`, the intent was "never": treated as never), D6 (codes of
 * existing bookings not listed: allowed, the server decides), D9 (error text when a slot is taken).
 */
object BookingChangePolicy {
    private const val CONSENT = "ConsentiCancellazioneDaUtente"
    private const val CONFIRMED_PROPOSAL = "PermettiEliminazioneUtenteProposteConfermate"
    private const val PROPOSAL_MODE = "PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaPropostaPrenotazione"
    private const val DIRECT_MODE = "PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaAppuntamentoDiretto"
    private const val LIMIT_DAYS = "GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi"
    private const val LIMIT_NOTICE = "TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoAferesi"
    private const val EXAMS = "PermettiEliminazioneUtenteEventiSanitari"
    private const val EXAMS_AVISNET = "PermettiEliminazioneUtenteEventiSanitariAncheAVISNet"
    private const val EXAMS_LIMIT_DAYS = "GiorniLimiteAnticipoCancellazioneAppuntamentoEventiSanitari"
    private const val EXAMS_LIMIT_NOTICE = "TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoEventiSanitari"

    /**
     * Without `ConsentiCancellazioneDaUtente` nothing can be changed. Then, by code: proposal and
     * mobile booking yes; confirmed proposal and the two AVISNet modes each with their own flag;
     * convocation never; legacy and unknown codes yes (the server decides). Then the notice: when the
     * date is known the limit is [ExistingBooking.cancellationLimitDays], or, when the field is missing,
     * the province's `GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi`, or 0 (a negative value
     * counts as missing, at each step); fewer days than the
     * limit (a past date included) is [BookingChangeDecision.TooLate], exactly the limit is allowed. A
     * missing date cannot be evaluated: [BookingChangeDecision.Allowed].
     *
     * Exams have flags, limit and notice of their own: a mobile booking needs `PermettiEliminazioneUtenteEventiSanitari`, one
     * made by the section (`ESISTEPRENOTAZIONE`) also `...AncheAVISNet`.
     */
    fun evaluate(existing: ExistingBooking, config: ProvinceConfig, today: LocalDate): BookingChangeDecision {
        if (!config.isFlagOn(CONSENT)) return BookingChangeDecision.NotAllowed
        val exams = existing.kind == BookingKind.EXAMS
        val byCode = if (exams) examsAllowed(existing.code, config) else when (existing.code) {
            ExistingBookingCode.PROPOSAL -> true
            ExistingBookingCode.CONFIRMED_PROPOSAL -> config.isFlagOn(CONFIRMED_PROPOSAL)
            ExistingBookingCode.AVISNET_PROPOSAL_MODE -> config.isFlagOn(PROPOSAL_MODE)
            ExistingBookingCode.AVISNET_DIRECT_MODE -> config.isFlagOn(DIRECT_MODE)
            ExistingBookingCode.MOBILE -> true
            ExistingBookingCode.CONVOCATION -> false
            ExistingBookingCode.LEGACY_BOOKING,
            ExistingBookingCode.LEGACY_AVISNET,
            ExistingBookingCode.OTHER,
            -> true
        }
        if (!byCode) return BookingChangeDecision.NotAllowed

        val date = existing.date ?: return BookingChangeDecision.Allowed
        // A negative value is "not given" (the .NET convention, and the legacy `g >= 0`): next source.
        val limit = existing.cancellationLimitDays?.takeIf { it >= 0 }
            ?: config.intFlag(if (exams) EXAMS_LIMIT_DAYS else LIMIT_DAYS)?.takeIf { it >= 0 }
            ?: 0
        return if (ChronoUnit.DAYS.between(today, date) < limit) {
            BookingChangeDecision.TooLate(limit, config.textFlag(if (exams) EXAMS_LIMIT_NOTICE else LIMIT_NOTICE))
        } else {
            BookingChangeDecision.Allowed
        }
    }

    private fun examsAllowed(code: ExistingBookingCode, config: ProvinceConfig): Boolean = when (code) {
        ExistingBookingCode.MOBILE -> config.isFlagOn(EXAMS)
        ExistingBookingCode.LEGACY_BOOKING -> config.isFlagOn(EXAMS) && config.isFlagOn(EXAMS_AVISNET)
        ExistingBookingCode.CONVOCATION -> false
        else -> true
    }
}
