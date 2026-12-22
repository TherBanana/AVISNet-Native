package dev.avisnet.next.data

import dev.avisnet.next.protocol.MobileNotification
import dev.avisnet.next.protocol.NotificationType
import dev.avisnet.next.protocol.TransportException
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

/** The recent notifications: one `MobileNotificaWS.GetEntities` since "today minus 15 days" (the injected clock). */
class NotificationRepositoryTest {
    private companion object {
        const val TRAP = "TRAP-6603-NOTICE"
        const val SERVER_TEXT = "Testo del server"
        val TODAY: LocalDate = LocalDate.of(2026, 12, 19)
    }

    private class Env(today: LocalDate = TODAY, store: SessionStore = InMemorySessionStore(readSession())) {
        val read = ReadEnv(store)
        val repo = NotificationRepository(read.access, fixedClock(today))
        val listUrl = read.entityUrl("MobileNotifica", "GetEntities")
    }

    private fun DataResult<List<MobileNotification>>.items(): List<MobileNotification> =
        (this as? DataResult.Success)?.value ?: error("expected a list, got $this")

    // ======================================================================================
    // The call
    // ======================================================================================

    @Test
    fun since_is_today_minus_15_days_from_the_injected_clock() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk("[]"))

        env.repo.recent()

        val argument = sentArgument(env.read.requestsSinceWarmUp.single())
        assertEquals("20261204", argument.getValue("DaData").jsonPrimitive.content)
    }

    @Test
    fun since_crosses_month_and_year_boundaries_and_follows_the_clock() = guarded {
        val cases = listOf(
            LocalDate.of(2027, 1, 5) to "20261221",
            LocalDate.of(2024, 3, 10) to "20240224",
            LocalDate.of(2030, 1, 1) to "20291217",
        )
        for ((today, since) in cases) {
            val env = Env(today)
            env.read.warmUp()
            env.read.http.enqueue(env.listUrl, entityOk("[]"))

            env.repo.recent()

            assertEquals(since, sentArgument(env.read.requestsSinceWarmUp.single()).getValue("DaData").jsonPrimitive.content, "today = $today")
        }
    }

    @Test
    fun the_arguments_are_the_documented_ones() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk("[]"))
        env.read.http.enqueue(env.listUrl, entityOk("[]"))

        env.repo.recent()
        env.repo.recent(maxRows = 5)

        val calls = env.read.requestsSinceWarmUp
        assertEquals(2, calls.size, "one request per call: there is no count")
        assertEquals(listOf(20, 5), calls.map { sentArgument(it).getValue("MaxRows").jsonPrimitive.int })
        for (call in calls) {
            val argument = sentArgument(call)
            assertEquals("DataOraInvio DESC", argument.getValue("OrderByExpression").jsonPrimitive.content)
            assertEquals(12, argument.getValue("IDSezione").jsonPrimitive.int)
            assertEquals(3456, argument.getValue("Numero").jsonPrimitive.int)
            assertFalse("StartPage" in argument, "no paging")
            assertFalse("StartRow" in argument, "no paging")
        }
    }

    @Test
    fun rows_are_mapped_by_the_protocol_parser() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(
            env.listUrl,
            entityOk(resultOf(notificationRow(sent = "20261218101530", title = "Ciao", message = "Testo", type = 1), notificationRow(sent = "20261217", type = 2))),
        )

        val items = env.repo.recent().items()

        assertEquals(LocalDate.of(2026, 12, 18), items[0].sentOn)
        assertEquals(LocalTime.of(10, 15, 30), items[0].sentTime)
        assertEquals("Ciao", items[0].title)
        assertEquals("Testo", items[0].message)
        assertEquals(NotificationType.SUSPENSION, items[0].type)
        assertEquals(LocalDate.of(2026, 12, 17), items[1].sentOn)
        assertNull(items[1].sentTime)
        assertEquals(NotificationType.MERIT, items[1].type)
    }

    @Test
    fun empty_result_is_an_empty_list() = guarded {
        for (result in listOf("[]", "null", null)) {
            val env = Env()
            env.read.warmUp()
            env.read.http.enqueue(env.listUrl, entityOk(result))

            assertEquals(DataResult.Success(emptyList()), env.repo.recent(), "Result = $result")
        }
    }

    @Test
    fun order_is_preserved() = guarded {
        // `DataOraInvio DESC` comes from the server and the repository keeps it, whatever the dates say.
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(
            env.listUrl,
            entityOk(
                resultOf(
                    notificationRow(sent = "20261201090000", title = "uno"),
                    notificationRow(sent = "20261218090000", title = "due"),
                    notificationRow(sent = null, title = "tre"),
                ),
            ),
        )

        assertEquals(listOf("uno", "due", "tre"), env.repo.recent().items().map { it.title })
    }

    @Test
    fun placeholder_texts_are_null_in_the_models() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk(resultOf(notificationRow(title = "Nessun valore", message = "Nessun valore"))))

        val item = env.repo.recent().items().single()

        assertNull(item.title)
        assertNull(item.message)
    }

    @Test
    fun non_positive_maxRows_throws_before_any_request() = guarded {
        val env = Env()
        for (maxRows in listOf(0, -1)) {
            assertFailsWith<IllegalArgumentException>("maxRows = $maxRows") { env.repo.recent(maxRows) }
        }
        assertEquals(0, env.read.http.calls.size, "not even the handshake")
    }

    @Test
    fun since_follows_the_date_in_Rome_not_the_zone_of_the_device() = guarded {
        // 2026-12-19 21:00 in Rome; a device on Auckland time already says the 20th, one on Honolulu time the 19th at 10:00.
        val cases = listOf(
            "2026-12-19T20:00:00Z" to "Pacific/Auckland" to "20261204",
            "2026-12-19T23:30:00Z" to "Pacific/Honolulu" to "20261205",
        )
        for ((instantAndZone, since) in cases) {
            val (instant, zone) = instantAndZone
            val env = ReadEnv()
            env.warmUp()
            val repo = NotificationRepository(env.access, Clock.fixed(java.time.Instant.parse(instant), java.time.ZoneId.of(zone)))
            env.http.enqueue(env.entityUrl("MobileNotifica", "GetEntities"), entityOk("[]"))

            repo.recent()

            assertEquals(since, sentArgument(env.requestsSinceWarmUp.single()).getValue("DaData").jsonPrimitive.content, "$instant on $zone")
        }
    }

    @Test
    fun maxRows_above_the_cap_throws_with_a_fixed_message_before_any_request_and_the_cap_is_sent() = guarded {
        val env = Env()
        for (maxRows in listOf(MAX_PAGE_ROWS + 1, Int.MAX_VALUE)) {
            val error = assertFailsWith<IllegalArgumentException>("maxRows = $maxRows") { env.repo.recent(maxRows) }
            assertEquals("maxRows is above the maximum", error.message)
        }
        assertEquals(0, env.read.http.calls.size)

        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk("[]"))
        env.repo.recent(MAX_PAGE_ROWS)
        assertEquals(MAX_PAGE_ROWS, sentArgument(env.read.requestsSinceWarmUp.single()).getValue("MaxRows").jsonPrimitive.int)
    }

    // ======================================================================================
    // Failures
    // ======================================================================================

    @Test
    fun maps_errors() = guarded {
        val cases = listOf<Pair<(FakeHttp, String) -> Unit, DataError>>(
            { http: FakeHttp, url: String -> http.enqueueFailure(url, TransportException(null, "https://example.test/avis/x")) } to DataError.Offline,
            { http: FakeHttp, url: String -> http.enqueueFailure(url, TransportException(500, "https://example.test/avis/x")) } to DataError.ServerUnavailable(500),
            { http: FakeHttp, url: String -> http.enqueue(url, entityApplicationError(SERVER_TEXT)) } to DataError.ServerMessage(SERVER_TEXT),
            { http: FakeHttp, url: String -> http.enqueue(url, entityServerError(SERVER_TEXT)) } to DataError.ServerMessage(SERVER_TEXT),
            { http: FakeHttp, url: String -> http.enqueue(url, entityOk("7")) } to DataError.ProtocolChanged,
            { http: FakeHttp, url: String -> http.enqueue(url, entityOk("""[{"Titolo":"x"}, 3]""")) } to DataError.ProtocolChanged,
        )
        for ((enqueue, expected) in cases) {
            val env = Env()
            env.read.warmUp()
            enqueue(env.read.http, env.listUrl)

            assertEquals(DataResult.Failure(expected), env.repo.recent(), "$expected")
        }
    }

    @Test
    fun a_rejected_session_is_SessionExpired_and_the_session_is_kept() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = Env(store = store)
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityLoginRejected(SERVER_TEXT))
        env.read.enqueueTimestamp()
        env.read.http.enqueue(env.listUrl, entityLoginRejected(SERVER_TEXT))

        assertEquals(DataResult.Failure(DataError.SessionExpired(SERVER_TEXT)), env.repo.recent())
        assertEquals(0, store.clearCount + store.saveCount)
        assertEquals(emptyList(), env.read.loginRequests)
    }

    @Test
    fun no_session_is_NotLoggedIn_without_requests() = guarded {
        val env = Env(store = InMemorySessionStore())

        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.repo.recent())
        assertEquals(0, env.read.http.calls.size)
    }

    // ======================================================================================
    // Privacy and surface
    // ======================================================================================

    @Test
    fun toString_is_redacted() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk(resultOf(notificationRow(title = "Titolo $TRAP", message = "Sospensione $TRAP"))))

        val result = env.repo.recent()
        val items = result.items()

        assertEquals("DataResult.Success(***)", result.toString())
        assertEquals("MobileNotification(***)", items.single().toString())
        assertEquals("Sospensione $TRAP", items.single().message, "the text is there for the screen")
        assertFalse(TRAP in result.toString() + items + items.single())
    }

    @Test
    fun failures_do_not_print_the_text_of_the_server() = guarded {
        val env = Env()
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityApplicationError("Donatore 12|3456 $TRAP"))

        assertEquals("Failure(error=ServerMessage(***))", env.repo.recent().toString())
    }

    @Test
    fun the_repository_only_reads_and_never_logs_in() = guarded {
        val store = InMemorySessionStore(readSession())
        val env = Env(store = store)
        env.read.warmUp()
        env.read.http.enqueue(env.listUrl, entityOk("[]"))
        env.read.http.enqueue(env.listUrl, entityApplicationError(SERVER_TEXT))

        env.repo.recent()
        env.repo.recent()

        assertTrue(env.read.requestsSinceWarmUp.all { it.url == env.listUrl })
        assertEquals(emptyList(), env.read.loginRequests)
        assertEquals(0, store.saveCount + store.clearCount)
    }

    @Test
    fun the_surface_is_one_suspend_function_returning_DataResult_and_the_repository_keeps_the_access_and_the_clock() {
        val methods = publicApiMethods(NotificationRepository::class.java)
        assertEquals(listOf("recent"), methods.map { it.name })
        assertTrue(isSuspend(methods.single()))
        assertEquals(DataResult::class.java, rawClass(suspendResultType(methods.single())))
        assertEquals(setOf(SignedAccess::class.java, Clock::class.java, java.time.ZoneId::class.java), instanceFields(NotificationRepository::class.java).map { it.type }.toSet())
    }
}
