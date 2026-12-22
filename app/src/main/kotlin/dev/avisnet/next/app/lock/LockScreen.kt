package dev.avisnet.next.app.lock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import dev.avisnet.next.app.R
import dev.avisnet.next.app.ui.Avis
import dev.avisnet.next.app.ui.MainButton
import dev.avisnet.next.app.ui.MessagePanel

/**
 * Al posto di tutto il resto finche' il donatore non conferma chi e'. La conferma si apre da sola una volta, poi col pulsante.
 * [prompt] e' di `MainActivity`: la risposta deve arrivare anche a un'app ricreata nel frattempo.
 */
@Composable
internal fun LockScreen(onUnlocked: () -> Unit, prompt: Unlock) {
    // Il blocco schermo e' stato tolto dalle impostazioni (Android lo permette solo a chi lo conosce): non c'e' piu' niente da chiedere.
    val ask = { if (!prompt()) onUnlocked() }
    var asked by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.withResumed { }
        if (!asked) {
            asked = true
            ask()
        }
    }
    Column(
        Modifier.fillMaxSize().background(Avis.colors.background).safeDrawingPadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
    ) {
        MessagePanel(stringResource(R.string.lock_title), stringResource(R.string.lock_body)) {
            MainButton(stringResource(R.string.lock_open), ask, Modifier.widthIn(min = 160.dp))
        }
    }
}
