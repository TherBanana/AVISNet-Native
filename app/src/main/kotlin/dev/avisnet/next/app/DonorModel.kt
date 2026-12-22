package dev.avisnet.next.app

import dev.avisnet.next.app.access.blocks
import dev.avisnet.next.app.booking.BookingModel
import dev.avisnet.next.app.choices.ChoicesModel
import dev.avisnet.next.app.forms.FormsModel
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.AppointmentDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * I dati del donatore entrato. Esiste solo durante una sessione: all'uscita [AppModel] ne annulla lo [scope] e lo lascia
 * andare, cosi' i dati di un account non possono comparire a quello dopo.
 */
class DonorModel(
    private val backend: Backend,
    private val scope: CoroutineScope,
    private val onError: (DataError) -> Unit,
    longScope: CoroutineScope,
) {
    val card = loader { backend.card() }
    val next = loader { backend.nextAppointment() }
    val upcoming = loader { backend.appointments(AppointmentDirection.UPCOMING) }
    val past = loader { backend.appointments(AppointmentDirection.PAST) }
    val donations = loader { backend.donations() }
    val notices = loader { backend.notices() }
    val menu = loader { backend.menu() }
    val suspensions = loader { backend.suspensions() }
    val merits = loader { backend.merits() }
    val section = loader { backend.section() }
    val exams = loader { backend.exams() }
    val alerts = backend.alerts.also { it.resume() }
    val booking = BookingModel(
        backend,
        scope,
        longScope,
        onError,
        onChanged = {
            next.reread()
            upcoming.reread()
        },
        ::reloadRules,
    )

    val choices = ChoicesModel(backend, scope, longScope, card, onError)

    val forms = FormsModel(backend, scope, onError, loader { backend.formCategories() }) { loader { backend.formDocuments(it) } }

    /** Il blocco viene dalla cache delle regole di versione: "Riprova" le rilegge prima, o per un'ora non cambierebbe niente. */
    private fun <T> loader(read: suspend () -> DataResult<T>): Loader<T> {
        var blocked = false
        return Loader(scope, onError) {
            if (blocked) reloadRules()
            read().also { blocked = it is DataResult.Failure && it.error.blocks }
        }
    }

    private suspend fun reloadRules() {
        val province = (backend.currentProvince() as? DataResult.Success)?.value ?: return
        backend.provinces(true)
        backend.config(province, true)
    }
}
