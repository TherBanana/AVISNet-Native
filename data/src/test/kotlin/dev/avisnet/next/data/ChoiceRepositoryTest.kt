package dev.avisnet.next.data

import dev.avisnet.next.protocol.ConvocationType
import dev.avisnet.next.protocol.ServerStateChange
import dev.avisnet.next.protocol.TransportException
import java.time.DayOfWeek
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonPrimitive

@OptIn(ServerStateChange::class)
class ChoiceRepositoryTest {
    private val all = mapOf(
        "InvioReferto" to "1", "PrivacyGiornalino" to "1", "PrivacyBenemerenze" to "1", "PrivacyDatiPersonali" to "1",
        "RinunciaBenemerenze" to "1", "RinunciaRimborso" to "1", "Disponibilita" to "1", "EditInvioReferto" to "1",
        "EditRinunciaBenemerenze" to "1", "EditDisponibilitaGiorni" to "1", "EditTipoConvocazione" to "1",
    )

    private suspend fun rules(flags: Map<String, String>): ChoiceRules {
        val read = ReadEnv()
        read.warmUp(handshakeReply(flags = flags))
        return (MembershipRepository(read.access, fixedClock(java.time.LocalDate.of(2026, 12, 22))).menu() as DataResult.Success).value.choices
    }

    private suspend fun env(flags: Map<String, String> = all) = WriteEnv(choices = true).also { it.read.warmUp(handshakeReply(flags = flags)) }

    @Test
    fun the_rules_follow_the_province() = guarded {
        assertEquals(ChoiceRules(), rules(emptyMap()))
        assertEquals(false, rules(emptyMap()).anyChoice)
        assertEquals(ChoiceRules(true, true, true, true, true, true, true, true, true, true, true), rules(all))
        assertEquals(ChoiceRules(availability = true, editDays = true, editContact = true), rules(all + ("SceltePersonali" to "0")))
        assertEquals(ChoiceRules(), rules(all + ("DatiUtente" to "1")))
        // Quello che non si vede non si cambia.
        assertEquals(ChoiceRules(), rules(mapOf("EditInvioReferto" to "1", "EditDisponibilitaGiorni" to "1")))
    }

    @Test
    fun each_write_sends_one_request() = guarded {
        val env = env()
        for (method in listOf("SetDisponibilita", "SetInvioReferto", "SetRinunciaBenemerenze")) env.http.enqueue(env.choiceUrl(method), customOk())

        assertEquals(DataResult.Success(Unit), env.choices.setAvailability(setOf(DayOfWeek.FRIDAY), ConvocationType.EMAIL))
        assertEquals(DataResult.Success(Unit), env.choices.setPaperReport(true))
        assertEquals(DataResult.Success(Unit), env.choices.setWaivesMerits(false))

        assertEquals(3, env.writeRequests.size)
        val sent = sentFields(env.writeRequests[0])
        assertEquals(JsonPrimitive(true), sent["venerdi"])
        assertEquals(JsonPrimitive(false), sent["lunedi"])
        assertEquals(JsonPrimitive("1"), sent["tipoConvocazione"])
        assertEquals(JsonPrimitive(true), sentFields(env.writeRequests[1])["InvioReferto"])
        assertEquals(JsonPrimitive(false), sentFields(env.writeRequests[2])["RinunciaBenemerenze"])
    }

    @Test
    fun what_the_province_does_not_let_change_is_not_sent() = guarded {
        val env = env(all.filterKeys { !it.startsWith("Edit") })
        for (result in listOf(env.choices.setAvailability(emptySet(), ConvocationType.SMS), env.choices.setPaperReport(true), env.choices.setWaivesMerits(true))) {
            assertEquals(DataResult.Failure(DataError.WritesDisabled), result)
        }
        assertEquals(0, env.writeRequests.size)
    }

    @Test
    fun a_failure_is_sent_once_and_frees_the_lock() = guarded {
        val env = env()
        val url = env.choiceUrl("SetInvioReferto")
        env.http.enqueueFailure(url, TransportException(null, "x"))
        env.http.enqueue(url, customOk())
        assertEquals(true, env.choices.setPaperReport(true) is DataResult.Failure)
        assertEquals(1, env.writeRequests.size)
        assertEquals(DataResult.Success(Unit), env.choices.setPaperReport(true))
    }
}
