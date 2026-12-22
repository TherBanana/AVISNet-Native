package dev.avisnet.next.data

import dev.avisnet.next.protocol.Donation
import dev.avisnet.next.protocol.RecordKey
import dev.avisnet.next.protocol.TransportException
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/** The donations: `GetEntitiesCount` + `GetEntities` (the server's order, `Data DESC`), the last one and one by key. */
class DonationRepositoryTest {
    private companion object {
        const val TRAP = "TRAP-5120-POINT"
        const val SERVER_TEXT = "Testo del server"
    }

    private class Env(store: SessionStore = InMemorySessionStore(readSession())) {
        val read = ReadEnv(store)
        val repo = DonationRepository(read.access)
        val countUrl = read.entityUrl("Donazione", "GetEntitiesCount")
        val listUrl = read.entityUrl("Donazione", "GetEntities")

        fun enqueuePage(count: Int, vararg rows: JsonObject) {
            read.http.enqueue(countUrl, entityOk("$count"))
            read.http.enqueue(listUrl, entityOk(resultOf(*rows)))
        }
    }

    private fun <T> DataResult<T>.value(): T = (this as? DataResult.Success)?.value ?: error("expected a success, got $this")

    private fun DataResult<*>.error(): DataError = (this as? DataResult.Failure)?.error ?: error("expected a failure, got $this")

    private fun DonationPage.numbers(): List<Int> = items.map { it.key!!.number }

    // ======================================================================================
    // Page
    // ======================================================================================

    @Test
    fun page_count_and_list() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueuePage(19, *Array(10) { donationRow(number = 900 + it) })

        val page = env.repo.page(maxRows = 10).value()

        assertEquals(19, page.total)
        assertEquals(10, page.items.size)
        assertEquals(9, page.remaining)
        val calls = env.read.requestsSinceWarmUp
        assertEquals(listOf(env.countUrl, env.listUrl), calls.map { it.url }, "count first, then the list: sequential")
        for (call in calls) {
            val argument = sentArgument(call)
            assertEquals("Data DESC", argument.getValue("OrderByExpression").jsonPrimitive.content)
            assertEquals(0, argument.getValue("SoloUltimo").jsonPrimitive.int)
            assertEquals(0, argument.getValue("StartPage").jsonPrimitive.int)
            assertEquals(12, argument.getValue("IDSezioneDonatore").jsonPrimitive.int)
            assertEquals(3456, argument.getValue("NumeroDonatore").jsonPrimitive.int)
        }
        assertEquals(10, sentArgument(calls[1]).getValue("MaxRows").jsonPrimitive.int)
    }

    @Test
    fun the_default_page_is_ten_rows_and_maxRows_goes_to_the_list() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueuePage(0)
        env.enqueuePage(0)

        env.repo.page()
        env.repo.page(maxRows = 40)

        val lists = env.read.requestsSinceWarmUp.filter { it.url == env.listUrl }
        assertEquals(listOf(10, 40), lists.map { sentArgument(it).getValue("MaxRows").jsonPrimitive.int })
    }

    @Test
    fun rows_are_mapped_by_the_protocol_parser() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueuePage(1, donationRow(moment = "20261001093000", number = 902, point = "Centro", type = "Plasma"))

        val donation = env.repo.page().value().items.single()

        assertEquals(LocalDate.of(2026, 10, 1), donation.date)
        assertEquals(LocalTime.of(9, 30), donation.time)
        assertEquals(RecordKey(12, 902), donation.key)
        assertEquals("Centro", donation.collectionPoint)
        assertEquals("Plasma", donation.donationType)
    }

    @Test
    fun order_is_the_server_order() = guarded {
        // `Data DESC` comes from the server and the repository keeps it, whatever the dates say.
        val env = Env()
        env.read.warmUp()
        env.enqueuePage(
            3,
            donationRow(moment = "20260101090000", number = 1),
            donationRow(moment = "20261201090000", number = 2),
            donationRow(moment = null, number = 3),
        )

        val page = env.repo.page().value()

        assertEquals(listOf(1, 2, 3), page.numbers())
    }

    @Test
    fun donor_without_donations_is_empty_page_and_null_latest() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueuePage(0)
        env.read.http.enqueue(env.listUrl, entityOk("[]"))
        env.read.http.enqueue(env.listUrl, entityOk("[]"))

        val page = env.repo.page().value()
        val latest = env.repo.latest()
        val detail = env.repo.detail(RecordKey(12, 902))

        assertEquals(emptyList(), page.items)
        assertEquals(0, page.total)
        assertEquals(0, page.remaining)
        assertEquals(DataResult.Success(null), latest)
        assertEquals(DataResult.Success(null), detail)
    }

    @Test
    fun an_absent_or_null_result_is_an_empty_page_and_a_null_donation() = guarded {
        for (result in listOf("null", null, "\"\"")) {
            val env = Env()
            env.read.warmUp()
            env.read.http.enqueue(env.countUrl, entityOk(result))
            env.read.http.enqueue(env.listUrl, entityOk(result))
            env.read.http.enqueue(env.listUrl, entityOk(result))
            env.read.http.enqueue(env.listUrl, entityOk(result))

            val page = env.repo.page().value()
            assertEquals(0, page.total, "Result = $result")
            assertEquals(emptyList(), page.items)
            assertEquals(DataResult.Success(null), env.repo.latest())
            assertEquals(DataResult.Success(null), env.repo.detail(RecordKey(12, 1)))
        }
    }

    @Test
    fun non_positive_maxRows_throws_IllegalArgumentException_before_any_request() = guarded {
        val env = Env()
        for (maxRows in listOf(0, -5)) {
            assertFailsWith<IllegalArgumentException>("maxRows = $maxRows") { env.repo.page(maxRows) }
        }
        assertEquals(0, env.read.http.calls.size, "not even the handshake, and no count")
    }

    @Test
    fun maxRows_above_the_cap_throws_with_a_fixed_message_before_any_request_and_the_cap_is_sent() = guarded {
        val env = Env()
        for (maxRows in listOf(MAX_PAGE_ROWS + 1, Int.MAX_VALUE)) {
            val error = assertFailsWith<IllegalArgumentException>("maxRows = $maxRows") { env.repo.page(maxRows) }
            assertEquals("maxRows is above the maximum", error.message)
        }
        assertEquals(0, env.read.http.calls.size)

        env.read.warmUp()
        env.enqueuePage(0)
        env.repo.page(MAX_PAGE_ROWS)
        assertEquals(MAX_PAGE_ROWS, sentArgument(env.read.requestsSinceWarmUp[1]).getValue("MaxRows").jsonPrimitive.int)
    }

    // ======================================================================================
    // Latest and detail
    // ======================================================================================

    @Test
    fun latest_sends_SoloUltimo_1() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk(resultOf(donationRow(number = 902))))

        val donation = env.repo.latest().value()

        assertEquals(RecordKey(12, 902), donation?.key)
        val call = env.read.requestsSinceWarmUp.single()
        assertEquals(env.listUrl, call.url, "one request, to GetEntities (no count)")
        val argument = sentArgument(call)
        assertEquals(1, argument.getValue("SoloUltimo").jsonPrimitive.int)
        assertEquals(1, argument.getValue("MaxRows").jsonPrimitive.int)
        assertEquals(JsonNull, argument.getValue("IDSezione"))
        assertEquals(JsonNull, argument.getValue("Numero"))
    }

    @Test
    fun detail_sends_the_donation_key() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk(resultOf(donationRow(number = 902))))

        val donation = env.repo.detail(RecordKey(7, 902)).value()

        assertEquals(RecordKey(12, 902), donation?.key)
        val argument = sentArgument(env.read.requestsSinceWarmUp.single())
        assertEquals(7, argument.getValue("IDSezione").jsonPrimitive.int, "the key of the donation, not of the donor")
        assertEquals(902, argument.getValue("Numero").jsonPrimitive.int)
        assertEquals(0, argument.getValue("SoloUltimo").jsonPrimitive.int)
        assertEquals(1, argument.getValue("MaxRows").jsonPrimitive.int)
        assertEquals(12, argument.getValue("IDSezioneDonatore").jsonPrimitive.int)
        assertEquals(3456, argument.getValue("NumeroDonatore").jsonPrimitive.int)
    }

    // ======================================================================================
    // Failures
    // ======================================================================================

    private enum class Call { PAGE, LATEST, DETAIL }

    private suspend fun Env.call(call: Call): DataResult<*> = when (call) {
        Call.PAGE -> repo.page()
        Call.LATEST -> repo.latest()
        Call.DETAIL -> repo.detail(RecordKey(12, 902))
    }

    /** Queues the failure on the request that fails: for a page the count comes first and works, the list fails. */
    private fun Env.enqueueFailureFor(call: Call, enqueue: (url: String) -> Unit) {
        if (call == Call.PAGE) read.http.enqueue(countUrl, entityOk("3"))
        enqueue(listUrl)
    }

    @Test
    fun maps_errors() = guarded {
        val cases = listOf<Pair<(FakeHttp, String) -> Unit, DataError>>(
            { http: FakeHttp, url: String -> http.enqueueFailure(url, TransportException(null, "https://example.test/avis/x")) } to DataError.Offline,
            { http: FakeHttp, url: String -> http.enqueueFailure(url, TransportException(502, "https://example.test/avis/x")) } to DataError.ServerUnavailable(502),
            { http: FakeHttp, url: String -> http.enqueue(url, entityApplicationError(SERVER_TEXT)) } to DataError.ServerMessage(SERVER_TEXT),
            { http: FakeHttp, url: String -> http.enqueue(url, entityServerError(SERVER_TEXT)) } to DataError.ServerMessage(SERVER_TEXT),
            { http: FakeHttp, url: String -> http.enqueue(url, entityOk("7")) } to DataError.ProtocolChanged,
            { http: FakeHttp, url: String -> http.enqueue(url, "not json") } to DataError.ProtocolChanged,
        )
        for (call in Call.entries) {
            for ((enqueue, expected) in cases) {
                val env = Env()
                env.read.warmUp()
                env.enqueueFailureFor(call) { url -> enqueue(env.read.http, url) }

                assertEquals(DataResult.Failure(expected), env.call(call), "$call: $expected")
            }
        }
    }

    @Test
    fun a_rejected_session_is_SessionExpired_for_every_call_and_the_session_is_kept() = guarded {
        for (call in Call.entries) {
            val store = InMemorySessionStore(readSession())
            val env = Env(store)
            env.read.warmUp()
            env.enqueueFailureFor(call) { url ->
                env.read.http.enqueue(url, entityLoginRejected(SERVER_TEXT))
                env.read.enqueueTimestamp()
                env.read.http.enqueue(url, entityLoginRejected(SERVER_TEXT))
            }

            assertEquals(DataResult.Failure(DataError.SessionExpired(SERVER_TEXT)), env.call(call), "$call")
            assertEquals(0, store.clearCount + store.saveCount, "$call: the session is not touched")
            assertEquals(emptyList(), env.read.loginRequests)
        }
    }

    @Test
    fun count_failure_is_Failure_and_the_list_is_not_asked() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueueFailure(env.countUrl, TransportException(null, "https://example.test/avis/x"))

        assertEquals(DataResult.Failure(DataError.Offline), env.repo.page())
        assertEquals(0, env.read.http.callsTo(env.listUrl).size)
    }

    @Test
    fun no_session_is_NotLoggedIn_without_requests_for_every_call() = guarded {
        val env = Env(InMemorySessionStore())

        for (call in Call.entries) assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.call(call), "$call")

        assertEquals(0, env.read.http.calls.size)
    }

    @Test
    fun a_blocked_province_is_reported_for_every_call_before_any_signed_request() = guarded {
        for (call in Call.entries) {
            val env = Env()
            env.read.enqueueHandshake(handshakeReply(provinceStatus = "0"))

            assertIs<DataError.ProvinceDisabled>(env.call(call).error(), "$call")
            assertEquals(listOf(env.read.handshakeUrl), env.read.http.calls.map { it.url })
        }
    }

    // ======================================================================================
    // Privacy and surface
    // ======================================================================================

    @Test
    fun toString_is_redacted() = guarded {
        val env = Env()
        env.read.warmUp()
        env.enqueuePage(1, donationRow(point = "Punto $TRAP", type = "Tipo $TRAP"))
        env.read.http.enqueue(env.listUrl, entityOk(resultOf(donationRow(point = "Punto $TRAP"))))

        val pageResult = env.repo.page()
        val page = pageResult.value()
        val latest = env.repo.latest()

        assertEquals("DonationPage(***)", page.toString())
        assertEquals("DataResult.Success(***)", pageResult.toString())
        assertEquals("DataResult.Success(***)", latest.toString())
        assertEquals("Donation(***)", page.items.single().toString())
        assertEquals("Punto $TRAP", page.items.single().collectionPoint, "the text is there for the screen")
        assertFalse(TRAP in page.toString() + pageResult + latest + page.items + latest.value())
    }

    @Test
    fun failures_do_not_print_the_text_of_the_server() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.countUrl, entityApplicationError("Donatore 12|3456 $TRAP"))

        val result = env.repo.page()

        assertEquals("Failure(error=ServerMessage(***))", result.toString())
    }

    @Test
    fun remaining_is_never_negative() {
        val donation = Donation(null, null, null, null, null)
        assertEquals(0, DonationPage(listOf(donation, donation), total = 1).remaining)
        assertEquals(0, DonationPage(emptyList(), total = 0).remaining)
        assertEquals(4, DonationPage(listOf(donation), total = 5).remaining)
    }

    @Test
    fun the_repository_only_reads_and_never_logs_in() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = Env(store)
        env.read.warmUp()
        env.enqueuePage(1, donationRow())
        env.read.http.enqueue(env.listUrl, entityOk("[]"))
        env.read.http.enqueue(env.listUrl, entityOk("[]"))

        env.repo.page()
        env.repo.latest()
        env.repo.detail(RecordKey(12, 902))

        val allowed = setOf(env.countUrl, env.listUrl)
        assertTrue(env.read.requestsSinceWarmUp.all { it.url in allowed })
        assertEquals(emptyList(), env.read.loginRequests)
        assertEquals(0, store.saveCount + store.clearCount)
    }

    @Test
    fun the_surface_is_three_suspend_functions_returning_DataResult_and_the_repository_keeps_only_the_access() {
        val methods = publicApiMethods(DonationRepository::class.java)
        assertEquals(listOf("detail", "latest", "page"), methods.map { it.name })
        assertTrue(methods.all { isSuspend(it) })
        assertTrue(methods.all { rawClass(suspendResultType(it)) == DataResult::class.java })
        assertEquals(listOf(SignedAccess::class.java), instanceFields(DonationRepository::class.java).map { it.type })
        assertEquals(setOf("items", "total"), instanceFields(DonationPage::class.java).map { it.name }.toSet())
    }
}
