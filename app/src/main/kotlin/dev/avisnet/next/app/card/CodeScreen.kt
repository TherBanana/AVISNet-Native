package dev.avisnet.next.app.card

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.avisnet.next.app.DonorModel
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.AvisIcons
import dev.avisnet.next.app.ui.AvisTheme
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.app.ui.MessagePanel
import dev.avisnet.next.app.ui.OnScreenStart
import dev.avisnet.next.app.ui.ScannerWindow
import dev.avisnet.next.data.Tesserino

@Composable
fun CodeScreen(model: DonorModel, onClose: () -> Unit) {
    // Processo ricreato: la schermata puo' essere la prima a chiedere la tessera.
    OnScreenStart(model) { model.card.ensure() }
    val card by model.card.state.collectAsStateWithLifecycle()
    ScannerWindow()
    // Sempre chiara: il lettore vuole nero su bianco.
    AvisTheme(dark = false) {
        Surface(Modifier.fillMaxSize(), color = Color.White) {
            Box(Modifier.background(Color.White).windowInsetsPadding(WindowInsets.safeDrawing)) {
                val value = card.value
                val code = value?.profile?.person?.barcodeText
                val error = card.error
                when {
                    value != null && code != null -> BigCode(value, code, Modifier.padding(start = 16.dp, end = 16.dp, top = 56.dp, bottom = 16.dp))
                    value == null && error != null -> ErrorPanel(error, onRetry = model.card::refresh, Modifier.align(Alignment.Center))
                    value == null && !card.loaded -> {
                        val loading = stringResource(R.string.loading)
                        CircularProgressIndicator(Modifier.align(Alignment.Center).semantics { contentDescription = loading })
                    }
                    else -> MessagePanel(stringResource(R.string.card_no_code), null, Modifier.align(Alignment.Center))
                }
                IconButton(onClick = onClose, modifier = Modifier.padding(start = 8.dp, top = 4.dp).size(48.dp)) {
                    Icon(AvisIcons.Close, stringResource(R.string.close))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BigCode(card: Tesserino, code: String, modifier: Modifier) {
    val portrait = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    val person = card.profile.person
    Box(modifier.fillMaxSize()) {
        Column(
            if (portrait) Modifier.quarterTurn() else Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            val name = listOfNotNull(person.firstName, person.lastName).joinToString(" ") { it.titleCased() }
            Text(name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
            Barcode(code, Modifier.fillMaxWidth().weight(1f, fill = false).height(170.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(person.fiscalCode.orEmpty().uppercase(), style = MaterialTheme.typography.titleMedium)
                card.profile.card.displayNumber?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

/**
 * Ruota di 90 gradi usando l'altezza come larghezza. Le misure pari tengono i bordi delle barre su pixel interi.
 */
private fun Modifier.quarterTurn() = layout { measurable, constraints ->
    val width = constraints.maxWidth / 2 * 2
    val height = constraints.maxHeight / 2 * 2
    val placeable = measurable.measure(Constraints.fixed(height, width))
    layout(width, height) {
        placeable.placeWithLayer((width - placeable.width) / 2, (height - placeable.height) / 2) { rotationZ = 90f }
    }
}
