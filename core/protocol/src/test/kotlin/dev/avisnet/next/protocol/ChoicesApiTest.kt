package dev.avisnet.next.protocol

import java.time.DayOfWeek
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

@OptIn(ServerStateChange::class)
class ChoicesApiTest {
    private val service = "DonatoreWS"

    @Test
    fun availability_sends_the_whole_state() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, "SetDisponibilita", "{}")
        ChoicesApi(env.client).setAvailability(env.credentials, setOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY), ConvocationType.SMS)
        val sent = env.sentCustom(service, "SetDisponibilita")
        val days = mapOf("lunedi" to true, "martedi" to false, "mercoledi" to false, "giovedi" to false, "venerdi" to false, "sabato" to false, "domenica" to true)
        for ((day, on) in days) assertEquals(JsonPrimitive(on), sent[day], day)
        assertEquals(JsonPrimitive("4"), sent["tipoConvocazione"], "a string, as in the legacy")
    }

    @Test
    fun the_two_flags_are_booleans() = runTest {
        for (on in listOf(true, false)) {
            val env = ApiTestEnv()
            env.enqueueCustom(service, "SetInvioReferto", "{}")
            env.enqueueCustom(service, "SetRinunciaBenemerenze", "{}")
            ChoicesApi(env.client).setPaperReport(env.credentials, on)
            ChoicesApi(env.client).setWaivesMerits(env.credentials, on)
            assertEquals(JsonPrimitive(on), env.sentCustom(service, "SetInvioReferto")["InvioReferto"])
            assertEquals(JsonPrimitive(on), env.sentCustom(service, "SetRinunciaBenemerenze")["RinunciaBenemerenze"])
        }
    }

    @Test
    fun a_refusal_is_an_application_error_sent_once() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, "SetInvioReferto", "Non consentito")
        val error = assertFailsWith<ProtocolException> { ChoicesApi(env.client).setPaperReport(env.credentials, true) }
        assertEquals(ProtocolError.Application("Non consentito"), error.error)
        assertEquals(1, env.http.calls.size)
    }
}
