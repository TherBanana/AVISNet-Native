package dev.avisnet.next.data

import dev.avisnet.next.protocol.Merit
import dev.avisnet.next.protocol.MeritsApi
import dev.avisnet.next.protocol.Section
import dev.avisnet.next.protocol.SectionApi
import dev.avisnet.next.protocol.Suspension
import dev.avisnet.next.protocol.SuspensionStatus
import dev.avisnet.next.protocol.SuspensionsApi
import dev.avisnet.next.protocol.isFlagOn
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** Which optional pages the province shows in its app (handshake, "1" hides one). */
data class ProvinceMenu(val exams: Boolean, val suspensions: Boolean, val merits: Boolean, val section: Boolean, val choices: ChoiceRules = ChoiceRules(), val forms: Boolean = true, val examBooking: Boolean = false)

/**
 * Suspensions, merits and section of the donor. Reading only, no cache. The constructor is `internal` (see [DonorRepository]).
 *
 * With `provinceHideEntityArchive` only one suspension and one merit are returned, like the official app.
 */
class MembershipRepository internal constructor(private val access: SignedAccess, private val clock: Clock) {
    /** No signed request: only the handshake. */
    suspend fun menu(): DataResult<ProvinceMenu> = access.run { signed ->
        fun shown(name: String) = !signed.config.isFlagOn(name)
        ProvinceMenu(shown("EsitiEsami"), shown("Sospensioni"), shown("Benemerenze"), shown("Sezione"), signed.config.choiceRules(), shown("Modulistica"), shown("Prenotazioni") && signed.config.isFlagOn("AbilitaPrenotazioneEventiSanitari"))
    }

    /** Active first, then planned, then ended (the most recent first). The description only if the province shows it. */
    suspend fun suspensions(): DataResult<List<Suspension>> = access.run { signed ->
        val described = signed.config.isFlagOn("MostraDescrizioneSospensione")
        SuspensionsApi(signed.client).list(signed.credentials, MAX_PAGE_ROWS)
            .map { if (described) it else it.copy(description = null) }
            .inOrder(LocalDate.now(clock.withZone(ZoneId.of("Europe/Rome"))))
            .take(if (signed.config.isFlagOn("provinceHideEntityArchive")) 1 else MAX_PAGE_ROWS)
    }

    /** The most recent first. `collected` is `null` if the province does not show it, otherwise as the legacy: not `true` is "to collect". */
    suspend fun merits(): DataResult<List<Merit>> = access.run { signed ->
        val api = MeritsApi(signed.client)
        val found = if (signed.config.isFlagOn("provinceHideEntityArchive")) {
            listOfNotNull(api.latest(signed.credentials))
        } else {
            api.list(signed.credentials, MAX_PAGE_ROWS)
        }
        val collectable = signed.config.isFlagOn("RitiroBenemerenzaVisibile")
        found.map { it.copy(collected = if (collectable) it.collected == true else null) }
    }

    /** `Success(null)` when the server knows no section for the donor. */
    suspend fun section(): DataResult<Section?> = access.run { signed -> SectionApi(signed.client).mine(signed.credentials) }
}

private fun List<Suspension>.inOrder(today: LocalDate): List<Suspension> {
    val byStatus = groupBy { it.status(today) }
    fun of(vararg statuses: SuspensionStatus) = statuses.flatMap { byStatus[it].orEmpty() }
    return of(SuspensionStatus.ACTIVE, SuspensionStatus.ACTIVE_OVERDUE).sortedWith(compareByDescending(nullsLast()) { it.end }) +
        of(SuspensionStatus.PLANNED).sortedBy { it.start } +
        of(SuspensionStatus.ENDED).sortedByDescending { it.end }
}
