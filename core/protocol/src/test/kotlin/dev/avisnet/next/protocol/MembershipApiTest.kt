package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class MembershipApiTest {
    private val today = LocalDate.of(2026, 12, 22)

    private fun day(offset: Long?) = offset?.let(today::plusDays)

    @Test
    fun the_status_is_the_one_of_the_legacy() {
        fun status(start: Long?, end: Long?, expected: Long? = null) = Suspension(null, day(start), day(end), day(expected), null).status(today)
        assertEquals(SuspensionStatus.ACTIVE, status(-10, null))
        assertEquals(SuspensionStatus.ACTIVE, status(-10, 5))
        assertEquals(SuspensionStatus.ACTIVE, status(-10, 0), "the last day counts")
        assertEquals(SuspensionStatus.ACTIVE, status(0, null), "the first day counts")
        assertEquals(SuspensionStatus.ACTIVE, status(-10, null, expected = 0))
        assertEquals(SuspensionStatus.ACTIVE_OVERDUE, status(-10, null, expected = -1), "the expected end does not end it")
        assertEquals(SuspensionStatus.ENDED, status(-10, -1))
        assertEquals(SuspensionStatus.ENDED, status(-10, -1, expected = 5))
        assertEquals(SuspensionStatus.PLANNED, status(1, null))
        assertEquals(SuspensionStatus.PLANNED, status(1, 9))
        assertEquals(SuspensionStatus.ACTIVE, status(null, null))
        assertEquals(SuspensionStatus.ENDED, status(null, -1))
    }

    @Test
    fun suspensions() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity(
            "DonatoreSospensione",
            "GetEntities",
            """[{"IDSezione":12,"Numero":5,"DataInizioXCG":"20261201","DataFineXCG":"00000000","DataFinePrevistaXCG":"20270115","DescrizioneSospensione":"Prova"},{}]""",
        )
        val found = SuspensionsApi(env.client).list(env.credentials, 100)
        assertEquals(
            listOf(Suspension(RecordKey(12, 5), LocalDate.of(2026, 12, 1), null, LocalDate.of(2027, 1, 15), "Prova"), Suspension(null, null, null, null, null)),
            found,
        )
        assertEquals("Suspension(***)", found[0].toString())
        assertEquals(
            Json.parseToJsonElement("""{"MaxRows":100,"OrderByExpression":"DataInizio DESC","StartPage":0,"StartRow":null,"IDSezioneDonatore":12,"NumeroDonatore":3456}"""),
            env.sentEntity("DonatoreSospensione", "GetEntities")["Argument"],
        )
    }

    @Test
    fun merits() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("DonatoreBenemerenza", "GetEntities", """[{"IDSezione":12,"Numero":3,"DataXCG":"20260614","DescrizioneBenemerenza":"RAME","Ritirata":true}]""")
        env.enqueueEntity("DonatoreBenemerenza", "GetEntities", "[]")
        val api = MeritsApi(env.client)
        val found = api.list(env.credentials, 100)
        assertEquals(listOf(Merit(RecordKey(12, 3), LocalDate.of(2026, 6, 14), "RAME", true)), found)
        assertEquals("[Merit(***)]", found.toString())
        assertNull(api.latest(env.credentials))
        assertEquals(
            Json.parseToJsonElement("""{"MaxRows":100,"OrderByExpression":"Data DESC","StartPage":0,"StartRow":null,"IDSezioneDonatore":12,"NumeroDonatore":3456,"SoloUltimo":0}"""),
            env.sentEntity("DonatoreBenemerenza", "GetEntities", 0)["Argument"],
        )
        assertEquals(
            Json.parseToJsonElement(
                """{"MaxRows":1,"OrderByExpression":"IDSezione ASC","StartPage":0,"StartRow":null,"IDSezioneDonatore":12,"NumeroDonatore":3456,"IDSezione":null,"Numero":null,"SoloUltimo":1}""",
            ),
            env.sentEntity("DonatoreBenemerenza", "GetEntities", 1)["Argument"],
        )
    }

    @Test
    fun section() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity(
            "Sezione",
            "GetEntities",
            """[{"Descrizione":"AVIS DI PROVA","CodiceNazionale":"0001","Indirizzo":"Via Prova 1","DescrizioneComune":"PROVA","Cap":"00100",
               "EMail":"prova@example.test","Telefono":"555 0100","Cellulare":"","Fax":null}]""",
        )
        env.enqueueEntity("Sezione", "GetEntities", "null")
        val api = SectionApi(env.client)
        val found = api.mine(env.credentials)
        assertEquals(Section("AVIS DI PROVA", "0001", "Via Prova 1", "PROVA", "00100", "prova@example.test", "555 0100", null, null), found)
        assertEquals("Section(***)", found.toString())
        assertNull(api.mine(env.credentials))
        assertEquals(
            Json.parseToJsonElement(
                """{"MaxRows":1,"OrderByExpression":"ID ASC","StartPage":0,"StartRow":null,"IDSezioneDonatoreAppartenente":12,"NumeroDonatoreAppartenente":3456}""",
            ),
            env.sentEntity("Sezione", "GetEntities", 0)["Argument"],
        )
    }

    @Test
    fun a_wrong_shape_is_malformed() = runTest {
        val env = ApiTestEnv()
        for (entity in listOf("DonatoreSospensione", "DonatoreBenemerenza", "Sezione")) env.enqueueEntity(entity, "GetEntities", "7")
        assertFailsWith<ProtocolException> { SuspensionsApi(env.client).list(env.credentials, 1) }
        assertFailsWith<ProtocolException> { MeritsApi(env.client).list(env.credentials, 1) }
        assertFailsWith<ProtocolException> { SectionApi(env.client).mine(env.credentials) }
    }
}
