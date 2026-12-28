package dev.avisnet.next.app

import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.Surface
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.avisnet.next.app.lock.confirmIntent
import dev.avisnet.next.app.notices.AndroidAlerts
import dev.avisnet.next.app.ui.AvisTheme

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels {
        viewModelFactory {
            initializer {
                val app = application as AvisApplication
                AppModel(app.backend, app.scope, phoneSecure = { app.getSystemService(KeyguardManager::class.java).isDeviceSecure })
            }
        }
    }

    /** Registrata qui e non nella schermata: la risposta arriva anche se Android ha ricreato tutto dietro la conferma. */
    private val confirmation = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) model.unlocked()
    }

    private fun unlock(): Boolean {
        val confirm = confirmIntent(this, getString(R.string.lock_title), getString(R.string.lock_prompt)) ?: return false
        confirmation.launch(confirm)
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Nome, gruppo sanguigno e codice fiscale non restano nell'anteprima delle app recenti, che si apre senza
        // passare dal blocco. Prima di Android 13 l'unico modo toglie anche gli screenshot.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (savedInstanceState == null) follow(intent)
        setContent {
            AvisTheme { Surface { AvisApp(model, ::unlock) } }
        }
    }

    override fun onStart() {
        // Prima delle schermate: chi torna dopo un po' trova il blocco, non i dati.
        model.returned()
        super.onStart()
        model.checkForUpdates()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.left()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        if (intent.action == AndroidAlerts.OPEN_NOTICES) model.openNotices = true
    }
}
