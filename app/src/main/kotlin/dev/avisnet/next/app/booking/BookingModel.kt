package dev.avisnet.next.app.booking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.avisnet.next.app.Backend
import dev.avisnet.next.app.access.blocks
import dev.avisnet.next.app.access.privacyText
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.Appointment
import dev.avisnet.next.protocol.AppointmentDirection
import dev.avisnet.next.protocol.BookingChangeDecision
import dev.avisnet.next.protocol.BookingChoice
import dev.avisnet.next.protocol.BookingConfirmation
import dev.avisnet.next.protocol.BookingDay
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.BookingStatus
import dev.avisnet.next.protocol.BookingTarget
import dev.avisnet.next.protocol.BookingWeek
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.ProvinceConfig
import dev.avisnet.next.protocol.TimeSlot
import dev.avisnet.next.protocol.isFlagOn
import dev.avisnet.next.protocol.textFlag
import dev.avisnet.next.protocol.toBookingTarget
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

internal enum class BookingStep { CHECK, MANAGE, PICK, SUMMARY, DONE, CANCEL, CANCELLED }

internal enum class Ask { TYPE, PLACE }

/** "Cosa" o "Dove": le possibilita' del server e quella scelta. */
internal class Question(val ask: Ask) {
    var options by mutableStateOf<List<BookingOption>?>(null)
    var chosen by mutableStateOf<BookingOption?>(null)
    var query by mutableStateOf("")

    /** Spostando gli esami: il reparto resta quello di prima, come nell'ufficiale. */
    var fixed = false
}

/** I testi e le regole della provincia per le prenotazioni, gia' ridotti a testo semplice. */
internal class BookingRules(config: ProvinceConfig, kind: BookingKind) {
    /** `Prenotazioni` = "1" vuol dire nascosta, malgrado il nome; gli esami vanno anche accesi. */
    val hidden = config.isFlagOn("Prenotazioni") || kind == BookingKind.EXAMS && !config.isFlagOn("AbilitaPrenotazioneEventiSanitari")
    val placeFirst = config.isFlagOn("ScambiaPrimiPassaggi")

    /** Il messaggio e' per chi dona: per gli esami l'ufficiale non lo mostra. */
    private val hasMessage = kind == BookingKind.DONATION

    /** Il messaggio va letto e spuntato anche se, ridotto a testo, non resta niente (per esempio e' solo un'immagine). */
    val mustRead = hasMessage && config.textFlag("MessaggioPreConfermaPrenotazione") != null
    val toRead = if (hasMessage) text(config, "MessaggioPreConfermaPrenotazione") else null
    val nothingFree = text(config, "SlotTemporaleNonTrovato")
    val confirmed = text(config, "ConfermaPrenotazione")
    val proposed = text(config, "ConfermaPrenotazionePropostaPrenotazione")

    private fun text(config: ProvinceConfig, name: String) = config.textFlag(name)?.let(::privacyText)?.ifEmpty { null }
}

/** Cosa dire nel riepilogo o nella scelta dopo un invio che non ha prenotato. */
internal sealed interface SendProblem {
    /** La richiesta e' partita ma non si sa se la prenotazione c'e': non si ripropone l'invio. */
    data object Unsure : SendProblem

    /** Il server ha detto di no (per esempio l'orario non e' piu' libero): si torna a scegliere. */
    class Refused(val serverText: String?) : SendProblem {
        override fun toString(): String = "Refused(***)"
    }

    data class Failed(val error: DataError) : SendProblem
}

/**
 * La prenotazione di una donazione, o degli esami dove la provincia li offre ([kind]), dalla scelta all'esito. Le letture girano in [scope] (la sessione); l'invio in
 * [longScope], perche' una prenotazione partita non va interrotta se la schermata si chiude.
 *
 * Lo stesso percorso sposta un appuntamento ([manage], poi [move]: si sceglie da capo e il server sostituisce il vecchio con
 * il nuovo nella stessa richiesta) o lo cancella ([toCancel], poi [confirmCancel]).
 *
 * Le scritture partono SOLO da [confirm] e [confirmCancel], cioe' dai pulsanti delle due schermate di conferma, e non si
 * ripetono mai da sole (vedi `BookingRepository`).
 * Finche' l'esito di un invio non e' noto ([Backend.bookingUnsure]) il wizard non riparte: prima [BookingStep.CHECK] rilegge
 * gli appuntamenti, e continua solo se lo decide il donatore ([sendAgain]).
 *
 * [onChanged] fa rileggere gli appuntamenti; [reloadRules] rilegge le regole di versione dopo un blocco.
 */
class BookingModel(
    private val backend: Backend,
    private val scope: CoroutineScope,
    private val longScope: CoroutineScope,
    private val onError: (DataError) -> Unit,
    private val onChanged: () -> Unit,
    private val reloadRules: suspend () -> Unit,
) {
    internal val canSend: Boolean get() = backend.bookingEnabled

    /** Cosa si prenota: cambia solo ricominciando da capo. */
    internal var kind by mutableStateOf(BookingKind.DONATION)
        private set
    internal var step by mutableStateOf(BookingStep.PICK)
        private set
    internal var rules by mutableStateOf<BookingRules?>(null)
        private set
    internal var questions by mutableStateOf(emptyList<Question>())
        private set

    /** La domanda a cui rispondere adesso; `null` quando si sceglie il giorno. */
    internal val question: Question? get() = questions.firstOrNull { it.chosen == null }

    private var provinceId = ""
    private var favorites by mutableStateOf(backend.favoritePlaces)

    private fun key(place: BookingOption) = if (kind == BookingKind.EXAMS) "$provinceId/esami/${place.id.text}" else "$provinceId/${place.id.text}"

    internal fun isFavorite(place: BookingOption): Boolean = key(place) in favorites

    internal fun toggleFavorite(place: BookingOption) {
        favorites = if (isFavorite(place)) favorites - key(place) else favorites + key(place)
        backend.favoritePlaces = favorites
    }

    private var months by mutableStateOf<List<BookingOption>?>(null)
    private var monthsRead by mutableStateOf(0)
    private var weeks by mutableStateOf(emptyList<BookingWeek>())
    private var weekIndex by mutableStateOf(0)

    /** La settimana chiesta: diventa [weekIndex] solo quando e' arrivata. */
    private var wanted = 0
    internal val week: BookingWeek? get() = weeks.getOrNull(weekIndex)
    internal val hasPrevious: Boolean get() = weekIndex > 0
    internal val hasNext: Boolean get() = weekIndex < weeks.lastIndex || monthsRead < (months?.size ?: 0)

    internal var days by mutableStateOf<List<BookingDay>?>(null)
        private set
    internal var day by mutableStateOf<LocalDate?>(null)
        private set
    internal var slots by mutableStateOf<List<TimeSlot>?>(null)
        private set
    internal var slot by mutableStateOf<TimeSlot?>(null)
        private set

    internal var loading by mutableStateOf(false)
        private set
    internal var error by mutableStateOf<DataError?>(null)
        private set
    internal var existing by mutableStateOf<ExistingBooking?>(null)
        private set

    /** [existing] e' la risposta a un invio: la richiesta nuova non e' stata registrata. */
    internal var existingAfterSend by mutableStateOf(false)
        private set

    /** Gli appuntamenti riletti in [BookingStep.CHECK]. */
    internal var found by mutableStateOf<List<Appointment>?>(null)
        private set

    /**
     * La spunta del riepilogo ("Ho letto", o "e' tutto giusto" se l'Avis non ha messaggi): sempre richiesta. Senza, un doppio
     * tocco su "Continua" cadrebbe sul pulsante che prenota, che sta nello stesso punto.
     */
    internal var read by mutableStateOf(false)
    internal var sending by mutableStateOf(false)
        private set
    internal var problem by mutableStateOf<SendProblem?>(null)
        private set
    internal var confirmation by mutableStateOf<BookingConfirmation?>(null)
        private set

    /** L'appuntamento da spostare o cancellare, come lo mostra l'agenda; `null` se si arriva da "Hai gia' un appuntamento". */
    internal var appointment by mutableStateOf<Appointment?>(null)
        private set

    /** Lo stesso appuntamento, come lo descrive il servizio delle prenotazioni. */
    internal var managed by mutableStateOf<ExistingBooking?>(null)
        private set
    internal var decision by mutableStateOf<BookingChangeDecision?>(null)
        private set
    private var target: BookingTarget? = null

    /** Durante uno spostamento: l'appuntamento che verra' sostituito. */
    internal var replacing by mutableStateOf<BookingTarget?>(null)
        private set
    internal val oldDate: LocalDate? get() = appointment?.date ?: managed?.date

    /** L'appuntamento dell'agenda non c'e' piu', o non e' piu' quello. */
    internal val gone: Boolean
        get() = decision == BookingChangeDecision.NotAllowed && managed == null && rules?.hidden == false

    /** Il server lo riconosce con un'altra chiave (una richiesta poi approvata): si mostra anche come lo descrive lui. */
    internal val renamed: Boolean
        get() = appointment?.toBookingTarget()?.key.let { it != null && managed?.key != null && managed?.key != it }

    /** Dove si va dopo [BookingStep.CHECK]. */
    private var goal by mutableStateOf(BookingStep.PICK)

    /** Da [BookingStep.CHECK] si prosegue con una prenotazione NUOVA, anche se l'invio incerto era uno spostamento. */
    internal val checkLeadsToNew: Boolean get() = goal == BookingStep.PICK

    private var job: Job? = null
    private var started = false
    private var announced = false

    /** Da capo: il tasto "Dona", o "Prenota esami". Non tocca un invio in corso. */
    fun start(kind: BookingKind = BookingKind.DONATION) {
        if (sending) return
        this.kind = kind
        appointment = null
        managed = null
        target = null
        begin(BookingStep.PICK)
    }

    /** Dall'agenda: sposta o cancella [chosen]. */
    fun manage(chosen: Appointment) {
        val key = chosen.toBookingTarget() ?: return
        if (sending) return
        appointment = chosen
        kind = key.kind
        managed = null
        target = key
        begin(BookingStep.MANAGE)
    }

    /** Dopo una cancellazione: un altro giorno, per la stessa cosa. */
    internal fun startAgain() = start(kind)

    /** Da "Hai gia' un appuntamento": sposta o cancella quello. */
    internal fun manageExisting() {
        val found = existing ?: return
        if (sending || !canManage(found)) return
        appointment = null
        managed = found
        target = found.target
        begin(BookingStep.MANAGE)
    }

    internal fun canManage(booking: ExistingBooking) = booking.target != null && booking.code != ExistingBookingCode.CONVOCATION

    private fun begin(next: BookingStep) {
        started = true
        goal = next
        step = if (backend.bookingUnsure) BookingStep.CHECK else next
        replacing = null
        forgetManaged()
        found = null
        error = null
        rules = null
        questions = emptyList()
        existing = null
        existingAfterSend = false
        problem = null
        confirmation = null
        read = false
        forgetCalendar()
        go()
    }

    /** Riparte da quello che era rimasto senza esito: esami o donazione. */
    fun resume() = start(if (backend.bookingUnsure) backend.bookingUnsureKind else BookingKind.DONATION)

    /** Alla comparsa della schermata: parte solo se nessuno l'ha fatto (processo ricreato). */
    internal fun ensure() {
        if (!started) resume()
    }

    /** All'ingresso, una volta per sessione: `true` se c'e' da dire che un invio di prima e' rimasto senza esito. */
    internal fun announce(): Boolean {
        if (announced) return false
        announced = true
        return backend.bookingUnsure && !sending
    }

    internal fun retry() = go()

    /** Da [BookingStep.CHECK]: gli appuntamenti sono stati riletti e il donatore vuole andare avanti. */
    internal fun sendAgain() {
        if (step != BookingStep.CHECK || found == null) return
        backend.bookingUnsure = false
        begin(goal)
    }

    /** Da [BookingStep.CHECK]: il donatore vede quello che voleva. */
    internal fun foundIt() {
        if (step == BookingStep.CHECK && found != null) backend.bookingUnsure = false
    }

    internal fun refreshAgenda() = onChanged()

    /** [asked] e' la domanda della riga toccata: un secondo tocco sull'elenco di prima non risponde alla domanda dopo. */
    internal fun choose(asked: Question, option: BookingOption) {
        if (asked !== question || option !in asked.options.orEmpty()) return
        asked.chosen = option
        asked.query = ""
        go()
    }

    /** Riapre una domanda: quello che ne dipende si dimentica. */
    internal fun change(changed: Question) {
        if (sending) return
        changed.chosen = null
        if (changed === questions.first() && !questions.last().fixed) {
            questions.last().chosen = null
            questions.last().options = null
        }
        problem = null
        forgetCalendar()
        go()
    }

    internal fun previousWeek() {
        if (hasPrevious) showWeek(weekIndex - 1)
    }

    internal fun nextWeek() {
        if (hasNext) showWeek(weekIndex + 1)
    }

    private fun showWeek(index: Int) {
        wanted = index
        days = null
        forgetDay()
        go()
    }

    internal fun pickDay(date: LocalDate) {
        if (days.orEmpty().none { it.date == date } || date == day && slots != null) return
        forgetDay()
        day = date
        problem = null
        go()
    }

    internal fun pickSlot(picked: TimeSlot) {
        if (picked !in slots.orEmpty()) return
        slot = picked
        problem = null
    }

    internal fun toSummary() {
        if (step != BookingStep.PICK || day == null || slot == null) return
        problem = null
        read = false
        step = BookingStep.SUMMARY
    }

    /** Un passo indietro; `false` se da qui si esce. */
    internal fun back(): Boolean {
        if (sending) return true
        if (step == BookingStep.SUMMARY && problem != SendProblem.Unsure) {
            step = BookingStep.PICK
            return true
        }
        if (step == BookingStep.CANCEL && problem != SendProblem.Unsure) {
            step = BookingStep.MANAGE
            problem = null
            return true
        }
        if (step != BookingStep.PICK || existing != null) return false
        val last = questions.lastOrNull { it.chosen != null && it.options.orEmpty().size > 1 }
        if (last != null) {
            change(last)
            return true
        }
        if (replacing == null) return false
        begin(BookingStep.MANAGE)
        return true
    }

    /** Lo stato letto prima non vale piu'. Da "Hai gia' un appuntamento" resta: e' la risposta del server, appena arrivata. */
    private fun forgetManaged() {
        decision = null
        if (appointment != null) managed = null
    }

    /** "Sposta": si sceglie da capo, e l'appuntamento di adesso resta finche' il server non accetta il nuovo. */
    internal fun move() {
        if (step != BookingStep.MANAGE || decision != BookingChangeDecision.Allowed || target == null) return
        replacing = target
        managed?.department?.let { department ->
            questions.firstOrNull { it.ask == Ask.TYPE }?.apply {
                options = listOf(department)
                chosen = department
                fixed = true
            }
        }
        problem = null
        step = BookingStep.PICK
        forgetManaged()
        go()
    }

    /** "Cancella": apre la conferma, non cancella niente. */
    internal fun toCancel() {
        if (step != BookingStep.MANAGE || decision != BookingChangeDecision.Allowed || target == null) return
        problem = null
        read = false
        step = BookingStep.CANCEL
        forgetManaged()
        go()
    }

    private fun forgetCalendar() {
        months = null
        monthsRead = 0
        weeks = emptyList()
        weekIndex = 0
        wanted = 0
        days = null
        forgetDay()
    }

    private fun forgetDay() {
        day = null
        slots = null
        slot = null
    }

    /** Legge quello che manca, nell'ordine; si ferma dove tocca al donatore scegliere. Una nuova scelta annulla la lettura di prima. */
    private fun go() {
        val blocked = error?.blocks == true
        job?.cancel()
        error = null
        loading = true
        job = scope.launch {
            if (blocked) reloadRules()
            when (step) {
                BookingStep.CHECK -> check()
                BookingStep.MANAGE -> readManaged()
                // La schermata puo' essere rimasta aperta per ore: prima di toccare l'appuntamento si rilegge com'e'.
                BookingStep.CANCEL -> recheck()
                else -> if (replacing == null || decision != null || recheck()) advance()
            }
            loading = false
        }
    }

    private suspend fun check() {
        // Un invio della sessione di prima puo' essere ancora in corso: gli appuntamenti letti adesso non lo direbbero.
        longScope.coroutineContext[Job]?.children?.toList()?.joinAll()
        when (val result = backend.appointments(AppointmentDirection.UPCOMING)) {
            is DataResult.Success -> found = result.value.items
            is DataResult.Failure -> fail(result.error)
        }
    }

    /** `false`, e si torna all'appuntamento, se nel frattempo non si puo' piu' cambiare (o non si riesce a saperlo). */
    private suspend fun recheck(): Boolean {
        readManaged()
        if (decision == BookingChangeDecision.Allowed) {
            if (replacing != null) replacing = target
            return true
        }
        replacing = null
        step = BookingStep.MANAGE
        return false
    }

    private suspend fun readManaged() {
        val known = rules ?: readRules() ?: return
        val asked = target ?: return
        // Come nel legacy: senza menu delle prenotazioni si toccano solo le righe che in agenda sono richieste. Conta l'agenda
        // e non [target], che dopo la prima lettura e' quello del server (la richiesta puo' essere gia' approvata).
        val isRequest = appointment?.toBookingTarget()?.isProposal ?: asked.isProposal
        if (known.hidden && !isRequest) {
            decision = BookingChangeDecision.NotAllowed
            return
        }
        val now = managed ?: when (val result = backend.existingBooking(asked)) {
            is DataResult.Failure -> return fail(result.error).let {}
            is DataResult.Success -> result.value
        }
        if (now == null || !isSame(now, asked)) {
            decision = BookingChangeDecision.NotAllowed
            onChanged()
            return
        }
        managed = now
        target = now.target ?: asked
        when (val result = backend.changeDecision(now)) {
            is DataResult.Failure -> fail(result.error)
            is DataResult.Success -> decision = result.value
        }
    }

    /** Il server puo' rispondere su un altro appuntamento: allora non si tocca, o si cancellerebbe quello che non si vede. */
    private fun isSame(now: ExistingBooking, asked: BookingTarget): Boolean {
        val shown = appointment?.date
        val told = now.date
        if (appointment == null || now.key == null || now.key == asked.key) return shown == null || told == null || shown == told
        return shown != null && shown == told
    }

    private suspend fun advance() {
        val known = rules ?: readRules() ?: return
        // Come nel legacy: una richiesta si sposta anche senza il menu delle prenotazioni.
        if (known.hidden && replacing == null) return
        for (question in questions) {
            if (question.chosen != null) continue
            val options = question.options ?: ask(options(question)) ?: return
            question.options = options
            question.chosen = options.singleOrNull() ?: return
        }
        val choice = choice() ?: return
        val allMonths = months ?: ask(backend.bookingMonths(choice, replacing))?.also { months = it } ?: return
        while (wanted > weeks.lastIndex && monthsRead < allMonths.size) {
            val more = ask(backend.bookingWeeks(choice, allMonths[monthsRead].id, replacing)) ?: return
            // Una settimana a cavallo di due mesi puo' comparire in tutti e due.
            weeks = weeks + more.filter { new -> weeks.none { it.start == new.start && it.end == new.end } }
            monthsRead++
        }
        wanted = wanted.coerceAtMost(maxOf(0, weeks.lastIndex))
        weekIndex = wanted
        val shown = week ?: return
        if (days == null) days = ask(backend.bookingDays(choice, shown, replacing)) ?: return
        val picked = day ?: return
        if (slots == null) slots = ask(backend.bookingSlots(choice, picked))?.distinctBy { it.timeText } ?: return
    }

    private suspend fun readRules(): BookingRules? {
        val province = when (val result = backend.currentProvince()) {
            is DataResult.Success -> result.value ?: return fail(DataError.NotLoggedIn)
            is DataResult.Failure -> return fail(result.error)
        }
        provinceId = province.id
        return when (val result = backend.config(province, false)) {
            is DataResult.Failure -> fail(result.error)
            is DataResult.Success -> BookingRules(result.value, kind).also {
                questions = (if (it.placeFirst) listOf(Ask.PLACE, Ask.TYPE) else listOf(Ask.TYPE, Ask.PLACE)).map(::Question)
                rules = it
            }
        }
    }

    private suspend fun options(question: Question): DataResult<BookingOutcome<List<BookingOption>>> {
        val before = questions.first().takeIf { it !== question }?.chosen?.id
        return if (question.ask == Ask.TYPE) backend.bookingTypes(before, replacing, kind) else backend.bookingPlaces(before, replacing, kind)
    }

    internal fun chosen(ask: Ask): BookingOption? = questions.firstOrNull { it.ask == ask }?.chosen

    private fun choice(): BookingChoice? {
        val type = chosen(Ask.TYPE) ?: return null
        val place = chosen(Ask.PLACE) ?: return null
        return BookingChoice(place = place.id, type = type.id, kind = kind)
    }

    /** Il valore di una lettura, o `null` dopo aver registrato l'errore o la prenotazione che esiste gia'. */
    private fun <T : Any> ask(result: DataResult<BookingOutcome<T>>): T? = when (result) {
        is DataResult.Failure -> fail(result.error)
        is DataResult.Success -> when (val outcome = result.value) {
            is BookingOutcome.Done -> outcome.value
            is BookingOutcome.AlreadyExists -> {
                existing = outcome.booking
                null
            }
        }
    }

    private fun fail(failure: DataError): Nothing? {
        error = failure
        onError(failure)
        return null
    }

    internal val mayConfirm: Boolean
        get() = canSend && !sending && problem == null && read && (step != BookingStep.CANCEL || decision == BookingChangeDecision.Allowed)

    /** Il tocco sul pulsante del riepilogo: l'UNICO punto che prenota (o sposta, con [replacing]). */
    internal fun confirm() {
        val choice = choice() ?: return
        val date = day ?: return
        val time = slot ?: return
        if (step != BookingStep.SUMMARY || !mayConfirm) return
        val old = replacing
        write({ backend.book(choice, date, time, old) }, ::sent)
    }

    /** Il tocco sul pulsante della conferma di cancellazione: l'UNICO punto che cancella. */
    internal fun confirmCancel() {
        val old = target ?: return
        if (step != BookingStep.CANCEL || !mayConfirm) return
        write({ backend.cancelBooking(old) }) {
            backend.bookingUnsure = false
            step = BookingStep.CANCELLED
            onChanged()
        }
    }

    /** Una scrittura, una volta sola. Il segno si alza prima e si abbassa solo a esito noto, ricevuto da questa sessione. */
    private fun <T> write(request: suspend () -> DataResult<T>, done: (T) -> Unit) {
        sending = true
        val asked = kind
        val attempt = longScope.async {
            backend.bookingUnsureKind = asked
            backend.bookingUnsure = true
            request()
        }
        scope.launch {
            when (val result = attempt.await()) {
                is DataResult.Success -> done(result.value)
                is DataResult.Failure -> notSent(result.error)
            }
            sending = false
        }
    }

    private fun sent(outcome: BookingOutcome<BookingConfirmation>) {
        backend.bookingUnsure = false
        when (outcome) {
            is BookingOutcome.Done -> {
                confirmation = outcome.value
                step = BookingStep.DONE
            }
            is BookingOutcome.AlreadyExists -> {
                existing = outcome.booking
                existingAfterSend = true
                step = BookingStep.PICK
            }
        }
        onChanged()
    }

    private fun notSent(failure: DataError) {
        when (failure) {
            is DataError.ServerMessage -> {
                backend.bookingUnsure = false
                problem = SendProblem.Refused(failure.text)
                if (step == BookingStep.CANCEL) {
                    step = BookingStep.MANAGE
                    forgetManaged()
                } else {
                    step = BookingStep.PICK
                    slots = null
                    slot = null
                }
                // Il rifiuto puo' dire che in agenda qualcosa e' cambiato.
                onChanged()
                go()
            }
            // Controlli PRIMA della richiesta (vedi `DataError`): non e' partito niente.
            DataError.WritesDisabled, DataError.SecureConnectionFailed, is DataError.ProvinceDisabled, is DataError.UpdateRequired,
            is DataError.ServiceOutage, is DataError.AppBlocked -> {
                backend.bookingUnsure = false
                problem = SendProblem.Failed(failure)
                onError(failure)
            }
            // Tutto il resto e' incerto: rete, risposta illeggibile, sessione cambiata, o un altro invio ancora in corso.
            else -> {
                problem = SendProblem.Unsure
                onChanged()
                onError(failure)
            }
        }
    }

    /** Il messaggio dell'Avis dopo l'invio. */
    internal val doneText: String?
        get() = confirmation?.let { it.serverMessage ?: if (it.status == BookingStatus.CONFIRMED) rules?.confirmed else rules?.proposed }
}
