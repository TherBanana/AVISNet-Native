package dev.avisnet.next.data

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class MembershipRepositoryTest {
    private class Env {
        val read = ReadEnv()
        val repo = MembershipRepository(read.access, fixedClock(LocalDate.of(2026, 12, 22)))
        fun enqueue(entity: String, rows: String) = read.http.enqueue(read.entityUrl(entity, "GetEntities"), entityOk(rows))
    }

    private fun <T> DataResult<T>.value(): T = if (this is DataResult.Success) value else error("expected a success, got $this")

    private val suspensions = """[
        {"Numero":1,"IDSezione":12,"DataInizioXCG":"20200101","DataFineXCG":"20200201"},
        {"Numero":2,"IDSezione":12,"DataInizioXCG":"20270301","DescrizioneSospensione":"Futura"},
        {"Numero":3,"IDSezione":12,"DataInizioXCG":"20250101","DataFineXCG":"20250201"},
        {"Numero":4,"IDSezione":12,"DataInizioXCG":"20261201","DataFineXCG":"20270101"},
        {"Numero":5,"IDSezione":12,"DataInizioXCG":"20261201"}]"""

    @Test
    fun the_menu_follows_the_province() = guarded {
        for ((flags, menu) in listOf(
            emptyMap<String, String>() to ProvinceMenu(true, true, true, true),
            mapOf("EsitiEsami" to "1", "Sospensioni" to "0", "Benemerenze" to "1") to ProvinceMenu(false, true, false, true),
            mapOf("Sospensioni" to "1", "Sezione" to "1") to ProvinceMenu(true, false, true, false),
            mapOf("Modulistica" to "1") to ProvinceMenu(true, true, true, true, forms = false),
            mapOf("AbilitaPrenotazioneEventiSanitari" to "1") to ProvinceMenu(true, true, true, true, examBooking = true),
            mapOf("AbilitaPrenotazioneEventiSanitari" to "1", "Prenotazioni" to "1") to ProvinceMenu(true, true, true, true),
        )) {
            val env = Env()
            env.read.warmUp(handshakeReply(flags = flags))
            assertEquals(menu, env.repo.menu().value())
            assertEquals(0, env.read.requestsSinceWarmUp.size)
        }
    }

    @Test
    fun suspensions_are_ordered_and_without_a_description_unless_the_province_shows_it() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueue("DonatoreSospensione", suspensions)
        val found = env.repo.suspensions().value()
        assertEquals(listOf(5, 4, 2, 3, 1), found.map { it.key?.number })
        assertEquals(emptyList(), found.mapNotNull { it.description })

        val showing = Env()
        showing.read.warmUp(handshakeReply(flags = mapOf("MostraDescrizioneSospensione" to "1", "provinceHideEntityArchive" to "1")))
        showing.enqueue("DonatoreSospensione", """[{"Numero":2,"DataInizioXCG":"20270301"},{"DataInizioXCG":"20261201","DescrizioneSospensione":"Attuale"}]""")
        assertEquals(listOf("Attuale"), showing.repo.suspensions().value().map { it.description }, "archive hidden: only the first")
    }

    @Test
    fun merits_say_if_collected_only_where_the_province_shows_it() = guarded {
        val rows = """[{"Numero":1,"Ritirata":true},{"Numero":2}]"""
        val env = Env()
        env.read.warmUp()
        env.enqueue("DonatoreBenemerenza", rows)
        assertEquals(listOf(null, null), env.repo.merits().value().map { it.collected })

        val showing = Env()
        showing.read.warmUp(handshakeReply(flags = mapOf("RitiroBenemerenzaVisibile" to "1")))
        showing.enqueue("DonatoreBenemerenza", rows)
        assertEquals(listOf<Boolean?>(true, false), showing.repo.merits().value().map { it.collected })
    }
}
