package dev.avisnet.next.app.card

import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Code39Test {
    private val alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-. $/+%*"

    @Test fun every_symbol_has_nine_elements_three_wide_and_is_unique() {
        val patterns = alphabet.map { code39Pattern(it)!! }
        assertEquals(44, patterns.size)
        patterns.forEach {
            assertEquals(9, it.length)
            assertEquals(3, it.count { e -> e == 'w' })
        }
        assertEquals(44, patterns.toSet().size)
    }

    @Test fun known_symbols() {
        assertEquals("nwnnwnwnn", code39Pattern('*'))
        assertEquals("wnnnnwnnw", code39Pattern('A'))
        assertEquals("nnnwwnwnn", code39Pattern('0'))
        assertEquals("nwnwnwnnn", code39Pattern('$'))
        assertEquals("nnnwnwnwn", code39Pattern('%'))
    }

    @Test fun unknown_characters_are_refused() {
        assertNull(code39Pattern('a'))
        assertNull(code39("*à*"))
        assertNull(code39(""))
    }

    @Test fun characters_are_separated_by_a_narrow_gap() {
        val modules = code39("**")!!
        assertEquals(19, modules.size)
        assertEquals(false, modules[9])
    }

    /** Il disegno del design (stretto 2, largo 5) e' un controllo indipendente della tabella. */
    @Test fun matches_the_bars_drawn_in_the_design() {
        val expected = (
            "0:2 7:2 11:5 18:5 25:2 29:5 36:2 40:2 44:5 54:2 58:2 62:5 " +
            "69:2 73:5 83:2 87:2 91:5 98:2 102:5 112:2 116:5 123:5 130:2 134:2 " +
            "141:2 145:5 152:2 156:2 160:5 170:2 174:5 181:2 185:2 192:2 196:5 203:5 " +
            "210:2 217:2 221:5 228:2 232:2 236:2 243:5 250:5 257:2 261:5 268:2 272:2 " +
            "279:2 283:5 290:5 297:5 307:2 311:2 315:2 319:5 326:2 333:2 337:2 341:5 " +
            "348:5 355:2 359:2 366:5 373:2 377:5 384:2 391:5 398:2 402:2 406:2 410:2 " +
            "417:5 424:5 431:2 435:5 442:2 449:2 453:2 457:5 464:2 471:5 478:5 485:2 " +
            "489:2 493:2 500:2 504:5 511:5 518:2"
            ).split(" ").map { bar -> bar.substringBefore(':').toInt() to bar.substringAfter(':').toInt() }
        var x = 0
        val bars = code39("*RSSMRA80A31H501Z*")!!.toList().mapIndexedNotNull { i, wide ->
            val width = if (wide) 5 else 2
            val bar = if (i % 2 == 0) x to width else null
            x += width
            bar
        }
        assertContentEquals(expected, bars)
    }

    @Test fun widths_are_whole_pixels_and_keep_the_quiet_zone() {
        val modules = code39("*RSSMRA80A31H501Z*")!!
        for (available in listOf(342, 624, 900, 1026, 2400)) {
            val w = barWidths(modules, available)
            assertTrue(w.total <= available, "$available")
            assertTrue(w.wide >= w.narrow * 2.5 && w.wide <= w.narrow * 3, "$available")
            assertEquals(modules.sumOf { if (it) w.wide else w.narrow } + 2 * QUIET_MODULES * w.narrow, w.total)
        }
        assertEquals(3, barWidths(modules, 1026).narrow)
    }
}
