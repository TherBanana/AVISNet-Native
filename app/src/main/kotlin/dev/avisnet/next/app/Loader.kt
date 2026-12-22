package dev.avisnet.next.app

import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Lo stato di una lettura. [loaded] distingue "mai arrivato" da "arrivato, ed e' null" (es. nessun appuntamento). */
class Load<out T>(val value: T? = null, val loaded: Boolean = false, val loading: Boolean = false, val error: DataError? = null) {
    override fun toString(): String = "Load(***)"
}

/**
 * Una lettura che la UI osserva: una sola richiesta alla volta, il valore precedente resta visibile mentre si
 * aggiorna o se l'aggiornamento fallisce. Vive in [scope] (la sessione): dopo l'uscita non emette piu' nulla.
 */
class Loader<T>(
    private val scope: CoroutineScope,
    private val onError: (DataError) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val read: suspend (force: Boolean) -> DataResult<T>,
) {
    private val mutable = MutableStateFlow(Load<T>())
    val state: StateFlow<Load<T>> = mutable.asStateFlow()
    private var job: Job? = null

    /**
     * Quando la schermata compare o torna in primo piano: legge se non l'ha mai fatto o se il dato ha piu' di
     * [MAX_AGE_MILLIS] (l'app puo' restare viva per giorni). Una lettura fallita non si ripete da sola.
     */
    fun ensure() {
        val now = state.value
        val old = now.loaded && clock() - readAt !in 0..MAX_AGE_MILLIS
        if (now.error == null && (!now.loaded || old)) refresh()
    }

    /** I dati sul server sono cambiati: se una lettura e' gia' in corso puo' essere vecchia, e se ne fa un'altra dopo. */
    fun reread() {
        if (job?.isActive == true) again = true else refresh()
    }

    /** Un gesto dell'utente ("Riprova", trascina per aggiornare). */
    fun refresh() {
        if (job?.isActive == true) return
        mutable.update { Load(it.value, it.loaded, loading = true) }
        job = scope.launch {
            var result = read(state.value.loaded || attempted)
            while (again) {
                again = false
                result = read(true)
            }
            when (result) {
                is DataResult.Success -> {
                    readAt = clock()
                    mutable.value = Load(result.value, loaded = true)
                }
                is DataResult.Failure -> {
                    mutable.update { Load(it.value, it.loaded, error = result.error) }
                    onError(result.error)
                }
            }
            attempted = true
        }
    }

    private var again = false
    private var attempted = false
    private var readAt = 0L
}

internal const val MAX_AGE_MILLIS = 15 * 60 * 1000L
