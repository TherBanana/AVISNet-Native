package dev.avisnet.next.protocol

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class FormsApiTest {
    @Test
    fun categories() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("MobileCategoriaDocumento", "GetEntities", """[{"ID":3,"Descrizione":"Donazione"},{"ID":"4"},{"Descrizione":"Senza numero"}]""")
        assertEquals(listOf(FormCategory(3, "Donazione"), FormCategory(4, null)), FormsApi(env.client).categories(env.credentials))
        assertEquals(
            Json.parseToJsonElement("""{"MaxRows":100,"OrderByExpression":"Descrizione ASC","StartPage":0,"StartRow":null,"SoloInUso":1}"""),
            env.sentEntity("MobileCategoriaDocumento", "GetEntities")["Argument"],
        )
    }

    @Test
    fun documents_are_files_or_web_addresses_and_nothing_else() = runTest {
        val env = ApiTestEnv()
        val links = listOf("https://example.test/a b", "www.example.test", "javascript:alert(1)", "file:///x", "intent://x#Intent;end", "https:", "due parole")
        env.enqueueEntity(
            "MobileDocumento",
            "GetEntities",
            """[{"ID":7,"Descrizione":"Questionario","TipoRisorsa":1,"NomeFile":"questionario.pdf"},{"Descrizione":"Senza numero","TipoRisorsa":1}""" +
                links.withIndex().joinToString("") { (i, link) -> """,{"ID":${i + 10},"TipoRisorsa":2,"NomeFile":"$link"}""" } + "]",
        )
        val found = FormsApi(env.client).documents(env.credentials, 3)
        assertEquals(FormDocument(7, "Questionario", isFile = true, fileName = "questionario.pdf", link = null), found[0])
        assertEquals(listOf("https://example.test/a%20b", "https:" + "//www.example.test", null, null, null, null, null), found.drop(1).map { it.link })
        assertEquals(setOf<String?>(null), found.drop(1).map { it.fileName }.toSet())
        assertEquals(
            Json.parseToJsonElement(
                """{"MaxRows":100,"OrderByExpression":"Descrizione ASC","StartPage":0,"StartRow":null,"Visibile":1,"IDMobileCategoriaDocumento":"3"}""",
            ),
            env.sentEntity("MobileDocumento", "GetEntities")["Argument"],
        )
    }

    private suspend fun download(answer: String): Pair<String, ByteArray?> {
        var asked = ""
        val files = object : FilePort {
            override suspend fun getBytes(url: String): ByteArray {
                asked = url
                return answer.toByteArray()
            }
        }
        val bytes = FormFiles(ApiTestEnv().server, files).download(7)
        return asked to bytes
    }

    @Test
    fun the_download_sends_only_the_number_and_refuses_error_pages() = runTest {
        val (url, bytes) = download("%PDF-1.7 prova")
        assertEquals("https://example.test/avis/Client/Entities/Modulistica/ScaricaModulo.aspx?IdModulo=7", url)
        assertContentEquals("%PDF-1.7 prova".toByteArray(), bytes)
        for (nothing in listOf("", "\r\n<!DOCTYPE html><html>", "\uFEFF<HTML>")) assertNull(download(nothing).second, nothing)
    }
}
