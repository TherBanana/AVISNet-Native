package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProvinceServerTest {
    @Test
    fun adds_missing_trailing_slash() {
        val server = ProvinceServer("https://example.test/avis")

        assertEquals("https://example.test/avis/Server/", server.serverRoot)
        assertEquals("https://example.test/avis/Client/", server.clientRoot)
    }

    @Test
    fun keeps_existing_trailing_slash() {
        val server = ProvinceServer("https://example.test/avis/")

        assertEquals("https://example.test/avis/Server/", server.serverRoot)
        assertEquals("https://example.test/avis/Client/", server.clientRoot)
    }

    @Test
    fun trims_surrounding_whitespace() {
        val server = ProvinceServer("  https://example.test/avis \n")

        assertEquals("https://example.test/avis/Server/", server.serverRoot)
    }

    @Test
    fun builds_service_and_entity_urls() {
        val server = ProvinceServer("https://example.test/avis")

        assertEquals(
            "https://example.test/avis/Server/WebServices/LoginWS.asmx/GetTimestamp",
            server.serviceUrl("LoginWS", "GetTimestamp"),
        )
        assertEquals(
            "https://example.test/avis/Server/WebServices/DonatoreWS.asmx/GetEntities",
            server.entityUrl("Donatore", "GetEntities"),
        )
    }

    @Test
    fun rejects_blank_root() {
        assertFailsWith<IllegalArgumentException> { ProvinceServer("") }
        assertFailsWith<IllegalArgumentException> { ProvinceServer("   ") }
    }
}
