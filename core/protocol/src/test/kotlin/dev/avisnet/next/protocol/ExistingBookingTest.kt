package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExistingBookingTest {
    private fun parse(text: String): ExistingBooking = ExistingBookingParser.parse(text)

    @Test
    fun parses_every_documented_code() {
        val expected = listOf(
            "ESISTEPROPOSTA" to ExistingBookingCode.PROPOSAL,
            "ESISTEPROPOSTACONFERMATA" to ExistingBookingCode.CONFIRMED_PROPOSAL,
            "ESISTEPRENOTAZIONEAVISNET(0)" to ExistingBookingCode.AVISNET_PROPOSAL_MODE,
            "ESISTEPRENOTAZIONEAVISNET(1)" to ExistingBookingCode.AVISNET_DIRECT_MODE,
            "ESISTEPRENOTAZIONEMOBILE" to ExistingBookingCode.MOBILE,
            "ESISTECONVOCAZIONE" to ExistingBookingCode.CONVOCATION,
            "ESISTEPRENOTAZIONE" to ExistingBookingCode.LEGACY_BOOKING,
            "ESISTEPRENOTAZIONEAVISNET" to ExistingBookingCode.LEGACY_AVISNET,
        )
        for ((raw, code) in expected) {
            val booking = parse("$raw|testo")
            assertEquals(code, booking.code, raw)
            assertEquals(raw, booking.rawCode)
        }
        assertEquals(8, expected.map { it.second }.toSet().size)

        val unknown = parse("ESISTEPRENOTAZIONEAVISNET(2)|testo")
        assertEquals(ExistingBookingCode.OTHER, unknown.code)
        assertEquals("ESISTEPRENOTAZIONEAVISNET(2)", unknown.rawCode)
        val other = parse("QUALCOSAALTRO|testo|20270115|12|77|3")
        assertEquals(ExistingBookingCode.OTHER, other.code)
        assertEquals("QUALCOSAALTRO", other.rawCode)
        // The parts after an unknown code are still read: any `|` is a state (D6).
        assertEquals(LocalDate.of(2027, 1, 15), other.date)
        assertEquals(BookingKey("12", "77"), other.key)
    }

    @Test
    fun the_code_is_matched_exactly_after_trim() {
        assertEquals(ExistingBookingCode.PROPOSAL, parse("  ESISTEPROPOSTA  |testo").code)
        assertEquals("ESISTEPROPOSTA", parse("  ESISTEPROPOSTA  |testo").rawCode)
        assertEquals(ExistingBookingCode.OTHER, parse("esistepreposta|testo").code)
        assertEquals(ExistingBookingCode.OTHER, parse("ESISTEPRENOTAZIONEAVISNET( 0 )|testo").code)
    }

    @Test
    fun parses_all_six_parts() {
        val booking = parse("ESISTEPRENOTAZIONEMOBILE|Hai già una prenotazione|20270115|12|77|3")

        assertEquals(ExistingBookingCode.MOBILE, booking.code)
        assertEquals("Hai già una prenotazione", booking.message)
        assertEquals(LocalDate.of(2027, 1, 15), booking.date)
        assertEquals(BookingKey("12", "77"), booking.key)
        assertEquals(3, booking.cancellationLimitDays)
    }

    @Test
    fun extra_parts_after_the_sixth_are_ignored() {
        val booking = parse("ESISTEPRENOTAZIONEMOBILE|testo|20270115|12|77|3|7|Reparto")

        assertEquals(3, booking.cancellationLimitDays)
        assertEquals(BookingKey("12", "77"), booking.key)
    }

    @Test
    fun optional_parts_missing_give_nulls() { // [RF1]
        val booking = parse("ESISTEPROPOSTA|testo")

        assertEquals(ExistingBookingCode.PROPOSAL, booking.code)
        assertEquals("testo", booking.message)
        assertNull(booking.date)
        assertNull(booking.key)
        assertNull(booking.cancellationLimitDays)
        assertNull(booking.target)

        // Only the first three parts: date but no key and no limit.
        val partial = parse("ESISTEPROPOSTA|testo|20270115")
        assertEquals(LocalDate.of(2027, 1, 15), partial.date)
        assertNull(partial.key)
        assertNull(partial.cancellationLimitDays)
        // Key present, limit missing (old servers).
        val noLimit = parse("ESISTEPROPOSTA|testo|20270115|12|77")
        assertEquals(BookingKey("12", "77"), noLimit.key)
        assertNull(noLimit.cancellationLimitDays)
    }

    @Test
    fun invalid_parts_give_null() { // [RF3]
        for (date in listOf("2027-01-15", "00000000", "00010101", "", "  ", "2027011", "20271301", "x", "Nessun valore")) {
            assertNull(parse("ESISTEPROPOSTA|testo|$date|12|77|3").date, "date '$date'")
        }
        for (limit in listOf("", " ", "x", "3.5", "null", "Nessun valore")) {
            assertNull(parse("ESISTEPROPOSTA|testo|20270115|12|77|$limit").cancellationLimitDays, "limit '$limit'")
        }
        for ((section, number) in listOf(
            "" to "77",
            "12" to "",
            " " to "77",
            "12" to "  ",
            "Nessun valore" to "77",
            "12" to "null",
            "undefined" to "77",
        )) {
            assertNull(parse("ESISTEPROPOSTA|testo|20270115|$section|$number|3").key, "key '$section'/'$number'")
        }
        // A bad part does not spoil the others.
        val booking = parse("ESISTEPROPOSTA|testo|x||77|3")
        assertNull(booking.date)
        assertNull(booking.key)
        assertEquals(3, booking.cancellationLimitDays)
    }

    @Test
    fun parts_are_trimmed() {
        val booking = parse(" ESISTEPROPOSTA | testo |20270115| 12 | 77 | 3 ")

        assertEquals("testo", booking.message)
        assertEquals(BookingKey("12", "77"), booking.key)
        assertEquals(3, booking.cancellationLimitDays)
    }

    @Test
    fun text_without_pipe_is_OTHER_with_no_message() {
        val booking = parse("Una prenotazione esiste già")

        assertEquals(ExistingBookingCode.OTHER, booking.code)
        assertNull(booking.message)
        assertNull(booking.date)
        assertNull(booking.key)
        assertNull(booking.cancellationLimitDays)
        assertNull(booking.target)

        // Ruling: a bare, exact documented code is still recognised (the contract's code list).
        val bare = parse("ESISTEPROPOSTA")
        assertEquals(ExistingBookingCode.PROPOSAL, bare.code)
        assertNull(bare.message)
    }

    @Test
    fun rawCode_is_empty_for_a_sentence_without_pipe() { // I-1
        // Free text may hold the date and the place of the appointment: never kept.
        assertEquals("", parse("Hai una prenotazione il 15/01/2027 al Centro X").rawCode)
        assertEquals("", parse("Una prenotazione esiste già").rawCode)
    }

    @Test
    fun rawCode_is_empty_when_the_first_part_is_not_shaped_like_a_code() { // I-1
        assertEquals("", parse("Prenotazione del 15/01|x").rawCode)
        assertEquals("", parse("|testo").rawCode)
        assertEquals("", parse("ESISTE PRENOTAZIONE|testo").rawCode)
        assertEquals("", parse("A".repeat(65) + "|testo").rawCode)
    }

    @Test
    fun rawCode_is_kept_for_an_unknown_but_code_shaped_text() { // I-1
        assertEquals("A".repeat(64), parse("A".repeat(64) + "|testo").rawCode)
        assertEquals("CODICENUOVO", parse("CODICENUOVO|Testo").rawCode)
        assertEquals("ESISTEPRENOTAZIONEAVISNET(2)", parse("ESISTEPRENOTAZIONEAVISNET(2)|Testo").rawCode)
        assertEquals("ESISTEPROPOSTA", parse("  ESISTEPROPOSTA  |testo").rawCode)
    }

    @Test
    fun placeholder_or_blank_message_is_null() { // [RF2]
        for (message in listOf("", "  ", "Nessun valore", "null", "undefined")) {
            assertNull(parse("ESISTEPROPOSTA|$message|20270115|12|77|3").message, "message '$message'")
        }
    }

    @Test
    fun localized_message_passes_through_unchanged() { // [RF4]
        val text = "Sie haben bereits einen Termin am 15.01.2027"
        val booking = parse("ESISTEPRENOTAZIONEMOBILE|$text|20270115|12|77|3")

        assertEquals(text, booking.message)
        val special = parse("ESISTEPROPOSTA|Bolzano/Bozen, Mühlbach, l'appuntamento, Straße|20270115|12|77")
        assertEquals("Bolzano/Bozen, Mühlbach, l'appuntamento, Straße", special.message)
    }

    @Test
    fun target_has_proposal_flag_only_for_ESISTEPROPOSTA() {
        for (code in ExistingBookingCode.entries) {
            val raw = when (code) {
                ExistingBookingCode.PROPOSAL -> "ESISTEPROPOSTA"
                ExistingBookingCode.CONFIRMED_PROPOSAL -> "ESISTEPROPOSTACONFERMATA"
                ExistingBookingCode.AVISNET_PROPOSAL_MODE -> "ESISTEPRENOTAZIONEAVISNET(0)"
                ExistingBookingCode.AVISNET_DIRECT_MODE -> "ESISTEPRENOTAZIONEAVISNET(1)"
                ExistingBookingCode.MOBILE -> "ESISTEPRENOTAZIONEMOBILE"
                ExistingBookingCode.CONVOCATION -> "ESISTECONVOCAZIONE"
                ExistingBookingCode.LEGACY_BOOKING -> "ESISTEPRENOTAZIONE"
                ExistingBookingCode.LEGACY_AVISNET -> "ESISTEPRENOTAZIONEAVISNET"
                ExistingBookingCode.OTHER -> "ALTRO"
            }
            val target = parse("$raw|testo|20270115|12|77|3").target
            assertEquals(BookingTarget(BookingKey("12", "77"), isProposal = code == ExistingBookingCode.PROPOSAL), target, raw)
        }
        // A missing part of the key: no target.
        assertNull(parse("ESISTEPROPOSTA|testo|20270115|12||3").target)
        assertNull(parse("ESISTEPROPOSTA|testo|20270115||77|3").target)
        assertNull(parse("ESISTEPROPOSTA|testo|20270115").target)
    }

    @Test
    fun toString_is_redacted() {
        val booking = parse("ESISTEPRENOTAZIONEMOBILE|Hai già una prenotazione|20270115|12|77|3")

        assertEquals("ExistingBooking(***)", booking.toString())
        assertEquals("BookingKey(***)", BookingKey("12", "77").toString())
        assertEquals("BookingTarget(***)", BookingTarget(BookingKey("12", "77"), isProposal = true).toString())
        val outcome = BookingOutcome.AlreadyExists(booking).toString()
        for (secret in listOf("77", "20270115", "Hai già", "2027")) {
            assertFalse(secret in outcome, "'$secret' leaked in $outcome")
        }
        assertTrue(outcome.contains("***"))
    }

    @Test
    fun parser_never_throws_on_odd_text() {
        for (text in listOf("", "|", "||||||", "|||||||||", " ", "\u0000|\u0000", "|testo", "a|b|c|d|e|f|g|h")) {
            val booking = parse(text)
            assertEquals(ExistingBookingCode.OTHER, booking.code, "text '$text'")
        }
    }
}
