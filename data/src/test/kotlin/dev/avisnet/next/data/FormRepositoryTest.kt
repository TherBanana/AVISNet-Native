package dev.avisnet.next.data

import dev.avisnet.next.protocol.FilePort
import dev.avisnet.next.protocol.FormCategory
import dev.avisnet.next.protocol.FormDocument
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class FormRepositoryTest {
    private class Env(store: SessionStore = InMemorySessionStore(readSession())) {
        val urls = mutableListOf<String>()
        val read = ReadEnv(
            store,
            files = object : FilePort {
                override suspend fun getBytes(url: String): ByteArray = "%PDF".toByteArray().also { urls += url }
            },
        )
        val repo = FormRepository(read.access)
    }

    private fun <T> DataResult<T>.value(): T = if (this is DataResult.Success) value else error("expected a success, got $this")

    private val form = FormDocument(7, "Questionario", isFile = true, fileName = "q.pdf", link = null)

    @Test
    fun the_lists_are_signed_reads() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.read.entityUrl("MobileCategoriaDocumento", "GetEntities"), entityOk("""[{"ID":3,"Descrizione":"Donazione"}]"""))
        env.read.http.enqueue(env.read.entityUrl("MobileDocumento", "GetEntities"), entityOk("""[{"ID":7,"Descrizione":"Questionario","TipoRisorsa":1,"NomeFile":"q.pdf"}]"""))
        assertEquals(listOf(FormCategory(3, "Donazione")), env.repo.categories().value())
        assertEquals(listOf(form), env.repo.documents(3).value())
    }

    @Test
    fun only_files_are_downloaded_and_only_with_a_session() = guarded {
        val env = Env()
        env.read.warmUp()
        assertContentEquals("%PDF".toByteArray(), env.repo.file(form).value())
        assertEquals(1, env.urls.size)
        assertNull(env.repo.file(form.copy(isFile = false)).value())
        assertEquals(1, env.urls.size)

        val out = Env(InMemorySessionStore())
        assertIs<DataError.NotLoggedIn>((out.repo.file(form) as DataResult.Failure).error)
        assertEquals(emptyList(), out.urls)
    }
}
