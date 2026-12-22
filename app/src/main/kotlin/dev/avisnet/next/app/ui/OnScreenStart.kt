package dev.avisnet.next.app.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.LifecycleStartEffect

/** [action] quando la schermata compare e ogni volta che l'app torna in primo piano. */
@Composable
internal fun OnScreenStart(key: Any, action: () -> Unit) {
    LifecycleStartEffect(key) {
        action()
        onStopOrDispose { }
    }
}
