package dev.avisnet.next.app

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.avisnet.next.app.access.AccessModel
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.SelectedProvince
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** Dove si trova l'app: avvio, accesso o dentro. */
sealed interface Root {
    data object Starting : Root
    class SignedOut(val access: AccessModel) : Root
    class SignedIn(val donor: DonorModel) : Root
}

/** Esito dell'uscita mostrato nel profilo. */
enum class LogoutState { IDLE, RUNNING, FAILED }

/**
 * Lo stato radice. [longScope] vive quanto il processo: login e uscita girano li', perche' un login gia' accettato dal
 * server non va perso se la schermata si chiude (vedi `AuthRepository`).
 *
 * Il blocco dell'app: chi e' gia' entrato deve sbloccarla a ogni avvio e quando torna dopo [LOCK_AFTER_MILLIS]. Non appena
 * inserito il PIN: chi l'ha scritto e' li'.
 */
class AppModel(
    private val backend: Backend,
    private val longScope: CoroutineScope,
    /** Se il telefono ha un blocco schermo: senza, l'app non si puo' bloccare. */
    private val phoneSecure: () -> Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
    private val mutableRoot = MutableStateFlow<Root>(Root.Starting)
    val root: StateFlow<Root> = mutableRoot.asStateFlow()
    private val mutableLogout = MutableStateFlow(LogoutState.IDLE)
    val logoutState: StateFlow<LogoutState> = mutableLogout.asStateFlow()
    private var stage: CoroutineScope? = null

    /** Toccata la notifica di un avviso: si apre "Avvisi", appena si e' dentro. */
    var openNotices by mutableStateOf(false)

    /** Al posto delle schermate del donatore c'e' `LockScreen`. Senza un donatore dentro non conta. */
    var locked by mutableStateOf(false)
        private set
    private var leftAt: Long? = null

    val updates get() = backend.updates

    /** Non in [longScope]: l'avvio ne aspetta i lavori, e GitHub non deve rallentarlo. */
    fun checkForUpdates() {
        viewModelScope.launch { updates.checkIfDue() }
    }

    /** L'app non si vede piu' (non per una rotazione). */
    fun left() {
        leftAt = clock()
    }

    fun returned() {
        val since = leftAt ?: return
        leftAt = null
        if (clock() - since >= LOCK_AFTER_MILLIS) lock()
    }

    /** Azzera anche l'assenza: prima di Android 12 la conferma arriva prima di [returned], che richiuderebbe subito. */
    fun unlocked() {
        locked = false
        leftAt = null
        if (mutableRoot.value == Root.Starting) unlockedEarly = true
    }

    /** L'app e' stata ricreata dietro la conferma di sistema: la risposta arriva prima di sapere chi e' entrato. */
    private var unlockedEarly = false

    private fun lock() {
        unlockedEarly = false
        if (phoneSecure()) locked = true
    }

    init {
        viewModelScope.launch {
            // Un accesso o un'uscita di una schermata gia' chiusa puo' essere ancora in corso: se ne aspetta l'esito, altrimenti
            // si mostrerebbe l'accesso a chi sta entrando (e il PIN partirebbe due volte).
            longScope.coroutineContext[Job]?.children?.toList()?.joinAll()
            when (val session = backend.currentProvince()) {
                is DataResult.Success -> if (session.value == null) {
                    signedOut()
                } else {
                    val early = unlockedEarly
                    signedIn()
                    if (!early) lock()
                }
                is DataResult.Failure -> signedOut()
            }
        }
    }

    fun logout() {
        if (mutableLogout.value == LogoutState.RUNNING) return
        mutableLogout.value = LogoutState.RUNNING
        val job = longScope.launch {
            logoutResult = backend.logout()
            if (logoutResult is DataResult.Success) backend.alerts.turnOff()
        }
        viewModelScope.launch {
            job.join()
            if (logoutResult is DataResult.Success) {
                mutableLogout.value = LogoutState.IDLE
                signedOut()
            } else {
                // Le credenziali potrebbero essere ancora su disco: si resta qui e si offre di riprovare.
                mutableLogout.value = LogoutState.FAILED
            }
        }
    }

    private var logoutResult: DataResult<Unit>? = null

    private fun signedIn() {
        mutableLogout.value = LogoutState.IDLE
        locked = false
        val scope = newStage()
        mutableRoot.value = Root.SignedIn(DonorModel(backend, scope, ::onReadError, longScope))
    }

    private fun signedOut(expired: SelectedProvince? = null, error: DataError? = null) {
        mutableRoot.value = Root.SignedOut(AccessModel(backend, newStage(), longScope, expired, error, ::signedIn))
    }

    /** La sessione scaduta porta al PIN della stessa Avis; tutti gli altri errori restano nella schermata che li ha avuti. */
    private fun onReadError(error: DataError) {
        // Dopo un'uscita fallita la memoria e' vuota ma i dati possono essere su disco: si resta dentro, con "Riprova".
        if (mutableRoot.value !is Root.SignedIn || mutableLogout.value != LogoutState.IDLE) return
        when (error) {
            is DataError.SessionExpired -> viewModelScope.launch {
                val province = (backend.currentProvince() as? DataResult.Success)?.value
                if (mutableRoot.value is Root.SignedIn && mutableLogout.value == LogoutState.IDLE) signedOut(province, error)
            }
            DataError.NotLoggedIn -> signedOut()
            else -> Unit
        }
    }

    private fun newStage(): CoroutineScope {
        stage?.cancel()
        val parent = viewModelScope.coroutineContext
        return CoroutineScope(parent + SupervisorJob(parent.job)).also { stage = it }
    }
}

/** Il tempo di scegliere un file, guardare il calendario o rispondere a un messaggio senza dover sbloccare di nuovo. */
internal const val LOCK_AFTER_MILLIS = 30_000L
