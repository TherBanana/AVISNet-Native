package dev.avisnet.next.app.ui

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import java.util.WeakHashMap

/** Cosa una schermata chiede alla finestra finche' e' visibile. */
private class Request(val darkBackground: Boolean, val lightNavigation: Boolean, val bright: Boolean)

/**
 * Le richieste attive su una finestra. Durante una transizione due schermate convivono: "salva e ripristina" in ognuna
 * lascerebbe lo stato sbagliato, quindi si tiene lo stato di partenza una volta sola e vale l'ultima richiesta.
 */
private class Requests(private val window: Window) {
    private val controller = WindowCompat.getInsetsController(window, window.decorView)
    private val statusBars = controller.isAppearanceLightStatusBars
    private val navigationBars = controller.isAppearanceLightNavigationBars
    private val brightness = window.attributes.screenBrightness
    private val keptOn = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
    val active = mutableListOf<Request>()

    fun apply() {
        val top = active.lastOrNull()
        controller.isAppearanceLightStatusBars = if (top == null) statusBars else !top.darkBackground
        controller.isAppearanceLightNavigationBars = if (top?.lightNavigation == true) true else navigationBars
        val bright = active.any { it.bright }
        window.attributes = window.attributes.also { it.screenBrightness = if (bright) 1f else brightness }
        if (bright || keptOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

private val windows = WeakHashMap<Window, Requests>()

@Composable
private fun WindowRequest(darkBackground: Boolean, lightNavigation: Boolean, bright: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    DisposableEffect(window, view, darkBackground, lightNavigation, bright) {
        val requests = windows.getOrPut(window) { Requests(window) }
        val request = Request(darkBackground, lightNavigation, bright)
        requests.active.add(request)
        requests.apply()
        onDispose {
            requests.active.remove(request)
            requests.apply()
            if (requests.active.isEmpty()) windows.remove(window)
        }
    }
}

/** Icone di stato chiare, sopra il campo blu. */
@Composable
internal fun LightStatusIcons() = WindowRequest(darkBackground = true, lightNavigation = false, bright = false)

/** Schermata bianca da far leggere a un lettore: luminosita' al massimo, schermo acceso, icone scure. */
@Composable
internal fun ScannerWindow() = WindowRequest(darkBackground = false, lightNavigation = true, bright = true)
