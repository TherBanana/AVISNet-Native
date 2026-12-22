package dev.avisnet.next.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.avisnet.next.app.R
import dev.avisnet.next.data.DataError

/** Il margine laterale di tutte le schermate. */
val Gutter = 24.dp

/** Titolo grande di una schermata, annunciato come intestazione. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
}

/** Titolo di una sezione, annunciato come intestazione. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

/** Riga in alto con freccia (o X) e un titolo piccolo; tiene conto di barra di stato e ritagli dello schermo. */
@Composable
fun TopRow(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector = AvisIcons.Back, @StringRes label: Int = R.string.back) {
    Row(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) { Icon(icon, stringResource(label)) }
        Spacer(Modifier.width(4.dp))
        Text(title, style = MaterialTheme.typography.titleSmall)
    }
}

/** Il pulsante principale. Con [busy] mostra che lavora e non si puo' premere. [color] cambia solo per il gesto di donare. */
@Composable
fun MainButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    color: Color = Avis.colors.field,
) {
    val busyLabel = stringResource(R.string.loading)
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 56.dp),
        enabled = enabled && !busy,
        shape = RoundedCornerShape(28.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = Avis.colors.onField,
            disabledContainerColor = if (busy) color else Avis.colors.line,
            disabledContentColor = if (busy) Avis.colors.onField else Avis.colors.muted,
        ),
    ) {
        if (busy) {
            CircularProgressIndicator(
                Modifier.size(24.dp).semantics { contentDescription = busyLabel },
                color = Avis.colors.onField,
                strokeWidth = 2.5.dp,
            )
        } else {
            Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

/** Il pulsante secondario, con il solo bordo. */
@Composable
fun SideButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 54.dp),
        enabled = enabled,
        shape = RoundedCornerShape(28.dp),
        border = BorderStroke(1.5.dp, if (enabled) Avis.colors.accent else Avis.colors.line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Avis.colors.accent),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

/** Errore a tutto spazio, quando non c'e' niente da mostrare: la goccia vuota, cosa e' successo, "Riprova". */
@Composable
fun ErrorPanel(error: DataError, onRetry: (() -> Unit)?, modifier: Modifier = Modifier) {
    val text = error.text()
    MessagePanel(text.title, text.body, modifier) {
        if (onRetry != null) MainButton(stringResource(R.string.retry), onRetry, Modifier.widthIn(min = 160.dp))
    }
}

/** Una schermata vuota: la goccia tratteggiata, un titolo e una frase. */
@Composable
fun MessagePanel(title: String, body: String?, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Drop(Avis.colors.accent, Modifier.width(104.dp), outlined = true)
        Spacer(Modifier.height(12.dp))
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        if (body != null) Text(body, color = Avis.colors.muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        action()
    }
}

/** Avviso in linea: i dati visibili sono quelli di prima, oppure un'azione non e' riuscita. */
@Composable
fun InlineNotice(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().background(Avis.colors.soft, RoundedCornerShape(18.dp)).padding(PaddingValues(18.dp, 14.dp))) {
        Text(text, color = Avis.colors.ink, style = MaterialTheme.typography.bodyMedium)
    }
}
