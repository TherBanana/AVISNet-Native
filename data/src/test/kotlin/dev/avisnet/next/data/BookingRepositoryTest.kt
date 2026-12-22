package dev.avisnet.next.data

import dev.avisnet.next.protocol.BookingChangeDecision
import dev.avisnet.next.protocol.BookingDay
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingKey
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.BookingWeek
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.ServerStateChange
import dev.avisnet.next.protocol.TransportException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The booking wizard (`CalendarioDonatoreWS`): the reads, with the switches of the writes OFF (they must work without
 * them), the "already exists" state as a normal outcome, "today" from the injected clock in the zone of Rome, and the
 * change decision from the cached handshake. The writes have their own file (`WriteGuardsTest`).
 */
@OptIn(ExperimentalCoroutinesApi::class, ServerStateChange::class)
class BookingRepositoryTest {
    private companion object {
        const val TRAP = "TRAP-3392-AGENDA"
        const val SERVER_TEXT = "Testo del server"
        val TODAY: LocalDate = LocalDate.of(2026, 12, 19)
    }

    private fun DataResult<*>.value(): Any? = (this as? DataResult.Success)?.value ?: error("expected a success, got $this")

    @Suppress("UNCHECKED_CAST")
    private fun <T> DataResult<BookingOutcome<T>>.done(): T =
        ((this as? DataResult.Success)?.value as? BookingOutcome.Done<T>)?.value ?: error("expected Success(Done), got $this")

    private fun typesReply(vararg entries: Pair<String, Int>): String =
        customOk("""{"TipiPrelievo":{${entries.joinToString(",") { "\"${it.first}\":${it.second}" }}}}""")

    private fun sentTo(env: WriteEnv, method: String, index: Int = 0) =
        sentFields(env.http.callsTo(env.bookingUrl(method))[index])

    // ======================================================================================
    // Reads
    // ======================================================================================

    @Test
    fun donationTypes_return_Done_with_the_types_sorted_by_label() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetElencoTipiPrelievo"), typesReply("zeta" to 3, "Alfa" to 1, "beta" to 2))

        val options = env.booking.donationTypes().done()

        assertEquals(
            listOf(
                BookingOption("Alfa", BookingId.of("1", isNumber = true)),
                BookingOption("beta", BookingId.of("2", isNumber = true)),
                BookingOption("zeta", BookingId.of("3", isNumber = true)),
            ),
            options,
        )
    }

    @Test
    fun places_return_Done_with_the_places_sorted_by_label() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetElencoSediPrelievo"), customOk("""{"SediPrelievo":{"Sede B":"b","sede A":"a"}}"""))

        assertEquals(listOf("sede A", "Sede B"), env.booking.places().done().map { it.label })
    }

    @Test
    fun the_place_the_type_and_the_replaced_booking_are_forwarded() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetElencoTipiPrelievo"), typesReply("x" to 1))
        env.http.enqueue(env.bookingUrl("GetElencoTipiPrelievo"), typesReply("x" to 1))
        env.http.enqueue(env.bookingUrl("GetElencoSediPrelievo"), customOk("""{"SediPrelievo":{"x":1}}"""))

        env.booking.donationTypes()
        env.booking.donationTypes(place = BookingId.of("7", isNumber = true), replacing = BOOKING_TARGET)
        env.booking.places(type = BookingId.of("1"))

        val first = sentTo(env, "GetElencoTipiPrelievo", 0)
        val second = sentTo(env, "GetElencoTipiPrelievo", 1)
        assertFalse("PuntoPrelievo" in first)
        assertEquals(JsonPrimitive(false), first["SostituisciPrenotazioneEsistente"])
        assertEquals(JsonPrimitive(7), second["PuntoPrelievo"])
        assertEquals(JsonPrimitive(true), second["SostituisciPrenotazioneEsistente"])
        assertEquals(JsonPrimitive("1"), sentTo(env, "GetElencoSediPrelievo")["IDTipoDonazione"])
    }

    @Test
    fun months_send_today_from_the_injected_clock() = guarded {
        val env = WriteEnv(today = TODAY)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customOk("""{"Mesi":{"Dicembre 2026":"202612","Gennaio 2027":"202701"}}"""))

        val months = env.booking.months(BOOKING_CHOICE).done()

        assertEquals(listOf("Dicembre 2026", "Gennaio 2027"), months.map { it.label })
        val sent = sentTo(env, "GetMesiPerDonazione")
        assertEquals(JsonPrimitive("20261219"), sent["StartDate"])
        assertEquals(JsonPrimitive(7), sent["SedeDonatore"])
        assertEquals(JsonPrimitive("1"), sent["TipoDonazione"])
    }

    @Test
    fun weeks_send_today_from_the_injected_clock_and_the_month_as_a_string() = guarded {
        val env = WriteEnv(today = TODAY)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetSettimanePerDonazione"), customOk("""{"Settimane":{"14 - 20 dic":"20261214-20261220"}}"""))

        val weeks = env.booking.weeks(BOOKING_CHOICE, BookingId.of("202612")).done()

        assertEquals(listOf(BookingWeek("14 - 20 dic", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20))), weeks)
        val sent = sentTo(env, "GetSettimanePerDonazione")
        assertEquals(JsonPrimitive("20261219"), sent["StartDate"])
        assertTrue(sent.getValue("Month").jsonPrimitive.isString)
        assertEquals("202612", sent.getValue("Month").jsonPrimitive.content)
    }

    @Test
    fun months_and_weeks_follow_the_injected_clock_not_the_system_one() = guarded {
        for ((today, expected) in listOf(LocalDate.of(2020, 2, 29) to "20200229", LocalDate.of(2031, 7, 1) to "20310701")) {
            val env = WriteEnv(today = today)
            env.read.warmUp()
            env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customOk("""{"Mesi":{"a":"1"}}"""))
            env.http.enqueue(env.bookingUrl("GetSettimanePerDonazione"), customOk("""{"Settimane":{"a":"20200101-20200107"}}"""))

            env.booking.months(BOOKING_CHOICE)
            env.booking.weeks(BOOKING_CHOICE, BookingId.of("1"))

            assertEquals(JsonPrimitive(expected), sentTo(env, "GetMesiPerDonazione")["StartDate"], "months, today = $today")
            assertEquals(JsonPrimitive(expected), sentTo(env, "GetSettimanePerDonazione")["StartDate"], "weeks, today = $today")
        }
    }

    @Test
    fun today_is_the_date_in_Rome_not_the_zone_of_the_device() = guarded {
        // 2026-12-19 21:00 in Rome: a device set to Auckland already says the 20th; at 23:30Z a device set to Honolulu says the 19th at 13:30, Rome the 20th.
        val cases = listOf(
            Triple("2026-12-19T20:00:00Z", "Pacific/Auckland", "20261219"),
            Triple("2026-12-19T23:30:00Z", "Pacific/Honolulu", "20261220"),
        )
        for ((instant, zone, expected) in cases) {
            val read = ReadEnv()
            read.warmUp()
            val repo = BookingRepository(read.access, writesConfig(), Clock.fixed(Instant.parse(instant), ZoneId.of(zone)))
            read.http.enqueue(read.server.serviceUrl(BOOKING_SERVICE, "GetMesiPerDonazione"), customOk("""{"Mesi":{"a":"1"}}"""))
            read.http.enqueue(read.server.serviceUrl(BOOKING_SERVICE, "GetSettimanePerDonazione"), customOk("""{"Settimane":{"a":"20261201-20261207"}}"""))

            repo.months(BOOKING_CHOICE)
            repo.weeks(BOOKING_CHOICE, BookingId.of("1"))

            val sent = read.requestsSinceWarmUp.map { sentFields(it).getValue("StartDate").jsonPrimitive.content }
            assertEquals(listOf(expected, expected), sent, "$instant on $zone")
        }
    }

    @Test
    fun days_send_the_range_as_numbers() = guarded {
        // D2 of the real verification: the numbers work (the first test of the wizard used strings, the legacy numbers).
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetGiorniPerDonazione"), customOk("""{"Giorni":{"Lun 21":"20261221","Mar 22":"20261222"}}"""))
        val week = BookingWeek("21 - 27 dic", LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 27))

        val days = env.booking.days(BOOKING_CHOICE, week).done()

        assertEquals(listOf(BookingDay("Lun 21", LocalDate.of(2026, 12, 21)), BookingDay("Mar 22", LocalDate.of(2026, 12, 22))), days)
        val sent = sentTo(env, "GetGiorniPerDonazione")
        for ((key, value) in listOf("StartDate" to 20261221, "EndDate" to 20261227)) {
            val primitive = sent.getValue(key).jsonPrimitive
            assertFalse(primitive.isString, "$key must be a JSON number")
            assertEquals(value.toString(), primitive.content)
        }
    }

    @Test
    fun timeSlots_send_the_day_and_return_the_slots() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetFasceOrariePerDonazione"), customOk("""{"FasceOrarie":{"a":"4|21|345|678|10:15|9","b":"4|21|346|679|10:30|9"}}"""))

        val slots = env.booking.timeSlots(BOOKING_CHOICE, BOOKING_DAY).done()

        assertEquals(listOf(LocalTime.of(10, 15), LocalTime.of(10, 30)), slots.map { it.time })
        assertEquals(BOOKING_SLOT, slots.first())
        assertEquals(JsonPrimitive("20261228"), sentTo(env, "GetFasceOrariePerDonazione")["GiornoDonazione"])
    }

    @Test
    fun an_empty_agenda_is_an_empty_list_not_an_error() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customOk("""{"Mesi":{}}"""))

        assertEquals(DataResult.Success(BookingOutcome.Done(emptyList<BookingOption>())), env.booking.months(BOOKING_CHOICE))
    }

    @Test
    fun every_read_works_with_both_write_switches_off() = guarded {
        val env = WriteEnv(booking = false, device = false)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetElencoTipiPrelievo"), typesReply("x" to 1))

        assertEquals(1, env.booking.donationTypes().done().size)
        assertEquals(emptyList(), env.writeRequests)
    }

    // ======================================================================================
    // "A booking already exists": a normal outcome [RF6]
    // ======================================================================================

    @Test
    fun pipe_error_is_Success_AlreadyExists_not_a_Failure() = guarded {
        // `MethodOR.Error` with a `|` is the machine format CODE|text|yyyyMMdd|section|number|days.
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetElencoTipiPrelievo"), customMethodError(EXISTING_ERROR))

        val result = env.booking.donationTypes()

        val outcome = assertIs<BookingOutcome.AlreadyExists>(assertIs<DataResult.Success<BookingOutcome<List<BookingOption>>>>(result).value)
        assertEquals(ExistingBookingCode.MOBILE, outcome.booking.code)
        assertEquals(LocalDate.of(2027, 1, 15), outcome.booking.date)
        assertEquals(BookingKey("12", "77"), outcome.booking.key)
        assertEquals(3, outcome.booking.cancellationLimitDays)
    }

    @Test
    fun pipe_error_is_AlreadyExists_for_every_read_of_the_wizard() = guarded {
        val reads = listOf<Pair<String, suspend (WriteEnv) -> DataResult<*>>>(
            "GetElencoTipiPrelievo" to { it.booking.donationTypes() },
            "GetElencoSediPrelievo" to { it.booking.places() },
            "GetMesiPerDonazione" to { it.booking.months(BOOKING_CHOICE) },
            "GetSettimanePerDonazione" to { it.booking.weeks(BOOKING_CHOICE, BookingId.of("1")) },
            "GetGiorniPerDonazione" to { it.booking.days(BOOKING_CHOICE, BookingWeek("w", TODAY, TODAY)) },
            "GetFasceOrariePerDonazione" to { it.booking.timeSlots(BOOKING_CHOICE, BOOKING_DAY) },
        )
        for ((method, read) in reads) {
            val env = WriteEnv()
            env.read.warmUp()
            env.http.enqueue(env.bookingUrl(method), customMethodError(EXISTING_ERROR))

            val result = read(env)

            val value = assertIs<DataResult.Success<*>>(result, method).value
            assertIs<BookingOutcome.AlreadyExists>(value, method)
        }
    }

    @Test
    fun the_AlreadyExists_outcome_prints_nothing_of_the_booking() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customMethodError("ESISTEPROPOSTA|Proposta $TRAP|20270115|12|77|3"))

        val result = env.booking.months(BOOKING_CHOICE)
        val outcome = assertIs<DataResult.Success<*>>(result).value

        assertEquals("DataResult.Success(***)", result.toString())
        val text = outcome.toString()
        for (secret in listOf(TRAP, "20270115", "Proposta")) assertFalse(secret in text, "the outcome prints '$secret': $text")
        assertTrue("ExistingBooking(***)" in text, text)
    }

    @Test
    fun error_without_pipe_is_ServerMessage() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customMethodError(SERVER_TEXT))

        assertEquals(DataResult.Failure(DataError.ServerMessage(SERVER_TEXT)), env.booking.months(BOOKING_CHOICE))
    }

    // ======================================================================================
    // The booking that exists, and whether it can be changed
    // ======================================================================================

    @Test
    fun existingBooking_reads_the_state_of_the_target() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetPrenotazioneInfo"), customOk("""{"Messaggio":"ESISTEPROPOSTA|Hai una proposta|20270115|12|77|3"}"""))

        val booking = assertNotNull((env.booking.existingBooking(BOOKING_TARGET) as DataResult.Success).value)

        assertEquals(ExistingBookingCode.PROPOSAL, booking.code)
        assertEquals(LocalDate.of(2027, 1, 15), booking.date)
        val sent = sentTo(env, "GetPrenotazioneInfo")
        assertEquals(JsonPrimitive(true), sent["MobilePrenotazione"])
        assertEquals(JsonPrimitive("12"), sent["IDSezione"])
        assertEquals(JsonPrimitive("77"), sent["Numero"])
    }

    @Test
    fun existingBooking_returns_null_for_blank_message() = guarded {
        for (reply in listOf(customOk("""{"Messaggio":""}"""), customOk("""{"Messaggio":"   "}"""), customOk("{}"), customOk("""{"Messaggio":null}"""))) {
            val env = WriteEnv()
            env.read.warmUp()
            env.http.enqueue(env.bookingUrl("GetPrenotazioneInfo"), reply)

            assertEquals(DataResult.Success(null), env.booking.existingBooking(BOOKING_TARGET), reply)
        }
    }

    @Test
    fun existingBooking_with_a_pipe_error_is_the_booking_not_a_failure() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetPrenotazioneInfo"), customMethodError(EXISTING_ERROR))

        val booking = assertNotNull((env.booking.existingBooking(BOOKING_TARGET) as DataResult.Success).value)

        assertEquals(ExistingBookingCode.MOBILE, booking.code)
    }

    private fun existing(code: ExistingBookingCode, date: LocalDate?, limit: Int? = null) =
        ExistingBooking(code, code.name, null, date, BookingKey("12", "77"), limit)

    private val flags = mapOf(
        "ConsentiCancellazioneDaUtente" to "1",
        "GiorniLimiteAnticipoCancellazioneAppuntamentoAferesi" to "5",
        "TestoAvvisoUtenteRaggiuntoLimiteCancellazioneAppuntamentoAferesi" to "Avviso del centro",
    )

    @Test
    fun changeDecision_uses_the_cached_handshake_flags_and_clock() = guarded {
        // Today 2026-12-19, limit 5 days (from the handshake): Allowed far away, TooLate close, NotAllowed without consent.
        val allowedEnv = WriteEnv(today = TODAY)
        allowedEnv.read.warmUp(handshakeReply(flags = flags))
        val tooLateEnv = WriteEnv(today = TODAY)
        tooLateEnv.read.warmUp(handshakeReply(flags = flags))
        val noConsentEnv = WriteEnv(today = TODAY)
        noConsentEnv.read.warmUp(handshakeReply(flags = flags - "ConsentiCancellazioneDaUtente"))

        assertEquals(
            DataResult.Success(BookingChangeDecision.Allowed),
            allowedEnv.booking.changeDecision(existing(ExistingBookingCode.MOBILE, TODAY.plusDays(10))),
        )
        assertEquals(
            DataResult.Success(BookingChangeDecision.TooLate(5, "Avviso del centro")),
            tooLateEnv.booking.changeDecision(existing(ExistingBookingCode.MOBILE, TODAY.plusDays(2))),
        )
        assertEquals(
            DataResult.Success(BookingChangeDecision.NotAllowed),
            noConsentEnv.booking.changeDecision(existing(ExistingBookingCode.MOBILE, TODAY.plusDays(10))),
        )
        for (env in listOf(allowedEnv, tooLateEnv, noConsentEnv)) {
            assertEquals(emptyList(), env.read.requestsSinceWarmUp, "the decision uses the cached handshake: no request")
        }
    }

    @Test
    fun changeDecision_depends_on_today_of_the_injected_clock() = guarded {
        val booking = existing(ExistingBookingCode.MOBILE, LocalDate.of(2027, 1, 10))
        val cases = listOf(
            LocalDate.of(2026, 12, 19) to BookingChangeDecision.Allowed, // 22 days
            LocalDate.of(2027, 1, 5) to BookingChangeDecision.Allowed, // exactly the limit
            LocalDate.of(2027, 1, 6) to BookingChangeDecision.TooLate(5, "Avviso del centro"), // 4 days
            LocalDate.of(2027, 1, 12) to BookingChangeDecision.TooLate(5, "Avviso del centro"), // in the past
        )
        for ((today, expected) in cases) {
            val env = WriteEnv(today = today)
            env.read.warmUp(handshakeReply(flags = flags))

            assertEquals(DataResult.Success(expected), env.booking.changeDecision(booking), "today = $today")
        }
    }

    @Test
    fun changeDecision_uses_the_limit_of_the_booking_before_the_one_of_the_province() = guarded {
        val env = WriteEnv(today = TODAY)
        env.read.warmUp(handshakeReply(flags = flags))

        // 3 days away: too late with the province limit (5), allowed with the limit of the booking (2).
        val result = env.booking.changeDecision(existing(ExistingBookingCode.MOBILE, TODAY.plusDays(3), limit = 2))

        assertEquals(DataResult.Success(BookingChangeDecision.Allowed), result)
    }

    @Test
    fun changeDecision_asks_the_handshake_again_when_the_cache_has_expired() = guarded {
        val env = WriteEnv(today = TODAY)
        env.read.warmUp(handshakeReply(flags = flags))
        env.read.clock.advance(Duration.ofHours(2))
        env.read.enqueueHandshake(handshakeReply(flags = flags - "ConsentiCancellazioneDaUtente"))

        val result = env.booking.changeDecision(existing(ExistingBookingCode.MOBILE, TODAY.plusDays(10)))

        assertEquals(DataResult.Success(BookingChangeDecision.NotAllowed), result)
        assertEquals(listOf(env.read.handshakeUrl), env.read.requestsSinceWarmUp.map { it.url })
    }

    @Test
    fun changeDecision_of_a_disabled_province_is_the_failure_of_the_check() = guarded {
        val env = WriteEnv(today = TODAY)
        env.read.enqueueHandshake(handshakeReply(provinceStatus = "0"))

        assertEquals(
            DataResult.Failure(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED)),
            env.booking.changeDecision(existing(ExistingBookingCode.MOBILE, TODAY.plusDays(10))),
        )
    }

    // ======================================================================================
    // Failures
    // ======================================================================================

    @Test
    fun credentials_rejected_is_SessionExpired_not_a_booking_state() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        val url = env.bookingUrl("GetMesiPerDonazione")
        env.http.enqueue(url, customLoginRejected(SERVER_TEXT))
        env.read.enqueueTimestamp()
        env.http.enqueue(url, customLoginRejected(SERVER_TEXT))

        assertEquals(DataResult.Failure(DataError.SessionExpired(SERVER_TEXT)), env.booking.months(BOOKING_CHOICE))
        assertEquals(2, env.http.callsTo(url).size, "the one retry of the client, never a third try")
        assertEquals(listOf(url, env.read.timestampUrl, url), env.read.requestsSinceWarmUp.map { it.url })
    }

    @Test
    fun unreadable_calendar_is_ProtocolChanged() = guarded {
        // A map that is not empty but has no readable entry: not "an empty agenda", the contract changed.
        val env = WriteEnv()
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customOk("""{"Mesi":{"a":null,"b":{"x":1}}}"""))
        env.http.enqueue(env.bookingUrl("GetGiorniPerDonazione"), customOk("""{"Giorni":{"a":"not a date"}}"""))
        env.http.enqueue(env.bookingUrl("GetFasceOrariePerDonazione"), customOk("""{"FasceOrarie":{"a":"4|21"}}"""))

        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.booking.months(BOOKING_CHOICE))
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.booking.days(BOOKING_CHOICE, BookingWeek("w", TODAY, TODAY)))
        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.booking.timeSlots(BOOKING_CHOICE, BOOKING_DAY))
    }

    @Test
    fun transport_failures_of_a_read_are_the_usual_errors() = guarded {
        val cases = listOf(
            TransportException(null, "https://example.test/avis/x") to DataError.Offline,
            TransportException(503, "https://example.test/avis/x") to DataError.ServerUnavailable(503),
        )
        for ((failure, expected) in cases) {
            val env = WriteEnv()
            env.read.warmUp()
            env.http.enqueueFailure(env.bookingUrl("GetMesiPerDonazione"), failure)

            assertEquals(DataResult.Failure(expected), env.booking.months(BOOKING_CHOICE))
            assertEquals(1, env.http.callsTo(env.bookingUrl("GetMesiPerDonazione")).size, "a read is not retried by the repository")
        }
    }

    @Test
    fun no_session_is_NotLoggedIn_without_any_request_for_every_method() = guarded {
        val env = WriteEnv(store = InMemorySessionStore())
        val results = listOf(
            env.booking.donationTypes(),
            env.booking.places(),
            env.booking.months(BOOKING_CHOICE),
            env.booking.weeks(BOOKING_CHOICE, BookingId.of("1")),
            env.booking.days(BOOKING_CHOICE, BookingWeek("w", TODAY, TODAY)),
            env.booking.timeSlots(BOOKING_CHOICE, BOOKING_DAY),
            env.booking.existingBooking(BOOKING_TARGET),
            env.booking.changeDecision(existing(ExistingBookingCode.MOBILE, TODAY)),
        )

        for (result in results) assertEquals(DataResult.Failure(DataError.NotLoggedIn), result)
        assertEquals(0, env.http.calls.size, "not even the handshake")
    }

    @Test
    fun cancelling_a_read_is_not_a_failure_and_the_next_call_works() = guarded {
        val env = WriteEnv()
        env.read.warmUp()
        val url = env.bookingUrl("GetMesiPerDonazione")
        val gate = env.http.enqueueGated(url, customOk("""{"Mesi":{"a":"1"}}"""))
        var outcome: DataResult<*>? = null

        val job = backgroundScope.launch { outcome = env.booking.months(BOOKING_CHOICE) }
        runCurrent()
        assertEquals(1, env.http.callsTo(url).size, "the request is in flight")
        job.cancel()
        gate.open()
        advanceUntilIdle()

        assertNull(outcome, "a cancelled caller is not handed a Failure")
        env.http.enqueue(url, customOk("""{"Mesi":{"a":"1"}}"""))
        assertEquals(1, env.booking.months(BOOKING_CHOICE).done().size)
    }

    // ======================================================================================
    // Privacy and surface
    // ======================================================================================

    @Test
    fun the_repository_prints_nothing_and_holds_no_text() {
        val fields = instanceFields(BookingRepository::class.java).map { it.type }.toSet()
        assertEquals(
            setOf(SignedAccess::class.java, DataConfig::class.java, Clock::class.java, ZoneId::class.java, Mutex::class.java),
            fields,
            "collaborators and the write lock: no text, no data",
        )
        assertEquals(5, instanceFields(BookingRepository::class.java).size)
    }

    @Test
    fun the_public_surface_is_ten_suspend_functions_returning_DataResult() {
        val methods = publicApiMethods(BookingRepository::class.java)
        assertEquals(
            listOf("book", "cancel", "changeDecision", "days", "donationTypes", "existingBooking", "months", "places", "timeSlots", "weeks"),
            methods.map { it.name },
        )
        for (method in methods) {
            assertTrue(isSuspend(method), method.name)
            assertEquals(DataResult::class.java, rawClass(suspendResultType(method)), method.name)
        }
    }
}
