package dev.avisnet.next.app.about

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.avisnet.next.protocol.TransportException
import java.util.concurrent.TimeUnit
import org.json.JSONException
import org.json.JSONObject

/** Una release piu' recente di quella installata. [notes] e' testo semplice. */
data class Release(val version: String, val notes: String)

/**
 * Chiede a GitHub qual e' l'ultima release e la confronta con quella installata. Avvisa e basta: non scarica e non installa.
 *
 * Il controllo da solo e' spento finche' l'utente non lo accende: GitHub vede l'indirizzo IP di chi chiede. Si usa dal thread
 * principale; [fetch] e' la risposta di [AppLinks.LATEST_RELEASE].
 */
class UpdateCheck(
    private val saved: SharedPreferences,
    private val installed: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val fetch: suspend () -> String,
) {
    var automatic by mutableStateOf(saved.getBoolean(AUTOMATIC, false))
        private set
    var busy by mutableStateOf(false)
        private set

    /** Com'e' andato l'ultimo controllo da quando l'app e' aperta; `null` se non ce ne sono stati. */
    var succeeded: Boolean? by mutableStateOf(null)
        private set

    /** Ricordata fra un avvio e l'altro, finche' non si installa. */
    var available: Release? by mutableStateOf(remembered())
        private set

    /** La versione gia' annunciata: la finestra di avviso compare una volta sola per ogni release. */
    private var told by mutableStateOf(saved.getString(TOLD, null))
    val toTell: Release? get() = available?.takeIf { it.version != told }

    fun changeAutomatic(on: Boolean) {
        automatic = on
        saved.edit { putBoolean(AUTOMATIC, on) }
    }

    fun markTold() {
        told = available?.version ?: return
        saved.edit { putString(TOLD, told) }
    }

    /** All'apertura dell'app: al massimo un controllo riuscito al giorno, e solo se acceso. */
    suspend fun checkIfDue() {
        // Un orologio spostato indietro non deve fermare i controlli.
        if (automatic && clock() - saved.getLong(CHECKED_AT, 0) !in 0 until EVERY_MILLIS) check()
    }

    suspend fun check() {
        if (busy) return
        busy = true
        try {
            val latest = parse(fetch())
            available = latest.takeIf { isNewer(it.version, installed) }
            saved.edit {
                putLong(CHECKED_AT, clock())
                putString(VERSION, available?.version)
                putString(NOTES, available?.notes)
            }
            succeeded = true
        } catch (_: TransportException) {
            succeeded = false
        } catch (_: JSONException) {
            succeeded = false
        } finally {
            busy = false
        }
    }

    private fun remembered(): Release? =
        saved.getString(VERSION, null)?.takeIf { isNewer(it, installed) }?.let { Release(it, saved.getString(NOTES, null).orEmpty()) }

    private companion object {
        const val AUTOMATIC = "automatic"
        const val CHECKED_AT = "checked-at"
        const val VERSION = "version"
        const val NOTES = "notes"
        const val TOLD = "told"
        val EVERY_MILLIS = TimeUnit.DAYS.toMillis(1)
    }
}

private val TAG = Regex("""v(\d{1,6}(?:\.\d{1,6}){1,3})""")
private const val MAX_NOTES = 4_000

/** @throws JSONException se la risposta non e' una release con un'etichetta `vX.Y.Z`. */
private fun parse(json: String): Release {
    val release = JSONObject(json)
    val version = TAG.matchEntire(release.getString("tag_name"))?.groupValues?.get(1) ?: throw JSONException("tag")
    return Release(version, if (release.isNull("body")) "" else plainNotes(release.optString("body")))
}

internal fun isNewer(candidate: String, installed: String): Boolean {
    val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
    val b = installed.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(a.size, b.size)) {
        val difference = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
        if (difference != 0) return difference > 0
    }
    return false
}

/** Le note di CHANGELOG.md senza i segni del Markdown e senza gli a capo a meta' frase. */
internal fun plainNotes(markdown: String): String {
    val lines = mutableListOf<String>()
    var joins = false
    for (raw in markdown.lines()) {
        val line = raw.trim()
        val starts = line.startsWith("- ") || line.startsWith("#")
        when {
            line.isEmpty() -> lines += ""
            joins && !starts -> lines[lines.lastIndex] += " $line"
            line.startsWith("- ") -> lines += "• " + line.drop(2)
            else -> lines += line.trimStart('#').trim()
        }
        joins = line.isNotEmpty() && !line.startsWith("#")
    }
    return lines.joinToString("\n")
        .replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1")
        .replace("**", "")
        .replace("`", "")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
        .take(MAX_NOTES)
}
