package dev.avisnet.next.app.card

import dev.avisnet.next.data.DonationPage
import dev.avisnet.next.protocol.Donation
import org.junit.Test
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FormatTest {
    @Test fun names_are_capitalized() {
        assertEquals("De Luca", "DE LUCA".titleCased())
        assertEquals("D'Angelo", "D'ANGELO".titleCased())
        assertEquals("Anna-Maria", "ANNA-MARIA".titleCased())
        assertEquals("Nicolò", "NICOLÒ".titleCased())
        assertEquals("McDonald", "McDonald".titleCased())
        assertEquals("Avis Comunale di Prova", "AVIS COMUNALE DI PROVA".titleCased(keepParticles = true))
        assertEquals("Socio donatore", "SOCIO DONATORE".sentenceCased())
        assertEquals("sangue intero", "Sangue intero".midSentence())
        assertEquals("plasmaferesi", "PLASMAFERESI".midSentence())
        assertEquals("ECG", "ECG".midSentence())
    }

    @Test fun long_compound_names_go_on_two_lines() {
        assertEquals(listOf("Mario"), nameLines("Mario"))
        assertEquals(listOf("Maria Vittoria", "Alessandra"), nameLines("Maria Vittoria Alessandra"))
        assertEquals(listOf("De Luca", "D'Angelo"), nameLines("De Luca D'Angelo"))
    }

    @Test fun blood_group_accepts_the_possible_rh_formats() {
        for (rh in listOf("+", "POS", "positivo", "Positivo", "Rh+", "RH POSITIVO")) assertEquals("0+", bloodOf("0", rh)!!.short, rh)
        for (rh in listOf("-", "−", "NEG", "Negativo")) assertEquals("A−", bloodOf("A", rh)!!.short, rh)
        assertEquals("zero positivo", bloodOf("0", "+")!!.spoken)
        assertEquals("0 Rh positivo", bloodOf("O", "+")!!.long)
    }

    @Test fun blood_group_edge_cases() {
        assertEquals("AB", bloodOf("AB", "boh")!!.short)
        assertEquals("AB", bloodOf("AB", null)!!.short)
        assertEquals("0+", bloodOf("0+", "+")!!.short)
        assertEquals("B−", bloodOf("B RH NEG", null)!!.short)
        assertNull(bloodOf(null, "+"))
        assertNull(bloodOf(" ", "+"))
    }

    private fun donation(day: String?) = Donation(null, day?.let(LocalDate::parse), null, null, null)

    @Test fun history_groups_by_year_and_claims_a_start_only_when_complete() {
        val rows = listOf("2026-10-01", "2026-06-24", "2025-12-03").map(::donation)
        val all = historyOf(DonationPage(rows, 3), 3)
        assertEquals(2025, all.since)
        assertEquals(listOf(2026 to 2, 2025 to 1), all.years.map { it.first to it.second.size })
        val partial = historyOf(DonationPage(rows, 150), 3)
        assertNull(partial.since)
        assertEquals(147, partial.older)
        assertEquals(150, partial.total)
        assertNull(historyOf(DonationPage(rows + donation(null), 4), null).since)
        assertNull(historyOf(DonationPage(rows, 3), 40).since)
    }
}
