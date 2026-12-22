package dev.avisnet.next.app.notices

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.MobileNotification
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Quello che serve del telefono: il lavoro periodico e le notifiche. */
interface AlertSystem {
    /** `false` se il donatore (o Android) ha bloccato le notifiche dell'app. */
    val allowed: Boolean

    /** Avvia il controllo periodico; se c'e' gia' non lo tocca, o ripartirebbe da capo a ogni apertura. */
    fun schedule()
    fun cancel()
    fun show(id: String, notice: MobileNotification)

    /** La sessione e' scaduta: senza PIN i controlli non possono continuare. */
    fun showExpired()
    fun clear()
}

/**
 * Gli avvisi dell'Avis come notifiche del telefono. NON sono push: il server manda le push solo all'app ufficiale (il suo
 * progetto Firebase), percio' qualche volta al giorno si rileggono gli avvisi e si mostrano quelli nuovi. Solo letture.
 *
 * Spenti finche' il donatore non li accende. [file] esiste solo se sono accesi e contiene impronte, mai testi: gli avvisi
 * possono parlare di salute.
 */
class NoticeAlerts(private val file: File, private val system: AlertSystem) {
    /** Le impronte gia' note; `null` = spenti. Senza [READY] manca ancora il punto di partenza: il primo elenco non si notifica. */
    private var known: Set<String>? by mutableStateOf(read())

    val on: Boolean get() = known != null
    val allowed: Boolean get() = system.allowed

    /** [shown] e' l'elenco sullo schermo, se c'e': da li' in poi un avviso e' nuovo. */
    @Synchronized fun turnOn(shown: List<MobileNotification>?) {
        save(shown?.let { it.map(::idOf).toSet() + READY }.orEmpty())
        system.schedule()
    }

    /** Anche all'uscita: gli avvisi di un account non devono arrivare dopo. */
    @Synchronized fun turnOff() {
        system.cancel()
        system.clear()
        known = null
        file.delete()
    }

    /** All'ingresso nell'app: i controlli si erano fermati se la sessione era scaduta. */
    @Synchronized fun resume() {
        if (on) system.schedule()
    }

    /** Gli avvisi sono sullo schermo: non serve piu' notificarli. */
    @Synchronized fun seen(shown: List<MobileNotification>) {
        val before = known ?: return
        save(before + shown.map(::idOf) + READY)
        system.clear()
    }

    /** Un controllo in background. Un errore passeggero non si dice e non si ritenta: c'e' il controllo dopo. */
    suspend fun check(read: suspend () -> DataResult<List<MobileNotification>>) {
        if (!on) return system.cancel()
        if (!allowed) return
        val result = read()
        synchronized(this) {
            // Spenti, o usciti, mentre si leggeva.
            val before = known ?: return
            when (result) {
                is DataResult.Success -> {
                    val fresh = result.value.associateBy(::idOf).filterKeys { it !in before }
                    save(before + fresh.keys + READY)
                    if (READY in before) fresh.entries.take(MAX_SHOWN).forEach { (id, notice) -> system.show(id, notice) }
                }
                is DataResult.Failure -> if (result.error is DataError.SessionExpired || result.error == DataError.NotLoggedIn) {
                    system.cancel()
                    system.showExpired()
                }
            }
        }
    }

    private fun save(next: Set<String>) {
        if (next == known && file.exists()) return
        // Le piu' vecchie escono: il server manda gli ultimi 15 giorni.
        val kept = (next - READY).toList().takeLast(MAX_KNOWN) + listOfNotNull(READY.takeIf { it in next })
        known = kept.toSet()
        try {
            val temporary = File(file.path + ".tmp")
            temporary.writeText(kept.joinToString("\n"))
            if (!temporary.renameTo(file)) file.writeText(kept.joinToString("\n"))
        } catch (_: IOException) {
            // Disco pieno: vale comunque finche' vive il processo.
        }
    }

    private fun read(): Set<String>? = try {
        if (file.exists()) file.readLines().filterTo(LinkedHashSet()) { it.isNotBlank() } else null
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val READY = "ready"
        const val MAX_SHOWN = 5
        const val MAX_KNOWN = 200
    }
}

private fun idOf(notice: MobileNotification): String =
    MessageDigest.getInstance("SHA-256")
        .digest(listOf(notice.sentOn, notice.sentTime, notice.title, notice.message).joinToString("\n").toByteArray())
        .take(12).joinToString("") { "%02x".format(it) }
