package dev.avisnet.next.data

import dev.avisnet.next.protocol.ProvinceServer
import kotlin.test.Test
import kotlin.test.assertEquals

/** The module compiles and sees the protocol types it re-exports with `api`. */
class DataModuleTest {
    @Test
    fun data_module_sees_protocol_types() {
        val server = ProvinceServer("https://example.test/avis")
        assertEquals("https://example.test/avis/Server/", server.serverRoot)
        assertEquals("it-IT", DataDefaults.LOCALE)
    }
}
