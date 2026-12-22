package dev.avisnet.next.data

import dev.avisnet.next.protocol.RecordKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The exams with a result: signed reads only. */
class ExamRepositoryTest {
    private class Env(store: SessionStore = InMemorySessionStore(readSession())) {
        val read = ReadEnv(store)
        val repo = ExamRepository(read.access)
        val listUrl = read.server.serviceUrl("DonatoreEsameWS", "GetElencoEsamiPerDonatore")
        val lastUrl = read.server.serviceUrl("DonatoreEsameWS", "GetElencoRefertiPerEsami")
    }

    private fun <T> DataResult<T>.value(): T = if (this is DataResult.Success) value else error("expected a success, got $this")

    private val key = RecordKey(12, 88)

    @Test
    fun the_most_recent_exam_comes_first_and_the_undated_last() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(
            env.listUrl,
            customOk(
                """{"ListaEsami":[{"IdSezione":12,"Numero":1},{"IdSezione":12,"Numero":2,"DataEsecuzioneXCG":"20250110"},
                   {"IdSezione":12,"Numero":3,"DataEsecuzioneXCG":"20260624"}]}""",
            ),
        )
        assertEquals(listOf(3, 2, 1), env.repo.list().value().map { it.key?.number })
        assertEquals(listOf(env.listUrl), env.read.requestsSinceWarmUp.map { it.url })
    }

    @Test
    fun a_province_that_hides_the_archive_shows_only_the_last_exam() = guarded {
        val env = Env()
        env.read.warmUp(handshakeReply(flags = mapOf("provinceHideEntityArchive" to "1")))
        env.read.http.enqueue(env.lastUrl, customOk("""{"RefertiEsame":{"IDSezione":12,"Numero":88,"DataEsecuzioneXCG":"20260624"}}"""))
        env.read.http.enqueue(env.lastUrl, customOk("""{"RefertiEsame":null}"""))

        assertEquals(listOf(key), env.repo.list().value().map { it.key })
        assertEquals(emptyList(), env.repo.list().value())
        assertEquals(listOf(env.lastUrl, env.lastUrl), env.read.requestsSinceWarmUp.map { it.url })
    }

    @Test
    fun without_a_session_nothing_is_sent() = guarded {
        val env = Env(InMemorySessionStore())
        assertIs<DataError.NotLoggedIn>((env.repo.list() as DataResult.Failure).error)
        assertEquals(emptyList(), env.read.http.calls)
    }
}
