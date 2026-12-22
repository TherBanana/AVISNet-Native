package dev.avisnet.next.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.rules.ActivityScenarioRule
import dev.avisnet.next.app.ui.AvisTheme
import java.io.File

typealias Rule = AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>

fun Rule.show(dark: Boolean = false, content: @Composable () -> Unit) = setContent { AvisTheme(dark) { Surface { content() } } }

/** Salva la schermata in `app/build/screenshots/<name>.png`, per guardarla: non e' un confronto automatico. */
fun Rule.save(name: String) {
    waitForIdle()
    val file = File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }
    file.outputStream().use { onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}
