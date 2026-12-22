package dev.avisnet.next.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser

/** Larghezza e altezza del disegno della goccia. */
const val DROP_WIDTH = 24f
const val DROP_HEIGHT = 26f

/** La goccia, il segno dell'app: una goccia rossa vale una donazione. */
fun dropPath(): Path = PathParser().parsePathString("M12 1.5C12 1.5 3.5 11.2 3.5 16.6a8.5 8.5 0 0 0 17 0C20.5 11.2 12 1.5 12 1.5Z").toPath()

private fun glintPath(): Path = PathParser().parsePathString("M7 16.8a5 5 0 0 0 3.2 4.6").toPath()

/** Disegna [path] (di [dropPath]) largo [width] pixel con l'angolo in [topLeft]. */
fun DrawScope.drawDrop(path: Path, color: Color, topLeft: Offset, width: Float) {
    val factor = width / DROP_WIDTH
    translate(topLeft.x, topLeft.y) { scale(factor, factor, pivot = Offset.Zero) { drawPath(path, color) } }
}

/** Una goccia decorativa (nessuna descrizione: il testo vicino dice cosa conta). [glint] aggiunge il riflesso. */
@Composable
fun Drop(color: Color, modifier: Modifier = Modifier, glint: Boolean = false, outlined: Boolean = false) {
    val drop = remember { dropPath() }
    val light = remember { glintPath() }
    Canvas(modifier.aspectRatio(DROP_WIDTH / DROP_HEIGHT)) {
        val factor = size.width / DROP_WIDTH
        scale(factor, factor, pivot = Offset.Zero) {
            if (outlined) {
                drawPath(drop, color, style = Stroke(.9f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.8f, 1.5f))))
            } else {
                drawPath(drop, color)
            }
            if (glint) drawPath(light, Color.White.copy(alpha = .55f), style = Stroke(.7f, cap = StrokeCap.Round))
        }
    }
}

/** La dimensione di una griglia di [count] gocce dentro [area]: la goccia piu' grande che ci sta, al massimo [maxWidth]. */
fun dropGrid(count: Int, area: Size, maxWidth: Float): DropGrid {
    if (count <= 0 || area.width <= 0f || area.height <= 0f) return DropGrid(0, 0f, 0f)
    var width = maxWidth
    while (width > 1f) {
        val gap = width * .28f
        val columns = ((area.width + gap) / (width + gap)).toInt().coerceAtLeast(1)
        val rows = (count + columns - 1) / columns
        if (rows * (width * DROP_HEIGHT / DROP_WIDTH + gap) - gap <= area.height) return DropGrid(columns, width, gap)
        width -= .5f
    }
    return DropGrid(((area.width) / 1.28f).toInt().coerceAtLeast(1), 1f, .28f)
}

/** @property columns gocce per riga; @property width larghezza di una goccia; @property gap spazio fra due. */
data class DropGrid(val columns: Int, val width: Float, val gap: Float)
