package dev.avisnet.next.app.access

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.avisnet.next.app.Backend
import dev.avisnet.next.app.Loader
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.SelectedProvince
import dev.avisnet.next.data.toSelected
import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.PersonalData
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceConfig
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

internal enum class Step { CHOOSE, LOGIN, REQUEST, PRIVACY }

internal enum class FieldError {
    CONTACT_MISSING, EMAIL_INVALID, PHONE_INVALID, USE_PHONE, USE_EMAIL, PIN_MISSING,
    NAME_MISSING, SURNAME_MISSING, DATE_INVALID, CONSENT_MISSING,
}

/** Il messaggio sopra il pulsante dell'accesso o della richiesta del PIN. */
internal sealed interface Notice {
    /** Con [offersNewPin] sotto il messaggio c'e' "Richiedi un nuovo PIN". */
    val offersNewPin: Boolean get() = false

    data object PinSent : Notice

    class Rejected(val serverText: String?) : Notice {
        override fun toString(): String = "Rejected(***)"
    }

    /** Login senza risposta certa. */
    data object Unsure : Notice {
        override val offersNewPin get() = true
    }

    data object Unknown : Notice {
        override val offersNewPin get() = true
    }

    data object Cancelled : Notice {
        override val offersNewPin get() = true
    }

    /** Richiesta del PIN senza risposta certa: il messaggio puo' essere gia' partito. */
    data object PinUnsure : Notice

    data class Failed(val error: DataError) : Notice
}

/** I blocchi di versione e servizio prendono tutto lo schermo. */
internal val DataError.blocks: Boolean
    get() = this is DataError.UpdateRequired || this is DataError.ServiceOutage || this is DataError.AppBlocked

private class Requested(val province: SelectedProvince, val person: PersonalData, val contact: Contact) {
    override fun toString(): String = "Requested(***)"
}

/**
 * L'accesso: provincia, contatto, PIN. [scope] finisce con l'accesso, [longScope] vive quanto il processo (login e
 * richiesta del PIN girano li'). [expired] e' la provincia di una sessione scaduta e [reason] il suo errore.
 */
class AccessModel(
    private val backend: Backend,
    private val scope: CoroutineScope,
    private val longScope: CoroutineScope,
    val expired: SelectedProvince?,
    val reason: DataError?,
    private val onSignedIn: () -> Unit,
) {
    val provinces = Loader(scope) { force -> backend.provinces(force) }

    internal var step by mutableStateOf(if (expired == null) Step.CHOOSE else Step.LOGIN)
        private set
    internal var province by mutableStateOf(expired)
        private set

    /** Non si conosce per una sessione scaduta. */
    internal var provinceName by mutableStateOf<String?>(null)
        private set
    private var config by mutableStateOf<ProvinceConfig?>(null)
    internal val allowed: Channels get() = channels(config)
    internal val privacy: String? by derivedStateOf {
        config?.flag("provincePrivacyStatement")?.let(::privacyText)?.ifEmpty { null }
    }

    // Scelta della provincia.
    internal var query by mutableStateOf("")
    private var picked: Province? = null

    /** L'id della provincia che si sta controllando. */
    internal var picking by mutableStateOf<String?>(null)
        private set
    internal var pickFailure by mutableStateOf<Pair<String, DataError>?>(null)
        private set

    // Comuni alle due schermate.
    internal var busy by mutableStateOf(false)
        private set
    internal var notice by mutableStateOf<Notice?>(null)
        private set
    internal var block by mutableStateOf<DataError?>(null)
        private set

    // Accesso. Il PIN resta solo finche' si e' sulla schermata.
    internal var contact by mutableStateOf("")
        private set
    internal var pin by mutableStateOf("")
        private set
    internal var contactProblem by mutableStateOf<FieldError?>(null)
        private set
    internal var pinProblem by mutableStateOf<FieldError?>(null)
        private set
    internal var confirmChange by mutableStateOf(false)
        private set
    private var changeConfirmed = false

    // Richiesta del PIN.
    internal var firstName by mutableStateOf("")
        private set
    internal var lastName by mutableStateOf("")
        private set
    internal var birthDigits by mutableStateOf("")
        private set
    internal var sendTo by mutableStateOf("")
        private set
    internal var consent by mutableStateOf(false)
        private set
    internal var requestProblems by mutableStateOf(emptyMap<RequestField, FieldError>())
        private set
    private var requested: Requested? = null

    internal fun editContact(value: String) {
        contact = value
        contactProblem = null
    }

    internal fun editPin(value: String) {
        pin = value
        pinProblem = null
    }

    internal fun editFirstName(value: String) {
        firstName = value
        requestProblems -= RequestField.FIRST_NAME
    }

    internal fun editLastName(value: String) {
        lastName = value
        requestProblems -= RequestField.LAST_NAME
    }

    internal fun editBirth(value: String) {
        birthDigits = value.filter { it in '0'..'9' }.take(8)
        requestProblems -= RequestField.BIRTH
    }

    internal fun editSendTo(value: String) {
        sendTo = value
        requestProblems -= RequestField.CONTACT
    }

    internal fun editConsent(value: Boolean) {
        consent = value
        requestProblems -= RequestField.CONSENT
    }

    internal fun pick(chosen: Province) {
        if (picking != null || busy) return
        picking = chosen.id
        picked = chosen
        pickFailure = null
        scope.launch {
            when (val result = backend.select(chosen)) {
                is DataResult.Success -> enter(chosen, result.value)
                is DataResult.Failure -> pickFailed(chosen, result.error)
            }
            picking = null
        }
    }

    private fun enter(chosen: Province, chosenConfig: ProvinceConfig) {
        province = chosen.toSelected()
        provinceName = chosen.name
        config = chosenConfig
        pin = ""
        notice = null
        contactProblem = null
        pinProblem = null
        changeConfirmed = false
        step = Step.LOGIN
    }

    private fun pickFailed(chosen: Province, error: DataError) {
        if (error.blocks) block = error else pickFailure = chosen.id to error
    }

    /** "Riprova" su un blocco: ricarica il tracker e rifa' il controllo della provincia, senza cache. */
    internal fun retryBlock() {
        if (busy) return
        busy = true
        val again = picked
        // Una sessione scaduta parte da qui senza aver scelto dall'elenco.
        val target = province
        scope.launch {
            val tracker = backend.provinces(true)
            val check = when {
                tracker !is DataResult.Success -> null
                again != null -> backend.select(again)
                target != null -> backend.config(target, true)
                else -> null
            }
            val failure = (tracker as? DataResult.Failure)?.error ?: (check as? DataResult.Failure)?.error
            block = failure?.takeIf { it.blocks }
            when {
                check is DataResult.Success ->
                    if (step == Step.CHOOSE && again != null) enter(again, check.value) else config = check.value
                failure == null -> provinces.refresh()
                !failure.blocks ->
                    if (step == Step.CHOOSE && again != null) pickFailed(again, failure) else notice = Notice.Failed(failure)
            }
            busy = false
        }
    }

    /** Indietro: un passo per volta, mai mentre un'operazione potrebbe perdere il suo esito. */
    internal fun back() {
        if (busy) return
        if (block != null) {
            block = null
            toChoose()
            return
        }
        when (step) {
            Step.PRIVACY -> step = Step.REQUEST
            Step.REQUEST -> {
                notice = null
                step = Step.LOGIN
            }
            Step.LOGIN -> toChoose()
            Step.CHOOSE -> Unit
        }
    }

    private fun toChoose() {
        pin = ""
        notice = null
        confirmChange = false
        step = Step.CHOOSE
    }

    /** Dopo una sessione scaduta la configurazione manca: si legge prima, perche' il consenso vuole l'informativa. */
    internal fun openRequest() {
        val target = province ?: return
        if (busy) return
        pin = ""
        notice = null
        if (config != null) return showRequest()
        busy = true
        scope.launch {
            when (val result = backend.config(target, false)) {
                is DataResult.Success -> {
                    config = result.value
                    showRequest()
                }
                is DataResult.Failure -> if (result.error.blocks) block = result.error else notice = Notice.Failed(result.error)
            }
            busy = false
        }
    }

    private fun showRequest() {
        requestProblems = emptyMap()
        if (contact.isNotBlank()) sendTo = contact
        step = Step.REQUEST
    }

    internal fun openPrivacy() {
        if (!busy && privacy != null) step = Step.PRIVACY
    }

    internal fun dismissChange() {
        confirmChange = false
    }

    internal fun acceptChange() {
        confirmChange = false
        changeConfirmed = true
        login()
    }

    internal fun login() {
        val target = province ?: return
        if (busy) return
        contactProblem = contactError(contact, allowed)
        pinProblem = if (pin.isBlank()) FieldError.PIN_MISSING else null
        if (contactProblem != null || pinProblem != null) return
        // Entrare in un'altra Avis sostituisce la sessione salvata: si chiede prima (vedi `AuthRepository`).
        if (expired != null && target.id != expired.id && !changeConfirmed) {
            confirmChange = true
            return
        }
        busy = true
        notice = null
        val to = toContact(contact)
        // I dati della richiesta valgono solo per chi l'ha fatta: con un altro contatto e' un'altra persona.
        val person = requested?.takeIf { it.province == target && it.contact == to }?.person
        val typed = pin
        val attempt = longScope.async { backend.login(target, person, to, typed) }
        scope.launch {
            when (val result = attempt.await()) {
                is DataResult.Success -> signedIn()
                is DataResult.Failure -> loginFailed(target, result.error)
            }
        }
    }

    private fun signedIn() {
        pin = ""
        onSignedIn() // busy resta vero: niente secondo tocco mentre la schermata se ne va.
    }

    private suspend fun loginFailed(target: SelectedProvince, error: DataError) {
        when (error) {
            is DataError.LoginRejected -> {
                pin = ""
                notice = Notice.Rejected(error.serverMessage)
            }
            DataError.Offline, DataError.Timeout, is DataError.ServerUnavailable -> notice = Notice.Unsure
            is DataError.Unknown -> {
                // Il server puo' aver accettato il PIN e la sessione essere salvata: si rilegge prima di dire altro.
                val saved = (backend.currentProvince() as? DataResult.Success)?.value
                if (expired == null && saved == target) return signedIn()
                pin = ""
                notice = Notice.Unknown
            }
            DataError.NotLoggedIn -> {
                pin = ""
                notice = Notice.Cancelled
            }
            DataError.AlreadyInProgress -> Unit
            else -> if (error.blocks) block = error else notice = Notice.Failed(error)
        }
        busy = false
    }

    internal fun requestPin() {
        val target = province ?: return
        if (busy) return
        val born = birthDate(birthDigits, LocalDate.now(ZoneId.of("Europe/Rome")))
        requestProblems = buildMap {
            if (firstName.isBlank()) put(RequestField.FIRST_NAME, FieldError.NAME_MISSING)
            if (lastName.isBlank()) put(RequestField.LAST_NAME, FieldError.SURNAME_MISSING)
            if (born == null) put(RequestField.BIRTH, FieldError.DATE_INVALID)
            contactError(sendTo, allowed)?.let { put(RequestField.CONTACT, it) }
            if (!consent) put(RequestField.CONSENT, FieldError.CONSENT_MISSING)
        }
        if (born == null || requestProblems.isNotEmpty()) return
        busy = true
        notice = null
        val person = PersonalData(firstName.trim(), lastName.trim(), born)
        val written = sendTo
        val to = toContact(written)
        val attempt = longScope.async { backend.requestPin(target, person, to) }
        scope.launch {
            when (val result = attempt.await()) {
                is DataResult.Success -> {
                    requested = Requested(target, person, to)
                    editContact(written)
                    pin = ""
                    notice = Notice.PinSent
                    step = Step.LOGIN
                }
                is DataResult.Failure -> requestFailed(result.error)
            }
            busy = false
        }
    }

    private fun requestFailed(error: DataError) {
        when (error) {
            DataError.Offline, DataError.Timeout, is DataError.ServerUnavailable, is DataError.Unknown -> notice = Notice.PinUnsure
            DataError.AlreadyInProgress -> Unit
            else -> if (error.blocks) block = error else notice = Notice.Failed(error)
        }
    }
}

/** I campi della richiesta del PIN, nell'ordine in cui compaiono. */
internal enum class RequestField { FIRST_NAME, LAST_NAME, BIRTH, CONTACT, CONSENT }
