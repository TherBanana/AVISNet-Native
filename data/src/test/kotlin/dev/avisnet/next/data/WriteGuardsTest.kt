package dev.avisnet.next.data

import dev.avisnet.next.protocol.AppointmentDirection
import dev.avisnet.next.protocol.BookingChoice
import dev.avisnet.next.protocol.BookingConfirmation
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.BookingStatus
import dev.avisnet.next.protocol.BookingWeek
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.RecordKey
import dev.avisnet.next.protocol.ServerStateChange
import dev.avisnet.next.protocol.TransportException
import java.lang.reflect.Modifier
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The heart of RF6 ("involuntary writes"): `book`, `cancel` and `register` change the state of a real health organisation,
 * so they exist only behind TWO independent run-time switches (both off by default) and the compile-time opt-in
 * `@ServerStateChange`, are never retried, and are unreachable from every read. EVERY test here runs against a `FakeHttp`:
 * no test of this module ever calls a write against a real server.
 */
@OptIn(ExperimentalCoroutinesApi::class, ServerStateChange::class)
class WriteGuardsTest {
    private companion object {
        const val TRAP = "TRAP-7741-WRITE"
        const val SERVER_TEXT = "Testo del server"
        val TODAY: LocalDate = LocalDate.of(2026, 12, 19)
    }

    private fun failureOf(result: DataResult<*>): DataError = (result as? DataResult.Failure)?.error ?: error("expected a failure, got $result")

    /** The three writes, each as a call on the env and the URL it posts to: lets one test cover all of them. */
    private class Write(val name: String, val url: (WriteEnv) -> String, val call: suspend (WriteEnv) -> DataResult<*>, val okReply: String)

    private val writes = listOf(
        Write(
            "book",
            { it.bookingUrl("PrenotaOrario") },
            { it.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT) },
            customOk("""{"MessaggioPrenotazione":true}"""),
        ),
        Write("cancel", { it.bookingUrl("CancellaPrenotazione") }, { it.booking.cancel(BOOKING_TARGET) }, customOk()),
        Write("register", { it.deviceUrl }, { it.devices.register(DEVICE) }, simpleReply(ok = true)),
    )

    // ======================================================================================
    // The switches
    // ======================================================================================

    @Test
    fun writes_are_disabled_by_default_and_send_nothing() = guarded {
        // The default DataConfig, not a config built by the test: the default IS the guarantee.
        val config = DataConfig(READ_TRACKER, READ_INSTALLED)
        assertFalse(config.bookingWritesEnabled)
        assertFalse(config.deviceRegistrationEnabled)
        assertFalse(config.choiceWritesEnabled)
        val store = CountingStore()
        val read = ReadEnv(store)
        val booking = BookingRepository(read.access, config, fixedClock(TODAY))
        val devices = DeviceRepository(read.access, config)

        val results = listOf(
            booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT),
            booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT, replacing = BOOKING_TARGET),
            booking.cancel(BOOKING_TARGET),
            devices.register(DEVICE),
            ChoiceRepository(read.access, config).setPaperReport(true),
            ChoiceRepository(read.access, config).setWaivesMerits(true),
            ChoiceRepository(read.access, config).setAvailability(emptySet(), dev.avisnet.next.protocol.ConvocationType.SMS),
        )

        for (result in results) assertEquals(DataResult.Failure(DataError.WritesDisabled), result)
        assertEquals(0, read.http.calls.size, "not even the handshake or GetTimestamp")
        assertEquals(0, store.loadCount, "not even the session is read")
    }

    @Test
    fun a_switched_off_write_reads_neither_the_session_nor_the_province() = guarded {
        for (write in writes) {
            val store = CountingStore()
            val env = WriteEnv(store = store)

            assertEquals(DataResult.Failure(DataError.WritesDisabled), write.call(env), write.name)
            assertEquals(0, store.loadCount, write.name)
            assertEquals(0, env.http.calls.size, write.name)
        }
    }

    @Test
    fun device_switch_does_not_enable_booking() = guarded {
        // [RF6, F10] the notifications need the push token, which must not switch on real bookings.
        val env = WriteEnv(booking = false, device = true)
        env.read.warmUp()
        env.http.enqueue(env.deviceUrl, simpleReply(ok = true))

        assertEquals(DataResult.Success(Unit), env.devices.register(DEVICE))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT, BOOKING_TARGET))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), env.booking.cancel(BOOKING_TARGET))

        assertEquals(listOf(env.deviceUrl), env.read.requestsSinceWarmUp.map { it.url }, "only SetDeviceID went out")
    }

    @Test
    fun booking_switch_does_not_enable_device_registration() = guarded {
        val env = WriteEnv(booking = true, device = false)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customOk("""{"MessaggioPrenotazione":true}"""))
        env.http.enqueue(env.bookingUrl("CancellaPrenotazione"), customOk())

        assertIs<DataResult.Success<*>>(env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT))
        assertEquals(DataResult.Success(Unit), env.booking.cancel(BOOKING_TARGET))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), env.devices.register(DEVICE))

        assertEquals(
            listOf(env.bookingUrl("PrenotaOrario"), env.bookingUrl("CancellaPrenotazione")),
            env.read.requestsSinceWarmUp.map { it.url },
            "SetDeviceID never went out",
        )
    }

    @Test
    fun both_switches_on_enable_every_write() = guarded {
        val env = WriteEnv(booking = true, device = true)
        env.read.warmUp()
        for (write in writes) env.http.enqueue(write.url(env), write.okReply)

        for (write in writes) assertIs<DataResult.Success<*>>(write.call(env), write.name)

        assertEquals(writes.map { it.url(env) }, env.writeRequests.map { it.url })
    }

    @Test
    fun the_switch_is_read_at_every_call_from_the_config_it_was_built_with() = guarded {
        // The decision is the config of the repository, not a remembered state: a repository built with the switch on works.
        val on = WriteEnv(booking = true)
        val off = WriteEnv(booking = false)
        on.read.warmUp()
        on.http.enqueue(on.bookingUrl("CancellaPrenotazione"), customOk())

        assertEquals(DataResult.Success(Unit), on.booking.cancel(BOOKING_TARGET))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), off.booking.cancel(BOOKING_TARGET))
        assertEquals(0, off.http.calls.size)
    }

    // ======================================================================================
    // book
    // ======================================================================================

    @Test
    fun book_with_writes_enabled_sends_PrenotaOrario_once() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customOk("""{"MessaggioPrenotazione":true}"""))

        val result = env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT)

        val confirmation = (assertIs<DataResult.Success<BookingOutcome<*>>>(result).value as BookingOutcome.Done<*>).value
        assertEquals(BookingStatus.CONFIRMED, (confirmation as BookingConfirmation).status)
        val call = env.read.requestsSinceWarmUp.single()
        assertEquals(env.bookingUrl("PrenotaOrario"), call.url)
        val sent = sentFields(call)
        assertEquals(JsonPrimitive(7), sent["SedeDonatore"])
        assertEquals(JsonPrimitive("1"), sent["TipoDonazione"])
        assertEquals(JsonPrimitive("20261228"), sent["GiornoDonazione"])
        assertEquals(
            mapOf(
                "IDPPFOD" to "678",
                "FasciaOraria" to "10:15",
                "TipoCalendario" to "4",
                "IDSezioneCalendario" to "21",
                "NumeroCalendario" to "345",
                "NumeroMacchina" to "9",
            ),
            listOf("IDPPFOD", "FasciaOraria", "TipoCalendario", "IDSezioneCalendario", "NumeroCalendario", "NumeroMacchina")
                .associateWith { sent.getValue(it).jsonPrimitive.content },
        )
        assertEquals(JsonNull, sent["IDSezione"])
        assertEquals(JsonPrimitive(false), sent["SostituisciPrenotazioneEsistente"])
        assertTrue("Timestamp" in sent, "a signed call")
        assertTrue(sent.getValue("PIN").jsonPrimitive.content != TEST_SALTED, "the saved password never travels as it is on a signed call")
    }

    @Test
    fun book_when_replacing_sends_the_booking_to_replace() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customOk("""{"MessaggioPrenotazione":true}"""))

        env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT, replacing = BOOKING_TARGET)

        val sent = sentFields(env.read.requestsSinceWarmUp.single())
        assertEquals(JsonPrimitive("12"), sent["IDSezione"])
        assertEquals(JsonPrimitive("77"), sent["Numero"])
        assertEquals(JsonPrimitive(true), sent["Proposta"])
        assertEquals(JsonPrimitive(true), sent["SostituisciPrenotazioneEsistente"])
    }

    @Test
    fun book_maps_the_status_and_keeps_the_text_out_of_the_result_toString() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customOk("""{"MessaggioPrenotazione":"Confermata $TRAP"}"""))
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customOk("""{"MessaggioPrenotazione":false}"""))

        val confirmed = env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT)
        val proposal = env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT)

        val done = (assertIs<DataResult.Success<BookingOutcome<*>>>(confirmed).value as BookingOutcome.Done<*>).value
        assertEquals(BookingStatus.CONFIRMED, (done as BookingConfirmation).status)
        assertEquals("Confermata $TRAP", done.serverMessage, "the text is there for the screen")
        assertFalse(TRAP in confirmed.toString(), confirmed.toString())
        val proposalValue = (assertIs<DataResult.Success<BookingOutcome<*>>>(proposal).value as BookingOutcome.Done<*>).value
        assertEquals(BookingStatus.PROPOSAL, (proposalValue as BookingConfirmation).status)
    }

    @Test
    fun book_pipe_error_is_AlreadyExists() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customMethodError(EXISTING_ERROR))

        val result = env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT)

        val outcome = assertIs<BookingOutcome.AlreadyExists>(assertIs<DataResult.Success<BookingOutcome<*>>>(result).value)
        assertEquals(ExistingBookingCode.MOBILE, outcome.booking.code)
        assertEquals(1, env.writeRequests.size)
    }

    @Test
    fun book_error_without_pipe_is_ServerMessage_and_is_not_retried() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customMethodError(SERVER_TEXT))

        assertEquals(DataResult.Failure(DataError.ServerMessage(SERVER_TEXT)), env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT))
        assertEquals(1, env.writeRequests.size)
    }

    @Test
    fun book_with_an_unreadable_reply_is_ProtocolChanged_and_is_not_retried() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), "not an envelope")

        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT))
        assertEquals(1, env.writeRequests.size)
    }

    @Test
    fun a_write_rejected_for_the_credentials_is_SessionExpired_after_exactly_one_post() = guarded {
        for (method in listOf("PrenotaOrario", "CancellaPrenotazione")) {
            val env = WriteEnv(booking = true)
            env.read.warmUp()
            val url = env.bookingUrl(method)
            env.http.enqueue(url, customLoginRejected(SERVER_TEXT))
            // A second sending would find these: they must stay unused.
            env.read.enqueueTimestamp()
            env.http.enqueue(url, customOk("""{"MessaggioPrenotazione":true}"""))

            val result = if (method == "PrenotaOrario") env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT) else env.booking.cancel(BOOKING_TARGET)

            assertEquals(DataResult.Failure(DataError.SessionExpired(SERVER_TEXT)), result, method)
            assertEquals(listOf(url), env.read.requestsSinceWarmUp.map { it.url })
        }
    }

    @Test
    fun a_generic_server_error_on_a_write_is_not_a_refusal() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), """{"d":{"BaseOR":{"OperationOK":false,"Error":"$SERVER_TEXT"},"LoginOR":null,"MethodOR":null}}""")

        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT))
        assertEquals(1, env.writeRequests.size)
    }

    // ======================================================================================
    // No automatic retry after the request left [RF6]
    // ======================================================================================

    @Test
    fun a_transport_failure_after_the_send_is_never_retried_by_any_write() = guarded {
        val failures = listOf(
            TransportException(null, "https://example.test/avis/x", TransportFailure(TransportFailureKind.TIMEOUT)) to DataError.Timeout,
            TransportException(null, "https://example.test/avis/x", TransportFailure(TransportFailureKind.NETWORK)) to DataError.Offline,
            TransportException(null, "https://example.test/avis/x") to DataError.Offline,
            TransportException(500, "https://example.test/avis/x", TransportFailure(TransportFailureKind.HTTP_STATUS)) to DataError.ServerUnavailable(500),
            TransportException(503, "https://example.test/avis/x") to DataError.ServerUnavailable(503),
        )
        for (write in writes) {
            for ((failure, expected) in failures) {
                val env = WriteEnv(booking = true, device = true)
                env.read.warmUp()
                env.http.enqueueFailure(write.url(env), failure)

                assertEquals(DataResult.Failure(expected), write.call(env), "${write.name}: $expected")

                assertEquals(1, env.http.callsTo(write.url(env)).size, "${write.name}: the write is sent ONCE, whatever the failure")
                assertEquals(1, env.read.requestsSinceWarmUp.size, "${write.name}: nothing else is sent after the failure")
            }
        }
    }

    @Test
    fun a_cancelled_write_is_not_resent_and_is_not_a_failure() = guarded {
        for (write in writes) {
            val env = WriteEnv(booking = true, device = true)
            env.read.warmUp()
            val gate = env.http.enqueueGated(write.url(env), write.okReply)
            var outcome: DataResult<*>? = null

            val job = backgroundScope.launch { outcome = write.call(env) }
            runCurrent()
            assertEquals(1, env.http.callsTo(write.url(env)).size, "${write.name}: in flight")
            job.cancel()
            gate.open()
            advanceUntilIdle()

            assertNull(outcome, "${write.name}: a cancelled caller is not handed a Failure")
            assertEquals(1, env.http.callsTo(write.url(env)).size, "${write.name}: the cancelled write is never sent again")
        }
    }

    @Test
    fun a_write_without_session_is_NotLoggedIn_even_with_the_switch_on() = guarded {
        for (write in writes) {
            val env = WriteEnv(store = InMemorySessionStore(), booking = true, device = true)

            assertEquals(DataResult.Failure(DataError.NotLoggedIn), write.call(env), write.name)
            assertEquals(0, env.http.calls.size, "${write.name}: not even the handshake")
        }
    }

    @Test
    fun a_write_to_a_disabled_province_is_not_sent() = guarded {
        for (write in writes) {
            val env = WriteEnv(booking = true, device = true)
            env.read.enqueueHandshake(handshakeReply(provinceStatus = "0"))

            assertEquals(
                DataResult.Failure(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED)),
                write.call(env),
                write.name,
            )
            assertEquals(emptyList(), env.writeRequests, write.name)
        }
    }

    // ======================================================================================
    // cancel
    // ======================================================================================

    @Test
    fun cancel_sends_CancellaPrenotazione_once_with_the_key() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("CancellaPrenotazione"), customOk())

        assertEquals(DataResult.Success(Unit), env.booking.cancel(BOOKING_TARGET))

        val call = env.read.requestsSinceWarmUp.single()
        assertEquals(env.bookingUrl("CancellaPrenotazione"), call.url)
        val sent = sentFields(call)
        assertEquals(JsonPrimitive("12"), sent["IDSezione"])
        assertEquals(JsonPrimitive("77"), sent["Numero"])
        assertEquals(JsonPrimitive(true), sent["Proposta"])
    }

    @Test
    fun cancel_error_without_pipe_is_ServerMessage_with_the_text() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("CancellaPrenotazione"), customMethodError(SERVER_TEXT))

        assertEquals(DataResult.Failure(DataError.ServerMessage(SERVER_TEXT)), env.booking.cancel(BOOKING_TARGET))
    }

    @Test
    fun cancel_error_with_pipe_does_not_leak_the_server_text() = guarded {
        // The machine format carries the date and the keys of the booking: `Application(null)`, no text at all.
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("CancellaPrenotazione"), customMethodError("ESISTEPRENOTAZIONEMOBILE|Testo $TRAP|20270115|12|77|3"))

        val result = env.booking.cancel(BOOKING_TARGET)

        assertEquals(DataResult.Failure(DataError.ServerMessage(null)), result)
        val text = result.toString()
        for (secret in listOf(TRAP, "Testo", "20270115", "ESISTE", "|")) assertFalse(secret in text, "the result prints '$secret': $text")
        assertEquals("Failure(error=ServerMessage(***))", text)
    }

    // ======================================================================================
    // register (dialect B)
    // ======================================================================================

    @Test
    fun register_sends_SetDeviceID_dialect_B_without_timestamp_or_calibration() = guarded {
        // Not even `warmUp`: the clock is NOT calibrated and the call must not calibrate it.
        val env = WriteEnv(device = true)
        env.read.enqueueHandshake()
        env.http.enqueue(env.deviceUrl, simpleReply(ok = true))

        assertEquals(DataResult.Success(Unit), env.devices.register(DEVICE))

        assertEquals(listOf(env.read.handshakeUrl, env.deviceUrl), env.http.calls.map { it.url }, "the handshake of the check, then SetDeviceID: no GetTimestamp")
        val sent = sentFields(env.http.callsTo(env.deviceUrl).single())
        assertFalse("Timestamp" in sent, "dialect B has no timestamp")
        assertEquals(TEST_SALTED, sent.getValue("PIN").jsonPrimitive.content, "the saved password as it is (dialect B)")
        assertEquals(DEVICE_TOKEN, sent.getValue("IDDevice").jsonPrimitive.content)
        assertEquals(DEVICE_INSTALLATION, sent.getValue("UUID").jsonPrimitive.content)
        assertEquals(JsonPrimitive(2), sent["DeviceType"])
        assertEquals(JsonPrimitive("12"), sent["IDSezione"])
    }

    // ======================================================================================
    // One write at a time (single-flight) [review I1]
    // ======================================================================================

    private fun write(name: String) = writes.single { it.name == name }

    /**
     * [first] is held in flight by a gate; [second] is then called. It must come back at once with `AlreadyInProgress`,
     * without sending anything and without even reading the session. Afterwards the first one completes normally and the
     * lock is free again (a third call works).
     */
    private fun assertSecondTapIsRefused(first: Write, second: Write) = guarded {
        val store = CountingStore()
        val env = WriteEnv(store = store, booking = true, device = true)
        env.read.warmUp()
        val gate = env.http.enqueueGated(first.url(env), first.okReply)
        env.http.enqueue(second.url(env), second.okReply)
        val label = "${first.name} then ${second.name}"

        val running = async { first.call(env) }
        runCurrent()
        assertEquals(1, env.http.callsTo(first.url(env)).size, "$label: the first is in flight")
        val loadsWhileRunning = store.loadCount
        val sentWhileRunning = env.http.calls.size

        val refused = async { second.call(env) }
        runCurrent()
        assertTrue(refused.isCompleted, "$label: the second does not wait for the first")
        assertEquals(DataResult.Failure(DataError.AlreadyInProgress), refused.await(), label)
        assertEquals(sentWhileRunning, env.http.calls.size, "$label: the refused call sent nothing")
        assertEquals(loadsWhileRunning, store.loadCount, "$label: the refused call did not even read the session")

        gate.open()
        runCurrent()
        assertIs<DataResult.Success<*>>(running.await(), "$label: the first one is not disturbed")
        assertEquals(1, env.http.callsTo(first.url(env)).size, label)

        // The lock is free again: the third call goes through (the reply queued for the second is still there).
        assertIs<DataResult.Success<*>>(second.call(env), "$label: after the first one the lock is free")
    }

    @Test
    fun a_second_book_while_a_book_runs_is_AlreadyInProgress() = assertSecondTapIsRefused(write("book"), write("book"))

    @Test
    fun a_cancel_while_a_book_runs_is_AlreadyInProgress() = assertSecondTapIsRefused(write("book"), write("cancel"))

    @Test
    fun a_book_while_a_cancel_runs_is_AlreadyInProgress() = assertSecondTapIsRefused(write("cancel"), write("book"))

    @Test
    fun a_second_cancel_while_a_cancel_runs_is_AlreadyInProgress() = assertSecondTapIsRefused(write("cancel"), write("cancel"))

    @Test
    fun a_second_register_while_a_register_runs_is_AlreadyInProgress() = assertSecondTapIsRefused(write("register"), write("register"))

    @Test
    fun registering_the_device_does_not_block_a_booking_and_vice_versa() = guarded {
        // Ruling T8-R13: ONE lock for the booking changes, its own lock for the device token (a different resource).
        for ((first, second) in listOf(write("book") to write("register"), write("register") to write("cancel"))) {
            val env = WriteEnv(booking = true, device = true)
            env.read.warmUp()
            val gate = env.http.enqueueGated(first.url(env), first.okReply)
            env.http.enqueue(second.url(env), second.okReply)

            val running = async { first.call(env) }
            runCurrent()
            val other = async { second.call(env) }
            runCurrent()

            assertTrue(other.isCompleted, "${first.name} then ${second.name}")
            assertIs<DataResult.Success<*>>(other.await(), "${first.name} then ${second.name}: not refused")
            gate.open()
            runCurrent()
            assertIs<DataResult.Success<*>>(running.await())
        }
    }

    @Test
    fun a_cancelled_write_frees_the_lock() = guarded {
        // The release is in a `finally`: a caller that leaves the screen must not leave every later booking refused.
        for (write in writes) {
            val env = WriteEnv(booking = true, device = true)
            env.read.warmUp()
            val gate = env.http.enqueueGated(write.url(env), write.okReply)
            val job = launch { write.call(env) }
            runCurrent()
            assertEquals(1, env.http.callsTo(write.url(env)).size, "${write.name}: in flight")

            job.cancel()
            gate.open()
            runCurrent()
            env.http.enqueue(write.url(env), write.okReply)

            assertIs<DataResult.Success<*>>(write.call(env), "${write.name}: the lock was released by the cancellation")
        }
    }

    @Test
    fun a_failed_write_frees_the_lock() = guarded {
        for (write in writes) {
            val env = WriteEnv(booking = true, device = true)
            env.read.warmUp()
            env.http.enqueueFailure(write.url(env), TransportException(null, "https://example.test/avis/x", TransportFailure(TransportFailureKind.NETWORK)))
            env.http.enqueue(write.url(env), write.okReply)

            assertEquals(DataResult.Failure(DataError.Offline), write.call(env), write.name)

            assertIs<DataResult.Success<*>>(write.call(env), "${write.name}: a failure released the lock")
        }
    }

    // ======================================================================================
    // No read reaches a write [RF6]
    // ======================================================================================

    @Test
    fun read_repositories_never_reach_write_endpoints() = guarded {
        // Both switches ON: if a read could reach a write, nothing but the code would stop it.
        val http = FakeHttp()
        http.fallback = { url ->
            when {
                url.startsWith(READ_TRACKER) -> trackerJson(provinces = listOf(trackerProvince(root = READ_ROOT)))
                url.endsWith("/Handshake") -> handshakeReply()
                url.endsWith("/GetTimestamp") -> timestampReply()
                "/$BOOKING_SERVICE.asmx/" in url -> customOk("{}")
                url.endsWith("/GetEntitiesCount") -> entityOk("0")
                url.endsWith("/SetDeviceID") -> simpleReply(ok = true)
                else -> entityOk("[]")
            }
        }
        val layer = DataLayer(
            DataConfig(READ_TRACKER, READ_INSTALLED, bookingWritesEnabled = true, deviceRegistrationEnabled = true, choiceWritesEnabled = true),
            http,
            InMemorySessionStore(readSession()),
            fixedClock(TODAY),
        )
        val province = Province(id = "12", name = "Avis Test", localizedNames = emptyMap(), webServiceRoot = READ_ROOT, licenseStatus = 1)
        val choice = BookingChoice(BookingId.of("7", true), BookingId.of("1"))
        val existing = ExistingBooking(ExistingBookingCode.MOBILE, "ESISTEPRENOTAZIONEMOBILE", null, TODAY, null, null)

        // EVERY read of EVERY repository (the session ones included).
        layer.provinces.tracker()
        layer.provinces.select(province)
        layer.provinces.config(READ_PROVINCE)
        layer.auth.currentSession()
        layer.donor.tesserino()
        layer.appointments.page(AppointmentDirection.UPCOMING)
        layer.appointments.page(AppointmentDirection.PAST)
        layer.appointments.next()
        layer.donations.page()
        layer.donations.latest()
        layer.donations.detail(RecordKey(12, 902))
        layer.notifications.recent()
        layer.booking.donationTypes()
        layer.booking.places()
        layer.booking.months(choice)
        layer.booking.weeks(choice, BookingId.of("202612"))
        layer.booking.days(choice, BookingWeek("w", TODAY, TODAY))
        layer.booking.timeSlots(choice, BOOKING_DAY)
        layer.booking.existingBooking(BOOKING_TARGET)
        layer.booking.changeDecision(existing)

        val urls = http.calls.map { it.url }
        for (method in WriteEnv.WRITE_METHODS) assertTrue(urls.none { it.endsWith("/$method") }, "a read reached $method")
        assertTrue(urls.none { "Language" in it }, "a read reached a language call")
        // Not vacuous: the reads really ran.
        for (expected in listOf(
            "Handshake", "GetTimestamp", "DonatoreWS.asmx/GetEntities", "DonatoreAppuntamentoWS.asmx/GetEntitiesCount",
            "DonatoreAppuntamentoWS.asmx/GetEntities", "DonazioneWS.asmx/GetEntitiesCount", "DonazioneWS.asmx/GetEntities",
            "MobileNotificaWS.asmx/GetEntities", "GetElencoTipiPrelievo", "GetElencoSediPrelievo", "GetMesiPerDonazione",
            "GetSettimanePerDonazione", "GetGiorniPerDonazione", "GetFasceOrariePerDonazione", "GetPrenotazioneInfo",
        )) {
            assertTrue(urls.any { it.endsWith(expected) }, "the read $expected did not run: $urls")
        }
        assertTrue(http.calls.any { it.method == "GET" && it.url.startsWith(READ_TRACKER) }, "the tracker was read")
    }

    // ======================================================================================
    // The opt-in annotation: reflection (F7)
    // ======================================================================================

    private val repositoryClasses: List<Class<*>> = listOf(
        BookingRepository::class.java,
        DeviceRepository::class.java,
        ChoiceRepository::class.java,
        DonorRepository::class.java,
        AppointmentRepository::class.java,
        DonationRepository::class.java,
        ExamRepository::class.java,
        MembershipRepository::class.java,
        FormRepository::class.java,
        NotificationRepository::class.java,
        AuthRepository::class.java,
        ProvinceRepository::class.java,
    )

    /** The public methods of [cls] that carry the opt-in. */
    private fun optInMethods(cls: Class<*>): List<String> =
        publicApiMethods(cls).filter { it.isAnnotationPresent(ServerStateChange::class.java) }.map { it.name }

    /** What differs between the methods of [cls] that carry the opt-in and the [expected] ones (empty: all fine). */
    private fun optInViolations(cls: Class<*>, expected: List<String>): List<String> {
        val found = optInMethods(cls)
        return expected.filter { it !in found }.map { "missing on ${it}" } + found.filter { it !in expected }.map { "unexpected on $it" }
    }

    @Test
    fun write_methods_carry_ServerStateChange_and_reads_do_not() {
        val expected = mapOf(
            BookingRepository::class.java to listOf("book", "cancel"),
            DeviceRepository::class.java to listOf("register"),
            ChoiceRepository::class.java to listOf("setAvailability", "setPaperReport", "setWaivesMerits"),
        )
        for (cls in repositoryClasses) {
            assertEquals(emptyList(), optInViolations(cls, expected[cls] ?: emptyList()), cls.simpleName)
        }
        // Not vacuous: the three writes exist as public suspend functions.
        for ((cls, name) in listOf(BookingRepository::class.java to "book", BookingRepository::class.java to "cancel", DeviceRepository::class.java to "register")) {
            assertTrue(publicApiMethods(cls).any { it.name == name && isSuspend(it) }, "$name is missing")
        }
        // Everything else of the booking repository is a read without the opt-in.
        assertEquals(8, publicApiMethods(BookingRepository::class.java).count { !it.isAnnotationPresent(ServerStateChange::class.java) })
    }

    private class FakeRepository {
        @ServerStateChange
        suspend fun book(): DataResult<Unit> = DataResult.Success(Unit)

        @Suppress("unused")
        suspend fun cancel(): DataResult<Unit> = DataResult.Success(Unit)

        @Suppress("unused")
        @ServerStateChange
        suspend fun donationTypes(): DataResult<Unit> = DataResult.Success(Unit)
    }

    @Test
    fun the_opt_in_guard_fails_on_a_fake_class_with_a_missing_and_a_stray_annotation() {
        assertEquals(
            listOf("missing on cancel", "unexpected on donationTypes"),
            optInViolations(FakeRepository::class.java, listOf("book", "cancel")).sorted(),
        )
        assertEquals(emptyList(), optInViolations(FakeRepository::class.java, listOf("book", "donationTypes")))
    }

    private fun languageMentions(cls: Class<*>): List<String> {
        val found = mutableListOf<String>()
        for (method in cls.declaredMethods.filter { Modifier.isPublic(it.modifiers) }) {
            val types = method.genericParameterTypes.map { it.typeName } + method.genericReturnType.typeName
            if ("anguage" in method.name || types.any { "anguage" in it }) found += method.name
        }
        for (field in cls.declaredFields) if ("anguage" in field.name || "anguage" in field.genericType.typeName) found += field.name
        return found
    }

    private class FakeLanguageRepository {
        @Suppress("unused")
        suspend fun getLanguageDonatore(): DataResult<String> = DataResult.Success("it-IT")

        @Suppress("unused")
        val api: dev.avisnet.next.protocol.LanguageApi? = null
    }

    @Test
    fun no_repository_exposes_language_calls() {
        for (cls in repositoryClasses + DataLayer::class.java) {
            assertEquals(emptyList(), languageMentions(cls), "${cls.simpleName} touches the language API")
        }
    }

    @Test
    fun the_language_guard_fails_on_a_fake_class() {
        assertEquals(listOf("api", "getApi", "getLanguageDonatore"), languageMentions(FakeLanguageRepository::class.java).distinct().sorted())
    }

    @Test
    fun the_write_methods_are_the_only_ones_that_can_send_a_write_even_by_name() {
        // A name guard on the public surface: nothing is called book, cancel, register, set or delete but the three writes.
        val suspicious = Regex("""^(book|cancel|register|set|delete|remove|update|save|send|post|put)""", RegexOption.IGNORE_CASE)
        val names = repositoryClasses.flatMap { cls -> publicApiMethods(cls).map { cls.simpleName to it.name } }
            .filter { (_, name) -> suspicious.containsMatchIn(name) }
        assertEquals(setOf("BookingRepository" to "book", "BookingRepository" to "cancel", "DeviceRepository" to "register", "ChoiceRepository" to "setAvailability", "ChoiceRepository" to "setPaperReport", "ChoiceRepository" to "setWaivesMerits"), names.toSet())
    }

    @Test
    fun an_existing_booking_value_does_not_enable_anything() = guarded {
        // `changeDecision` says whether the UI may OFFER "Cancella": it never sends the cancellation by itself.
        val env = WriteEnv(booking = true)
        env.read.warmUp(handshakeReply(flags = mapOf("ConsentiCancellazioneDaUtente" to "1")))

        val decision = env.booking.changeDecision(ExistingBooking(ExistingBookingCode.MOBILE, "x", null, TODAY.plusDays(30), null, null))

        assertIs<DataResult.Success<*>>(decision)
        assertEquals(emptyList(), env.writeRequests)
        assertEquals(emptyList(), env.read.requestsSinceWarmUp)
    }

    @Test
    fun the_booking_id_of_a_number_goes_out_as_a_number_in_a_write() = guarded {
        val env = WriteEnv(booking = true)
        env.read.warmUp()
        env.http.enqueue(env.bookingUrl("PrenotaOrario"), customOk("""{"MessaggioPrenotazione":true}"""))

        env.booking.book(BookingChoice(BookingId.of("7", isNumber = true), BookingId.of("1")), BOOKING_DAY, BOOKING_SLOT)

        val sent = sentFields(env.read.requestsSinceWarmUp.single())
        assertFalse(sent.getValue("SedeDonatore").jsonPrimitive.isString)
        assertTrue(sent.getValue("TipoDonazione").jsonPrimitive.isString)
    }
}
