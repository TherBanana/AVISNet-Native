package dev.avisnet.next.app.choices

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.avisnet.next.app.Backend
import dev.avisnet.next.app.Loader
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.Tesserino
import dev.avisnet.next.protocol.ConvocationType
import dev.avisnet.next.protocol.DonorProfile
import java.time.DayOfWeek
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Una modifica da confermare. */
internal sealed interface Change {
    /** Il profilo riletto la contiene. */
    fun isIn(profile: DonorProfile): Boolean

    class Availability(val days: Set<DayOfWeek>, val contact: ConvocationType) : Change {
        override fun isIn(profile: DonorProfile) = profile.availability.days == days && profile.availability.convocationType == contact
    }

    class PaperReport(val on: Boolean) : Change {
        override fun isIn(profile: DonorProfile) = profile.choices.sendReport == on
    }

    class WaiveMerits(val on: Boolean) : Change {
        override fun isIn(profile: DonorProfile) = profile.choices.waivesMerits == on
    }
}

internal sealed interface Outcome {
    /** Riletta dal server. */
    data object Saved : Outcome

    /** Il server ha detto di si', ma non si riesce a rileggerla. */
    data object Sent : Outcome

    /** Riletto il profilo, la modifica non c'e'. */
    data object NotSaved : Outcome

    /** Nessuna risposta e nessuna rilettura. */
    data object Unknown : Outcome

    /** La risposta e' un rifiuto o un guasto del server, e riletto il profilo la modifica non c'e'. */
    class Refused(val text: String?) : Outcome

    /** Non inviata: la provincia o questa build non la permettono. */
    data object NotAllowed : Outcome
}

/**
 * Le modifiche a scelte personali e disponibilita'. Partono SOLO da [sendChange], cioe' dal pulsante della conferma, e mai
 * due volte da sole. Dopo ogni invio si rilegge il profilo ([card]): e' quello a dire com'e' andata, anche dopo un guasto di
 * rete. L'invio gira in [longScope]: partito, non si interrompe se la schermata si chiude.
 */
class ChoicesModel(
    private val backend: Backend,
    private val scope: CoroutineScope,
    private val longScope: CoroutineScope,
    private val card: Loader<Tesserino?>,
    private val onError: (DataError) -> Unit,
) {
    internal val enabled: Boolean get() = backend.choicesEnabled

    /** Solo i giorni toccati e non ancora salvati: gli altri restano quelli dell'ultima lettura. */
    private var days by mutableStateOf(emptyMap<DayOfWeek, Boolean>())

    /** Il contatto scelto e non ancora salvato. */
    internal var contact by mutableStateOf<ConvocationType?>(null)
        private set

    internal fun daysOver(saved: Set<DayOfWeek>): Set<DayOfWeek> = DayOfWeek.entries.filter { days[it] ?: (it in saved) }.toSet()

    internal fun setDay(day: DayOfWeek, on: Boolean) {
        outcome = null
        days = days + (day to on)
    }

    internal fun choose(type: ConvocationType) {
        outcome = null
        contact = type
    }

    private fun forget() {
        days = emptyMap()
        contact = null
    }

    internal var asking by mutableStateOf<Change?>(null)
        private set
    internal var sending by mutableStateOf(false)
        private set
    private var sent: Change? = null
    private var outcome by mutableStateOf<Outcome?>(null)

    /** L'esito, solo per la pagina ([availability] o scelte) da cui e' partita la modifica: puo' arrivare quando si e' gia' altrove. */
    internal fun outcomeFor(availability: Boolean): Outcome? = outcome.takeIf { (sent is Change.Availability) == availability }

    /** Il profilo e' stato riletto dopo un esito incerto: ora si sa. */
    internal fun settle(profile: DonorProfile) {
        val change = sent ?: return
        if (sending || (outcome != Outcome.Unknown && outcome != Outcome.Sent)) return
        outcome = if (change.isIn(profile)) Outcome.Saved else Outcome.NotSaved
        if (outcome == Outcome.Saved) forget()
    }

    internal fun ask(change: Change) {
        if (sending) return
        outcome = null
        asking = change
    }

    internal fun dismiss() {
        asking = null
    }

    /** Si esce dalla pagina: quello che non e' stato salvato si lascia perdere. */
    internal fun leave() {
        asking = null
        outcome = null
        forget()
    }

    internal fun sendChange() {
        val change = asking ?: return
        asking = null
        if (sending) return
        sending = true
        sent = change
        val attempt = longScope.async {
            when (change) {
                is Change.Availability -> backend.setAvailability(change.days, change.contact)
                is Change.PaperReport -> backend.setPaperReport(change.on)
                is Change.WaiveMerits -> backend.setWaivesMerits(change.on)
            }
        }
        scope.launch {
            outcome = outcomeOf(change, attempt.await())
            if (outcome == Outcome.Saved) forget()
            sending = false
        }
    }

    private suspend fun outcomeOf(change: Change, result: DataResult<Unit>): Outcome? {
        val error = (result as? DataResult.Failure)?.error
        when (error) {
            is DataError.SessionExpired, DataError.NotLoggedIn -> {
                onError(error)
                return Outcome.Unknown
            }
            DataError.WritesDisabled -> return Outcome.NotAllowed
            else -> Unit
        }
        card.reread()
        val read = card.state.first { !it.loading }
        val profile = read.value?.profile.takeIf { read.error == null }
        return when {
            profile != null -> when {
                change.isIn(profile) -> Outcome.Saved
                error is DataError.ServerMessage -> Outcome.Refused(error.text)
                else -> Outcome.NotSaved
            }
            error == null -> Outcome.Sent
            else -> Outcome.Unknown
        }
    }
}
