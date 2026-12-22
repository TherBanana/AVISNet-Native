package dev.avisnet.next.data

import dev.avisnet.next.protocol.AvisClient
import dev.avisnet.next.protocol.ProvinceServer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ProvinceClientsTest {
    private val rootA = "https://example.test/avis"
    private val rootB = "https://example.test/other"
    private val credentials = DataTestEnv().credentials

    private fun urlOf(root: String, service: String, method: String) = ProvinceServer(root).serviceUrl(service, method)

    private fun timestampOf(root: String) = urlOf(root, "LoginWS", "GetTimestamp")

    private val methodUrl = { root: String -> urlOf(root, "DonatoreWS", "Method") }

    /** The inner object of a dialect C body (`{"jsonString":"{...}"}`). */
    private fun innerOf(body: String) =
        Json.parseToJsonElement(Json.parseToJsonElement(body).jsonObject.getValue("jsonString").jsonPrimitive.content).jsonObject

    // ---- one client per normalized root ----

    @Test
    fun same_root_same_client() {
        val clients = ProvinceClients(FakeHttp())
        val first = clients.clientFor(rootA)
        assertSame(first, clients.clientFor(rootA))
        // With or without the trailing slash, and with surrounding blanks: the same province.
        assertSame(first, clients.clientFor("$rootA/"))
        assertSame(first, clients.clientFor("  $rootA  "))
        assertEquals(1, clients.clientCount())
    }

    @Test
    fun the_host_is_not_case_sensitive_but_the_path_is() {
        val clients = ProvinceClients(FakeHttp())
        val first = clients.clientFor(rootA)
        assertSame(first, clients.clientFor(rootA.replace("example", "EXAMPLE")))
        assertSame(first, clients.clientFor("HTTPS://example.test/avis/"))
        assertNotSame(first, clients.clientFor("https://example.test/AVIS"))
        assertEquals(2, clients.clientCount())
    }

    @Test
    fun different_roots_different_clients() {
        val clients = ProvinceClients(FakeHttp())
        assertNotSame(clients.clientFor(rootA), clients.clientFor(rootB))
        assertEquals(2, clients.clientCount())
    }

    @Test
    fun different_roots_different_clients_and_clocks() = runTest {
        val http = FakeHttp()
        val clients = ProvinceClients(http)
        for (root in listOf(rootA, rootB)) {
            http.enqueue(timestampOf(root), timestampReply())
            http.enqueue(methodUrl(root), customOk())
            http.enqueue(methodUrl(root), customOk())
        }
        clients.clientFor(rootA).custom(credentials, "DonatoreWS", "Method")
        // Calibrating province A did not calibrate province B: B asks for its own time.
        assertEquals(1, http.callsTo(timestampOf(rootA)).size)
        assertEquals(0, http.callsTo(timestampOf(rootB)).size)
        clients.clientFor(rootB).custom(credentials, "DonatoreWS", "Method")
        assertEquals(1, http.callsTo(timestampOf(rootB)).size)
        // And each one is calibrated once: a second call does not ask again.
        clients.clientFor(rootA).custom(credentials, "DonatoreWS", "Method")
        clients.clientFor(rootB).custom(credentials, "DonatoreWS", "Method")
        assertEquals(1, http.callsTo(timestampOf(rootA)).size)
        assertEquals(1, http.callsTo(timestampOf(rootB)).size)
        assertEquals(2, http.callsTo(methodUrl(rootA)).size)
        assertEquals(2, http.callsTo(methodUrl(rootB)).size)
    }

    /** A device clock that advances by one second at every reading: the system clock never does. */
    private class SteppingClock(private val zone: ZoneId = ZoneOffset.UTC) : Clock() {
        private var readings = 0L

        override fun getZone(): ZoneId = zone

        override fun withZone(zone: ZoneId): Clock = SteppingClock(zone)

        override fun instant(): Instant = Instant.parse("2026-01-05T08:00:00Z").plusSeconds(readings++)
    }

    @Test
    fun every_client_reads_the_injected_device_clock() = runTest {
        val http = FakeHttp()
        val clients = ProvinceClients(http, clock = SteppingClock())
        http.enqueue(timestampOf(rootA), timestampReply())
        http.enqueue(methodUrl(rootA), customOk())
        clients.clientFor(rootA).custom(credentials, "DonatoreWS", "Method")
        // Calibration reads the device clock once (t0), the signed request reads it once more (t0 + 1 s): the
        // Timestamp is the server time plus exactly that second. A client on the system clock could not do this.
        val sent = innerOf(http.callsTo(methodUrl(rootA)).single().body).getValue("Timestamp").jsonPrimitive.content
        assertEquals("20261218101531123", sent)
    }

    @Test
    fun locale_is_it_IT_by_default() = runTest {
        val http = FakeHttp()
        val clients = ProvinceClients(http)
        http.enqueue(timestampOf(rootA), timestampReply())
        http.enqueue(methodUrl(rootA), customOk())
        clients.clientFor(rootA).custom(credentials, "DonatoreWS", "Method")
        assertEquals("it-IT", innerOf(http.callsTo(methodUrl(rootA)).single().body).getValue("Locale").jsonPrimitive.content)
    }

    @Test
    fun an_injected_locale_is_read_at_request_time() = runTest {
        val http = FakeHttp()
        var locale = "en-GB"
        val clients = ProvinceClients(http, locale = { locale })
        http.enqueue(timestampOf(rootA), timestampReply())
        http.enqueue(methodUrl(rootA), customOk())
        http.enqueue(methodUrl(rootA), customOk())
        val client = clients.clientFor(rootA)
        client.custom(credentials, "DonatoreWS", "Method")
        locale = "fr-FR"
        client.custom(credentials, "DonatoreWS", "Method")
        val sent = http.callsTo(methodUrl(rootA)).map { innerOf(it.body).getValue("Locale").jsonPrimitive.content }
        assertEquals(listOf("en-GB", "fr-FR"), sent)
    }

    @Test
    fun blank_root_is_rejected() {
        val clients = ProvinceClients(FakeHttp())
        assertFailsWith<IllegalArgumentException> { clients.clientFor("") }
        assertFailsWith<IllegalArgumentException> { clients.clientFor("   ") }
        assertEquals(0, clients.clientCount())
    }

    @Test
    fun concurrent_clientFor_creates_one_client() = runBlocking {
        // PROBABILISTIC test (declared): with a plain HashMap instead of the concurrent map it turns red only
        // some of the time. The real guarantee is the structure (`computeIfAbsent` on a ConcurrentHashMap).
        repeat(50) {
            val clients = ProvinceClients(FakeHttp())
            val start = CompletableDeferred<Unit>()
            val found = withTimeout(10_000) {
                val jobs = List(20) {
                    async(Dispatchers.Default) {
                        start.await()
                        clients.clientFor(rootA)
                    }
                }
                start.complete(Unit)
                jobs.awaitAll()
            }
            assertEquals(1, clients.clientCount())
            assertTrue(found.all { it === found.first() })
        }
    }

    @Test
    fun the_public_surface_of_ProvinceClients() {
        assertEquals(listOf("clientFor", "formsFor"), publicApiMethods(ProvinceClients::class.java).map { it.name }.sorted())
        assertSame(AvisClient::class.java, ProvinceClients::class.java.getMethod("clientFor", String::class.java).returnType)
    }
}
