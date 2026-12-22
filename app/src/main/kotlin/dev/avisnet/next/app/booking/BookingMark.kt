package dev.avisnet.next.app.booking

import dev.avisnet.next.protocol.BookingKind
import java.io.File
import java.io.IOException

/**
 * "E' partita una prenotazione e non se ne conosce l'esito." Si alza PRIMA dell'invio e si abbassa solo quando l'esito e'
 * noto e la schermata l'ha ricevuto: sopravvive cosi' alla schermata chiusa, alla sessione scaduta e al processo ucciso.
 * Il file dice solo se era una donazione o esami ([kind]): nessun dato del donatore, neanche il giorno. Resta anche dopo l'uscita: un avviso di troppo e' meglio di
 * una prenotazione doppia.
 */
class BookingMark(private val file: File) {
    @Volatile private var up: Boolean? = null

    /** Cosa si prenotava: si imposta prima di alzare il segno, e un file vuoto (versioni di prima) e' una donazione. */
    var kind: BookingKind
        get() = known ?: read().also { known = it }
        set(value) {
            known = value
        }
    @Volatile private var known: BookingKind? = null

    private fun read(): BookingKind = try {
        if (file.exists() && file.readText() == BookingKind.EXAMS.name) BookingKind.EXAMS else BookingKind.DONATION
    } catch (_: IOException) {
        BookingKind.DONATION
    }

    var raised: Boolean
        get() = up ?: file.exists().also { up = it }
        set(value) {
            up = value
            try {
                if (value) file.writeText(kind.name) else file.delete()
            } catch (_: IOException) {
                // Disco pieno: vale comunque finche' vive il processo.
            }
        }
}
