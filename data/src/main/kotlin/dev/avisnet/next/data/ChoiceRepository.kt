package dev.avisnet.next.data

import dev.avisnet.next.protocol.ChoicesApi
import dev.avisnet.next.protocol.ConvocationType
import dev.avisnet.next.protocol.Credentials
import dev.avisnet.next.protocol.ProvinceConfig
import dev.avisnet.next.protocol.ServerStateChange
import dev.avisnet.next.protocol.isFlagOn
import dev.avisnet.next.protocol.textFlag
import java.time.DayOfWeek
import kotlinx.coroutines.sync.Mutex

/** Which personal choices the province shows, and which of them the donor may change (handshake; the names are the legacy's). */
data class ChoiceRules(
    val paperReport: Boolean = false,
    val newsletter: Boolean = false,
    val meritsPrivacy: Boolean = false,
    val dataPrivacy: Boolean = false,
    val waivesMerits: Boolean = false,
    val waivesReimbursement: Boolean = false,
    val availability: Boolean = false,
    val editPaperReport: Boolean = false,
    val editWaivesMerits: Boolean = false,
    val editDays: Boolean = false,
    val editContact: Boolean = false,
) {
    /** The page of the choices has at least one row (the legacy would open an empty page). */
    val anyChoice: Boolean get() = paperReport || newsletter || meritsPrivacy || dataPrivacy || waivesMerits || waivesReimbursement
}

/**
 * Nothing when the province hides the whole "Dati utente" page (`DatiUtente` = "1"), where the legacy keeps both. Otherwise
 * `SceltePersonali` is shown unless the province says otherwise; everything else is hidden and read-only unless it says "1".
 */
internal fun ProvinceConfig.choiceRules(): ChoiceRules {
    if (isFlagOn("DatiUtente")) return ChoiceRules()
    val choices = textFlag("SceltePersonali") == null || isFlagOn("SceltePersonali")
    val availability = isFlagOn("Disponibilita")
    fun shown(name: String) = choices && isFlagOn(name)
    return ChoiceRules(
        paperReport = shown("InvioReferto"),
        newsletter = shown("PrivacyGiornalino"),
        meritsPrivacy = shown("PrivacyBenemerenze"),
        dataPrivacy = shown("PrivacyDatiPersonali"),
        waivesMerits = shown("RinunciaBenemerenze"),
        waivesReimbursement = shown("RinunciaRimborso"),
        availability = availability,
        editPaperReport = shown("InvioReferto") && isFlagOn("EditInvioReferto"),
        editWaivesMerits = shown("RinunciaBenemerenze") && isFlagOn("EditRinunciaBenemerenze"),
        editDays = availability && isFlagOn("EditDisponibilitaGiorni"),
        editContact = availability && isFlagOn("EditTipoConvocazione"),
    )
}

/**
 * The WRITES of the personal choices and of the availability; they are read with the Tesserino. Same safeguards as
 * [BookingRepository]: the opt-in `@ServerStateChange`, a switch of their own ([DataConfig.choiceWritesEnabled], off by
 * default, checked before anything else), one write at a time (`AlreadyInProgress`). What the province does not let the donor
 * change is refused here too, with `WritesDisabled` and nothing sent.
 *
 * Each call sets a whole value, so repeating it is harmless; after a failure of the network the outcome is unknown until the
 * Tesserino is read again.
 */
class ChoiceRepository internal constructor(private val access: SignedAccess, private val config: DataConfig) {
    private val writeLock = Mutex()

    /** The server replaces the WHOLE availability: [days] and [contact] must start from a Tesserino just read. */
    @ServerStateChange
    suspend fun setAvailability(days: Set<DayOfWeek>, contact: ConvocationType): DataResult<Unit> {
        if (!config.choiceWritesEnabled) return DataResult.Failure(DataError.WritesDisabled)
        return write({ it.editDays || it.editContact }) { setAvailability(it, days, contact) }
    }

    @ServerStateChange
    suspend fun setPaperReport(on: Boolean): DataResult<Unit> {
        if (!config.choiceWritesEnabled) return DataResult.Failure(DataError.WritesDisabled)
        return write({ it.editPaperReport }) { setPaperReport(it, on) }
    }

    @ServerStateChange
    suspend fun setWaivesMerits(on: Boolean): DataResult<Unit> {
        if (!config.choiceWritesEnabled) return DataResult.Failure(DataError.WritesDisabled)
        return write({ it.editWaivesMerits }) { setWaivesMerits(it, on) }
    }

    private suspend fun write(allowed: (ChoiceRules) -> Boolean, send: suspend ChoicesApi.(Credentials) -> Unit): DataResult<Unit> {
        if (!writeLock.tryLock()) return DataResult.Failure(DataError.AlreadyInProgress)
        try {
            val sent = access.run { signed ->
                allowed(signed.config.choiceRules()).also { if (it) ChoicesApi(signed.client).send(signed.credentials) }
            }
            return when (sent) {
                is DataResult.Failure -> sent
                is DataResult.Success -> if (sent.value) DataResult.Success(Unit) else DataResult.Failure(DataError.WritesDisabled)
            }
        } finally {
            writeLock.unlock()
        }
    }
}
