package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

class ExamsApiTest {
    private val service = "DonatoreEsameWS"
    private val listMethod = "GetElencoEsamiPerDonatore"
    private val lastMethod = "GetElencoRefertiPerEsami"
    private val detail =
        """{"IDSezione":12,"Numero":88,"DataEsecuzioneXCG":"20260624","DescrizionePuntoPrelievo":"Centro Trasfusionale"}"""

    @Test
    fun list_sends_the_documented_arguments_and_reads_both_spellings() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(
            service,
            listMethod,
            """{"ListaEsami":[{"IdSezione":12,"Numero":88,"DataEsecuzioneXCG":"20260624","DisplayDescrizionePuntoPrelievo":"Centro"},
               {"IDSezione":"12","Numero":"89","DataEsecuzioneXCG":"00000000"},{}]}""",
        )
        assertEquals(
            listOf(
                Exam(RecordKey(12, 88), LocalDate.of(2026, 6, 24), "Centro"),
                Exam(RecordKey(12, 89), null, null),
                Exam(null, null, null),
            ),
            ExamsApi(env.client).list(env.credentials),
        )
        val sent = env.sentCustom(service, listMethod)
        val expected = Json.parseToJsonElement(
            """{"MaxRows":0,"OrderByExpression":"IDSezione ASC","StartPage":0,"StartRow":null,"IDSezioneDonatore":12,
               "NumeroDonatore":3456,"HasEsito":true,"TipologiaEsame":0,"SoloUltimo":0}""",
        ) as kotlinx.serialization.json.JsonObject
        for ((key, value) in expected) assertEquals(value, sent[key], key)
    }

    @Test
    fun no_exams_is_an_empty_list_and_a_wrong_shape_is_malformed() = runTest {
        for (extra in listOf("{}", """{"ListaEsami":null}""", """{"ListaEsami":[]}""")) {
            val env = ApiTestEnv()
            env.enqueueCustom(service, listMethod, extra)
            assertEquals(emptyList(), ExamsApi(env.client).list(env.credentials), extra)
        }
        val env = ApiTestEnv()
        env.enqueueCustom(service, listMethod, """{"ListaEsami":7}""")
        val error = assertFailsWith<ProtocolException> { ExamsApi(env.client).list(env.credentials) }
        assertIs<ProtocolError.Malformed>(error.error)
    }

    @Test
    fun the_last_exam_is_asked_without_a_key_and_read_as_an_object_or_as_an_array() = runTest {
        for (extra in listOf("""{"RefertiEsame":$detail}""", """{"RefertiEsame":[$detail]}""")) {
            val env = ApiTestEnv()
            env.enqueueCustom(service, lastMethod, extra)
            assertEquals(Exam(RecordKey(12, 88), LocalDate.of(2026, 6, 24), "Centro Trasfusionale"), ExamsApi(env.client).last(env.credentials))
            val sent = env.sentCustom(service, lastMethod)
            assertEquals(JsonNull, sent["IDSezione"])
            assertEquals(JsonNull, sent["Numero"])
            assertEquals(JsonPrimitive(1), sent["SoloUltimo"])
        }
    }

    @Test
    fun the_last_exam_may_be_missing() = runTest {
        for (extra in listOf("{}", """{"RefertiEsame":null}""", """{"RefertiEsame":[]}""")) {
            val env = ApiTestEnv()
            env.enqueueCustom(service, lastMethod, extra)
            assertNull(ExamsApi(env.client).last(env.credentials), extra)
        }
    }
}
