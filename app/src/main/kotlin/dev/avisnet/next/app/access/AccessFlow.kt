package dev.avisnet.next.app.access

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.ErrorPanel
import dev.avisnet.next.data.DataError

@Composable
fun AccessFlow(model: AccessModel, onAbout: () -> Unit) {
    BackHandler(enabled = model.block != null || model.step != Step.CHOOSE, onBack = model::back)
    val block = model.block
    if (block != null) {
        BlockScreen(block, model.busy, model::retryBlock, onAbout)
        return
    }
    when (model.step) {
        Step.CHOOSE -> ChooseScreen(model, onAbout)
        Step.LOGIN -> LoginScreen(model)
        Step.REQUEST -> RequestPinScreen(model)
        Step.PRIVACY -> PrivacyScreen(model.privacy.orEmpty(), model::back)
    }
}

/** Un blocco di versione o di servizio, a tutto schermo. Con [onAbout] porta anche dove si trova una versione nuova. */
@Composable
internal fun BlockScreen(error: DataError, busy: Boolean, onRetry: () -> Unit, onAbout: (() -> Unit)? = null) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Avis.colors.background).safeDrawingPadding()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ErrorPanel(error, onRetry.takeUnless { busy })
            if (busy) Spinner()
            if (onAbout != null) TextButton(onAbout) { Text(stringResource(R.string.about_title)) }
        }
    }
}

@Composable
internal fun Spinner(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.loading)
    CircularProgressIndicator(modifier.semantics { contentDescription = label }, color = Avis.colors.accent)
}
