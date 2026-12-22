package dev.avisnet.next.app

import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.BookingConfirmation
import dev.avisnet.next.protocol.BookingStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val backend = FakeBackend()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun model() = AppModel(backend, CoroutineScope(dispatcher), { secure }, { now })

    private fun signedIn(): Pair<AppModel, DonorModel> {
        backend.onCurrentProvince = { DataResult.Success(Samples.province) }
        val model = model()
        return model to assertIs<Root.SignedIn>(model.root.value).donor
    }

    private var secure = true
    private var now = 0L

    private fun AppModel.awayFor(millis: Long) {
        left()
        now += millis
        returned()
    }

    @Test fun a_saved_session_starts_locked_only_if_the_phone_has_a_lock() {
        assertTrue(signedIn().first.locked)
        secure = false
        assertFalse(signedIn().first.locked)
    }

    @Test fun it_locks_again_after_a_while_in_the_background() {
        val model = signedIn().first
        model.unlocked()
        model.awayFor(LOCK_AFTER_MILLIS - 1)
        assertFalse(model.locked)
        model.returned()
        assertFalse(model.locked)
        model.awayFor(LOCK_AFTER_MILLIS)
        assertTrue(model.locked)
        // Un ritorno veloce, come quello dalla conferma annullata, non sblocca.
        model.awayFor(1)
        assertTrue(model.locked)
    }

    @Test fun a_slow_confirmation_is_not_undone_by_the_return() {
        val model = signedIn().first
        model.left()
        now += LOCK_AFTER_MILLIS
        model.unlocked()
        model.returned()
        assertFalse(model.locked)
    }

    @Test fun a_confirmation_that_comes_while_starting_counts() {
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        backend.onCurrentProvince = { hold.await(); DataResult.Success(Samples.province) }
        val model = model()
        model.unlocked()
        hold.complete(Unit)
        assertIs<Root.SignedIn>(model.root.value)
        assertFalse(model.locked)
        model.awayFor(LOCK_AFTER_MILLIS)
        assertTrue(model.locked)
    }

    @Test fun a_new_login_is_not_locked() {
        val (model, donor) = signedIn()
        assertTrue(model.locked)
        backend.onCard = { DataResult.Failure(DataError.SessionExpired(null)) }
        donor.card.refresh()
        val access = assertIs<Root.SignedOut>(model.root.value).access
        model.awayFor(LOCK_AFTER_MILLIS)
        access.editContact("3331234567")
        access.editPin("12345")
        access.login()
        assertIs<Root.SignedIn>(model.root.value)
        assertFalse(model.locked)
    }

    @Test fun without_a_session_it_starts_from_the_access() {
        val out = assertIs<Root.SignedOut>(model().root.value)
        assertEquals(null, out.access.expired)
    }

    @Test fun an_expired_session_goes_to_the_pin_of_the_same_province() {
        val (model, donor) = signedIn()
        backend.onCard = { DataResult.Failure(DataError.SessionExpired("PIN scaduto")) }
        donor.card.refresh()
        val out = assertIs<Root.SignedOut>(model.root.value)
        assertEquals(Samples.province, out.access.expired)
        assertIs<DataError.SessionExpired>(out.access.reason)
    }

    @Test fun a_network_error_stays_on_the_screen_and_keeps_the_old_value() {
        val (model, donor) = signedIn()
        donor.card.ensure()
        val before = donor.card.state.value.value
        backend.onCard = { DataResult.Failure(DataError.Offline) }
        donor.card.refresh()
        assertIs<Root.SignedIn>(model.root.value)
        assertSame(before, donor.card.state.value.value)
        assertEquals(DataError.Offline, donor.card.state.value.error)
    }

    @Test fun a_failed_logout_stays_in_and_can_be_repeated() {
        val (model, _) = signedIn()
        backend.onLogout = { DataResult.Failure(DataError.Unknown("IOException")) }
        model.logout()
        assertIs<Root.SignedIn>(model.root.value)
        assertEquals(LogoutState.FAILED, model.logoutState.value)
        backend.onLogout = { DataResult.Success(Unit) }
        model.logout()
        assertIs<Root.SignedOut>(model.root.value)
        assertEquals(LogoutState.IDLE, model.logoutState.value)
    }

    @Test fun after_a_failed_logout_a_read_does_not_look_like_a_logout() {
        val (model, donor) = signedIn()
        backend.onLogout = { DataResult.Failure(DataError.Unknown("IOException")) }
        model.logout()
        backend.onCard = { DataResult.Failure(DataError.NotLoggedIn) }
        donor.card.refresh()
        assertIs<Root.SignedIn>(model.root.value)
        assertEquals(LogoutState.FAILED, model.logoutState.value)
    }

    @Test fun a_new_screen_waits_for_the_login_of_the_one_before() {
        val longScope = CoroutineScope(dispatcher)
        val gate = CompletableDeferred<Unit>()
        longScope.launch {
            gate.await()
            backend.onCurrentProvince = { DataResult.Success(Samples.province) }
        }
        val model = AppModel(backend, longScope, { secure }, { now })
        assertEquals(Root.Starting, model.root.value)
        gate.complete(Unit)
        assertIs<Root.SignedIn>(model.root.value)
    }

    @Test fun retry_on_a_block_reads_the_rules_again() {
        val (_, donor) = signedIn()
        backend.onCard = { DataResult.Failure(DataError.UpdateRequired(2000)) }
        donor.card.ensure()
        assertTrue("config(true)" !in backend.calls)
        backend.onCard = { DataResult.Success(Samples.card()) }
        donor.card.refresh()
        assertEquals(listOf("provinces(true)", "config(true)", "card"), backend.calls.takeLast(3))
        assertEquals(null, donor.card.state.value.error)
    }

    @Test fun old_data_are_read_again_when_the_screen_comes_back() {
        var now = 1_000L
        var reads = 0
        val loader = Loader(CoroutineScope(dispatcher), clock = { now }) { DataResult.Success(++reads) }
        loader.ensure()
        now += MAX_AGE_MILLIS
        loader.ensure()
        assertEquals(1, reads)
        now += 1
        loader.ensure()
        assertEquals(2, reads)
    }

    @Test fun a_read_that_ends_after_the_logout_changes_nothing() {
        val (model, donor) = signedIn()
        val gate = CompletableDeferred<Unit>()
        backend.onCard = { gate.await(); DataResult.Success(Samples.card()) }
        donor.card.refresh()
        model.logout()
        val out = model.root.value
        gate.complete(Unit)
        assertSame(out, model.root.value)
        assertEquals(null, donor.card.state.value.value)
    }

    @Test fun a_change_during_a_read_makes_another_one() {
        val (_, donor) = signedIn()
        val gate = CompletableDeferred<Unit>()
        backend.onAppointments = { gate.await(); DataResult.Failure(DataError.Offline) }
        donor.upcoming.refresh()
        donor.booking.refreshAgenda()
        gate.complete(Unit)
        assertEquals(2, backend.calls.count { it.startsWith("appointments") })
    }

    @Test fun a_send_whose_session_expired_is_told_at_the_next_access() {
        val (model, donor) = signedIn()
        val gate = CompletableDeferred<Unit>()
        backend.onBook = { _, _, _ -> gate.await(); done(BookingConfirmation(BookingStatus.CONFIRMED, null)) }
        donor.booking.start()
        donor.booking.pickDay(donor.booking.days!!.first().date)
        donor.booking.pickSlot(donor.booking.slots!!.first())
        donor.booking.toSummary()
        donor.booking.read = true
        donor.booking.confirm()
        backend.onCard = { DataResult.Failure(DataError.SessionExpired(null)) }
        donor.card.refresh()
        assertIs<Root.SignedOut>(model.root.value)
        gate.complete(Unit)
        assertTrue(assertIs<Root.SignedIn>(model().root.value).donor.booking.announce())
    }

    @Test fun ensure_reads_once_and_refresh_is_single_flight() {
        val (_, donor) = signedIn()
        val gate = CompletableDeferred<Unit>()
        backend.onNext = { gate.await(); DataResult.Success(null) }
        donor.next.ensure()
        donor.next.refresh()
        gate.complete(Unit)
        donor.next.ensure()
        assertEquals(1, backend.calls.count { it == "next" })
        assertTrue(donor.next.state.value.loaded)
    }

    @Test fun every_session_has_its_own_model() {
        val (_, first) = signedIn()
        val (_, second) = signedIn()
        assertNotSame(first, second)
    }
}
