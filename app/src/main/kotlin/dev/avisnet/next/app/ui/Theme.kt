package dev.avisnet.next.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.avisnet.next.app.R

/**
 * I colori del design ("Design app donatore"). Regola: il ROSSO e' solo la goccia, cioe' il sangue e il gesto di donare
 * (non e' il colore degli errori); tutto il resto e' blu.
 */
@Immutable
class AvisColors(
    val background: Color,
    val ink: Color,
    val muted: Color,
    /** Campo blu pieno: testata della tessera, prossimo appuntamento, pulsanti. */
    val field: Color,
    val onField: Color,
    val onFieldMuted: Color,
    val soft: Color,
    val line: Color,
    val drop: Color,
    /** La goccia su campo blu. */
    val dropOnField: Color,
    /** Testi e icone attivi sullo sfondo. */
    val accent: Color,
    val outline: Color,
    val bar: Color,
)

private val Light = AvisColors(
    background = Color(0xFFFFFFFF), ink = Color(0xFF0B1B26), muted = Color(0xFF4F6270), field = Color(0xFF005C93),
    onField = Color(0xFFFFFFFF), onFieldMuted = Color(0xFFCFE8F7), soft = Color(0xFFE3F1FA), line = Color(0xFFD5E0E8),
    drop = Color(0xFFD61F2B), dropOnField = Color(0xFFFF5A5F), accent = Color(0xFF005C93), outline = Color(0xFF6B7F8C),
    bar = Color(0xFFFFFFFF),
)

private val Dark = AvisColors(
    background = Color(0xFF07131B), ink = Color(0xFFEDF5FA), muted = Color(0xFFA3B7C4), field = Color(0xFF00436D),
    onField = Color(0xFFFFFFFF), onFieldMuted = Color(0xFFBFDDEE), soft = Color(0xFF12293A), line = Color(0xFF22394A),
    drop = Color(0xFFFF5A5F), dropOnField = Color(0xFFFF5A5F), accent = Color(0xFF8CCBF2), outline = Color(0xFF7F95A3),
    bar = Color(0xFF0C1C27),
)

private val LocalAvisColors = staticCompositionLocalOf { Light }

/** Accesso breve ai colori del design: `Avis.colors.field`. */
object Avis {
    val colors: AvisColors
        @Composable get() = LocalAvisColors.current
}

@OptIn(ExperimentalTextApi::class)
private fun hanken(weight: FontWeight) =
    Font(R.font.hanken_grotesk, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

private val Hanken = FontFamily(
    hanken(FontWeight.Normal),
    hanken(FontWeight.Medium),
    hanken(FontWeight.SemiBold),
    hanken(FontWeight.Bold),
    hanken(FontWeight.ExtraBold),
)

private fun style(size: Int, line: Int, weight: FontWeight, tracking: Double = 0.0) =
    TextStyle(fontFamily = Hanken, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.em)

private val Type = Typography(
    displayLarge = style(104, 92, FontWeight.ExtraBold, -0.05), // il numero del giorno in un campo blu
    displayMedium = style(76, 70, FontWeight.ExtraBold, -0.04), // il numero del giorno nella tessera
    displaySmall = style(44, 44, FontWeight.ExtraBold, -0.02), // il nome sulla tessera
    headlineLarge = style(38, 40, FontWeight.ExtraBold, -0.02), // il titolo di una schermata
    headlineMedium = style(26, 30, FontWeight.ExtraBold),
    headlineSmall = style(20, 25, FontWeight.ExtraBold),
    titleLarge = style(18, 24, FontWeight.Bold),
    titleMedium = style(17, 23, FontWeight.Bold), // titolo di sezione, pulsanti
    titleSmall = style(16, 22, FontWeight.SemiBold),
    bodyLarge = style(16, 23, FontWeight.Normal),
    bodyMedium = style(15, 21, FontWeight.Normal),
    bodySmall = style(14, 20, FontWeight.Normal),
    labelLarge = style(17, 23, FontWeight.Bold),
    labelMedium = style(14, 20, FontWeight.Medium),
    labelSmall = style(13, 17, FontWeight.Medium),
)

@Composable
fun AvisTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val c = if (dark) Dark else Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = c.accent, onPrimary = if (dark) c.background else c.onField,
        primaryContainer = c.soft, onPrimaryContainer = c.ink,
        secondary = c.accent, onSecondary = if (dark) c.background else c.onField,
        secondaryContainer = c.soft, onSecondaryContainer = c.ink,
        background = c.background, onBackground = c.ink, surface = c.background, onSurface = c.ink,
        surfaceVariant = c.soft, onSurfaceVariant = c.muted, surfaceTint = c.background,
        surfaceContainerLowest = c.background, surfaceContainerLow = c.bar, surfaceContainer = c.bar,
        surfaceContainerHigh = c.bar, surfaceContainerHighest = c.soft,
        outline = c.outline, outlineVariant = c.line,
    )
    CompositionLocalProvider(LocalAvisColors provides c) {
        MaterialTheme(colorScheme = scheme, typography = Type, content = content)
    }
}
