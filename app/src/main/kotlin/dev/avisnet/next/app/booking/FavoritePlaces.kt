package dev.avisnet.next.app.booking

import java.io.File
import java.io.IOException

/**
 * Le sedi preferite di questo telefono: una riga per sede, `provincia/id`. Nessun nome e nessun dato del donatore; restano
 * anche dopo l'uscita. Un file illeggibile vale come nessuna preferita.
 */
class FavoritePlaces(private val file: File) {
    @Volatile private var known: Set<String>? = null

    var keys: Set<String>
        get() = known ?: read().also { known = it }
        set(value) {
            known = value
            try {
                val next = File(file.path + ".tmp")
                next.writeText(value.joinToString("\n"))
                next.renameTo(file)
            } catch (_: IOException) {
                // Disco pieno: valgono comunque finche' vive il processo.
            }
        }

    private fun read(): Set<String> = try {
        file.readLines().filterTo(LinkedHashSet()) { it.isNotBlank() }
    } catch (_: IOException) {
        emptySet()
    }
}
