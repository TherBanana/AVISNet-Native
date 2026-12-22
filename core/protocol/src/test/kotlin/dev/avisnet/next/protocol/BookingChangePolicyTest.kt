package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class BookingChangePolicyTest {
    private val today = LocalDate.of(2026, 12, 18)

    private companion object {
        const val CONSENT = "ConsentiCancellazioneDaUtente"
        const val CONFIRMED_PROPOSAL = "PermettiEliminazioneUtenteProposteConfermate"
        const val PROPOSAL_MODE = "PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaPropostaPrenotazione"
        const val DIRECT_MODE = "PermettiEliminazioneUtenteAppuntamentiNonMobileInModalitaAppuntamentoDiretto"
        const val LIMIT_DAYS = "GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi"
        const val LIMIT_NOTICE = "TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoAferesi"
    }

    private fun config(vararg flags: Pair<String, String>) = ProvinceConfig(1, mapOf(*flags))

    private val everyFlagOn = config(CONSENT to "1", CONFIRMED_PROPOSAL to "1", PROPOSAL_MODE to "1", DIRECT_MODE to "1")

    private fun booking(
        code: ExistingBookingCode,
        date: LocalDate? = null,
        limit: Int? = null,
    ) = ExistingBooking(code, "RAW", "Testo", date, BookingKey("12", "77"), limit)

    private fun decide(code: ExistingBookingCode, config: ProvinceConfig, date: LocalDate? = null, limit: Int? = null) =
        BookingChangePolicy.evaluate(booking(code, date, limit), config, today)

    @Test
    fun denied_when_ConsentiCancellazioneDaUtente_is_off_or_missing() {
        val withoutConsent = listOf(
            config(CONFIRMED_PROPOSAL to "1", PROPOSAL_MODE to "1", DIRECT_MODE to "1"),
            config(CONSENT to "0", CONFIRMED_PROPOSAL to "1", PROPOSAL_MODE to "1", DIRECT_MODE to "1"),
            config(CONSENT to "", CONFIRMED_PROPOSAL to "1"),
            config(CONSENT to "no"),
        )
        for (config in withoutConsent) {
            for (code in ExistingBookingCode.entries) {
                assertEquals(BookingChangeDecision.NotAllowed, decide(code, config), "$code")
            }
        }
    }

    @Test
    fun proposal_and_mobile_are_allowed() {
        val onlyConsent = config(CONSENT to "1")

        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.PROPOSAL, onlyConsent))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, onlyConsent))
    }

    @Test
    fun confirmed_proposal_needs_its_flag() {
        assertEquals(BookingChangeDecision.NotAllowed, decide(ExistingBookingCode.CONFIRMED_PROPOSAL, config(CONSENT to "1")))
        assertEquals(
            BookingChangeDecision.NotAllowed,
            decide(ExistingBookingCode.CONFIRMED_PROPOSAL, config(CONSENT to "1", CONFIRMED_PROPOSAL to "0", PROPOSAL_MODE to "1", DIRECT_MODE to "1")),
        )
        assertEquals(
            BookingChangeDecision.Allowed,
            decide(ExistingBookingCode.CONFIRMED_PROPOSAL, config(CONSENT to "1", CONFIRMED_PROPOSAL to "1")),
        )
        assertEquals(
            BookingChangeDecision.Allowed,
            decide(ExistingBookingCode.CONFIRMED_PROPOSAL, config(CONSENT to " TRUE ", CONFIRMED_PROPOSAL to "true")),
        )
    }

    @Test
    fun avisnet_modes_need_their_own_flags() {
        val onlyProposalMode = config(CONSENT to "1", PROPOSAL_MODE to "1")
        val onlyDirectMode = config(CONSENT to "1", DIRECT_MODE to "1")

        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.AVISNET_PROPOSAL_MODE, onlyProposalMode))
        assertEquals(BookingChangeDecision.NotAllowed, decide(ExistingBookingCode.AVISNET_DIRECT_MODE, onlyProposalMode))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.AVISNET_DIRECT_MODE, onlyDirectMode))
        assertEquals(BookingChangeDecision.NotAllowed, decide(ExistingBookingCode.AVISNET_PROPOSAL_MODE, onlyDirectMode))
        // The flag of confirmed proposals does not open either mode.
        val onlyConfirmed = config(CONSENT to "1", CONFIRMED_PROPOSAL to "1")
        assertEquals(BookingChangeDecision.NotAllowed, decide(ExistingBookingCode.AVISNET_PROPOSAL_MODE, onlyConfirmed))
        assertEquals(BookingChangeDecision.NotAllowed, decide(ExistingBookingCode.AVISNET_DIRECT_MODE, onlyConfirmed))
    }

    @Test
    fun convocation_is_never_allowed_even_with_every_flag_on() { // [RF5]
        assertEquals(BookingChangeDecision.NotAllowed, decide(ExistingBookingCode.CONVOCATION, everyFlagOn))
        // Not even with a date far enough and a limit of zero: it is not a matter of notice.
        assertEquals(
            BookingChangeDecision.NotAllowed,
            decide(ExistingBookingCode.CONVOCATION, everyFlagOn, date = today.plusDays(90), limit = 0),
        )
    }

    @Test
    fun legacy_and_unknown_codes_are_allowed_and_the_server_decides() {
        val onlyConsent = config(CONSENT to "1")

        for (code in listOf(ExistingBookingCode.LEGACY_BOOKING, ExistingBookingCode.LEGACY_AVISNET, ExistingBookingCode.OTHER)) {
            assertEquals(BookingChangeDecision.Allowed, decide(code, onlyConsent), "$code")
        }
    }

    @Test
    fun every_code_has_a_decision() {
        // A new code added to the enum must be placed in the table on purpose.
        for (code in ExistingBookingCode.entries) {
            val decision = decide(code, everyFlagOn)
            assertEquals(code != ExistingBookingCode.CONVOCATION, decision == BookingChangeDecision.Allowed, "$code")
        }
    }

    @Test
    fun limit_uses_the_per_booking_days_when_present() {
        // The province says 1 day, the booking says 5: the booking wins.
        val config = config(CONSENT to "1", LIMIT_DAYS to "1")

        assertEquals(BookingChangeDecision.TooLate(5, null), decide(ExistingBookingCode.MOBILE, config, today.plusDays(4), limit = 5))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, config, today.plusDays(5), limit = 5))
        // And the other way round: a booking limit of 0 beats a stricter province limit.
        val strict = config(CONSENT to "1", LIMIT_DAYS to "9")
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, strict, today.plusDays(1), limit = 0))
    }

    @Test
    fun limit_falls_back_to_the_province_days_when_the_field_is_missing() {
        val config = config(CONSENT to "1", LIMIT_DAYS to "5")

        // Legacy bug (Prenotazioni.js:205): with the field missing it compared with `undefined`.
        assertEquals(BookingChangeDecision.TooLate(5, null), decide(ExistingBookingCode.MOBILE, config, today.plusDays(3)))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, config, today.plusDays(5)))
        // Without either value the limit is zero: a future day is fine.
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, config(CONSENT to "1"), today.plusDays(1)))
        // A flag that is not a number is as good as missing.
        assertEquals(
            BookingChangeDecision.Allowed,
            decide(ExistingBookingCode.MOBILE, config(CONSENT to "1", LIMIT_DAYS to "abc"), today.plusDays(1)),
        )
    }

    @Test
    fun negative_booking_limit_is_absent_and_the_province_days_apply() { // M1
        val config = config(CONSENT to "1", LIMIT_DAYS to "3")

        // [5] = -5 is "no limit given" (.NET convention): the province's 3 days apply.
        assertEquals(BookingChangeDecision.TooLate(3, null), decide(ExistingBookingCode.MOBILE, config, today.plusDays(2), limit = -5))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, config, today.plusDays(3), limit = -1))
    }

    @Test
    fun negative_limits_everywhere_fall_back_to_zero() { // M1
        val negativeBoth = config(CONSENT to "1", LIMIT_DAYS to "-4")

        // Neither value is usable: the limit is 0, so yesterday is too late and tomorrow is fine.
        assertEquals(BookingChangeDecision.TooLate(0, null), decide(ExistingBookingCode.MOBILE, negativeBoth, today.minusDays(1), limit = -2))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, negativeBoth, today.plusDays(1), limit = -2))
    }

    @Test
    fun too_late_carries_days_and_notice() {
        val withNotice = config(CONSENT to "1", LIMIT_NOTICE to "Troppo tardi per annullare")

        val late = decide(ExistingBookingCode.MOBILE, withNotice, today.plusDays(3), limit = 5)

        val tooLate = assertIs<BookingChangeDecision.TooLate>(late)
        assertEquals(5, tooLate.minimumDaysBefore)
        assertEquals("Troppo tardi per annullare", tooLate.notice)
        assertEquals(BookingChangeDecision.TooLate(5, "Troppo tardi per annullare"), late)

        for (flags in listOf(config(CONSENT to "1"), config(CONSENT to "1", LIMIT_NOTICE to "Nessun valore"), config(CONSENT to "1", LIMIT_NOTICE to " "))) {
            val noNotice = assertIs<BookingChangeDecision.TooLate>(decide(ExistingBookingCode.MOBILE, flags, today.plusDays(3), limit = 5))
            assertEquals(5, noNotice.minimumDaysBefore)
            assertNull(noNotice.notice)
        }
    }

    @Test
    fun exactly_at_the_limit_is_allowed() {
        val config = config(CONSENT to "1")

        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, config, today.plusDays(5), limit = 5))
        assertEquals(BookingChangeDecision.TooLate(5, null), decide(ExistingBookingCode.MOBILE, config, today.plusDays(4), limit = 5))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, config, today, limit = 0))
    }

    @Test
    fun date_in_the_past_is_too_late() {
        val config = config(CONSENT to "1")

        assertEquals(BookingChangeDecision.TooLate(0, null), decide(ExistingBookingCode.MOBILE, config, today.minusDays(1), limit = 0))
        assertEquals(BookingChangeDecision.TooLate(0, null), decide(ExistingBookingCode.MOBILE, config, today.minusDays(1)))
    }

    @Test
    fun missing_date_is_allowed() {
        val config = config(CONSENT to "1", LIMIT_DAYS to "5")

        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.MOBILE, config, date = null, limit = 5))
        assertEquals(BookingChangeDecision.Allowed, decide(ExistingBookingCode.PROPOSAL, config, date = null))
    }

    @Test
    fun the_limit_does_not_open_a_code_the_table_denies() {
        // A not-allowed code stays not allowed even when the date and the limit would pass.
        val config = config(CONSENT to "1")

        assertEquals(
            BookingChangeDecision.NotAllowed,
            decide(ExistingBookingCode.CONFIRMED_PROPOSAL, config, today.plusDays(60), limit = 0),
        )
    }

    @Test
    fun the_limit_applies_to_every_allowed_code() {
        for (code in ExistingBookingCode.entries.filter { it != ExistingBookingCode.CONVOCATION }) {
            assertEquals(BookingChangeDecision.TooLate(7, null), decide(code, everyFlagOn, today.plusDays(2), limit = 7), "$code")
        }
    }
}
