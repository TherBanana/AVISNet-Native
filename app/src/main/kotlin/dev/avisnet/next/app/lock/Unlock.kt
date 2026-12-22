package dev.avisnet.next.app.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/** Chiede lo sblocco del telefono; `false` se il telefono non ha un blocco schermo. */
typealias Unlock = () -> Boolean

/**
 * La conferma di sistema con [title] e [body]: impronta, volto, PIN o sequenza, quello che il telefono usa gia'.
 * [onResult] arriva anche se la schermata e' stata ricreata durante la conferma.
 */
@Composable
internal fun rememberUnlock(title: String, body: String, onResult: (unlocked: Boolean) -> Unit): Unlock {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        onResult(it.resultCode == Activity.RESULT_OK)
    }
    return {
        val confirm = confirmIntent(context, title, body)
        if (confirm != null) launcher.launch(confirm)
        confirm != null
    }
}

/** `null` se il telefono non ha un blocco schermo. */
internal fun confirmIntent(context: Context, title: String, body: String): Intent? {
    // Deprecata a favore di BiometricPrompt, che pero' accetta PIN e sequenza solo da Android 11: questa va su tutte.
    @Suppress("DEPRECATION")
    return context.getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(title, body)
}
