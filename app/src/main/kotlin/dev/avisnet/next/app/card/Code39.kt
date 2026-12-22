package dev.avisnet.next.app.card

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.avisnet.next.app.R
import kotlin.math.ceil

private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-. $/+%*"

/** Code 39, nello stesso ordine di [ALPHABET]: 9 elementi (barra, spazio, ...), il bit alto e' il primo, 1 = largo. */
private val PATTERNS = intArrayOf(
    0x034, 0x121, 0x061, 0x160, 0x031, 0x130, 0x070, 0x025, 0x124, 0x064,
    0x109, 0x049, 0x148, 0x019, 0x118, 0x058, 0x00D, 0x10C, 0x04C, 0x01C,
    0x103, 0x043, 0x142, 0x013, 0x112, 0x052, 0x007, 0x106, 0x046, 0x016,
    0x181, 0x0C1, 0x1C0, 0x091, 0x190, 0x0D0, 0x085, 0x184, 0x0C4, 0x0A8,
    0x0A2, 0x08A, 0x02A, 0x094,
)

/** Il disegno di un carattere come "nwnnwnwnn" (n stretto, w largo); `null` se Code 39 non lo codifica. */
internal fun code39Pattern(c: Char): String? {
    val i = ALPHABET.indexOf(c)
    if (i < 0) return null
    return String(CharArray(9) { if (PATTERNS[i] shr (8 - it) and 1 == 1) 'w' else 'n' })
}

/**
 * Gli elementi di [text] (che ha gia' i suoi asterischi), alternati barra/spazio a partire da una barra: `true` = largo.
 * Fra due caratteri c'e' uno spazio stretto. `null` se il testo e' vuoto o ha un carattere non codificabile.
 */
internal fun code39(text: String): BooleanArray? {
    if (text.isEmpty()) return null
    val out = ArrayList<Boolean>(text.length * 10)
    for (c in text) {
        val pattern = code39Pattern(c) ?: return null
        if (out.isNotEmpty()) out.add(false)
        pattern.forEach { out.add(it == 'w') }
    }
    return out.toBooleanArray()
}

/** Zona di quiete per lato, in moduli stretti. */
internal const val QUIET_MODULES = 10

/** Larghezze in pixel interi: [total] comprende le due zone di quiete. */
internal class BarWidths(val narrow: Int, val wide: Int, val total: Int)

/** I moduli piu' grandi che stanno in [available] pixel, con largo/stretto fra 2,5 e 3. */
internal fun barWidths(modules: BooleanArray, available: Int): BarWidths {
    val wides = modules.count { it }
    val narrows = modules.size - wides + 2 * QUIET_MODULES
    fun total(n: Int, w: Int) = n * narrows + w * wides
    var narrow = 1
    while (total(narrow + 1, ceil((narrow + 1) * 2.5).toInt()) <= available) narrow++
    var wide = ceil(narrow * 2.5).toInt()
    while (wide < narrow * 3 && total(narrow, wide + 1) <= available) wide++
    return BarWidths(narrow, wide, total(narrow, wide))
}

/** Nero su bianco anche col tema scuro (lo sfondo lo mette chi chiama): e' per un lettore, non per gli occhi. */
@Composable
internal fun Barcode(text: String, modifier: Modifier = Modifier) {
    val modules = remember(text) { code39(text) } ?: return
    val description = stringResource(R.string.card_barcode)
    Canvas(modifier.semantics { contentDescription = description }) {
        val widths = barWidths(modules, size.width.toInt())
        var x = ((size.width.toInt() - widths.total) / 2 + widths.narrow * QUIET_MODULES).toFloat()
        modules.forEachIndexed { i, wide ->
            val width = (if (wide) widths.wide else widths.narrow).toFloat()
            if (i % 2 == 0) drawRect(Color.Black, Offset(x, 0f), Size(width, size.height))
            x += width
        }
    }
}
