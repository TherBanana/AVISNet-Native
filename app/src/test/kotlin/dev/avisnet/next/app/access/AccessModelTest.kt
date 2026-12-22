package dev.avisnet.next.app.access

import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.SelectedProvince
import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.PersonalData
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceConfig
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Test

class AccessModelTest {
    private val backend = FakeBackend()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val longScope = CoroutineScope(Dispatchers.Unconfined)
    private var signedIn = 0
    private val modena = Province("5", "Modena", emptyMap(), "https://example.test/mo", 1)
    private val selected = SelectedProvince("5", "https://example.test/mo")

    private fun model(expired: SelectedProvince? = null, reason: DataError? = null) =
        AccessModel(backend, scope, longScope, expired, reason) { signedIn++ }

    private fun atLogin(contact: String = "555 0142", pin: String = "12345") = model().apply {
        pick(modena)
        editContact(contact)
        editPin(pin)
    }

    private fun failingLogin(error: DataError) = atLogin().also {
        backend.onLogin = { _, _, _, _ -> DataResult.Failure(error) }
        it.login()
    }

    private fun AccessModel.fillRequest() {
        editFirstName(" Mario ")
        editLastName("Rossi")
        editBirth("31/01/1980")
        editSendTo("mario@example.test")
        editConsent(true)
    }

    @Test fun a_picked_province_leads_to_the_login() {
        val model = model().apply { pick(modena) }
        assertEquals(Step.LOGIN, model.step)
        assertEquals("Modena", model.provinceName)
    }

    @Test fun a_refused_province_stays_on_the_list_and_a_block_takes_the_screen() {
        val error = DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED)
        backend.onSelect = { DataResult.Failure(error) }
        val model = model().apply { pick(modena) }
        assertEquals(Step.CHOOSE, model.step)
        assertEquals("5" to error, model.pickFailure)

        backend.onSelect = { DataResult.Failure(DataError.UpdateRequired(2000)) }
        model.pick(modena)
        assertEquals(DataError.UpdateRequired(2000), model.block)
    }

    @Test fun only_one_province_at_a_time() {
        backend.onSelect = { CompletableDeferred<Nothing>().await() }
        val model = model().apply {
            pick(modena)
            pick(modena)
        }
        assertEquals("5", model.picking)
        assertEquals(1, backend.calls.count { it == "select" })
    }

    @Test fun retry_on_a_block_reloads_without_cache() {
        backend.onSelect = { DataResult.Failure(DataError.UpdateRequired(2000)) }
        val model = model().apply { pick(modena) }
        backend.onSelect = { DataResult.Success(dev.avisnet.next.protocol.ProvinceConfig(1, emptyMap())) }
        model.retryBlock()
        assertNull(model.block)
        assertEquals(Step.LOGIN, model.step)
        assertTrue("provinces(true)" in backend.calls)
    }

    @Test fun the_short_login_sends_the_cleaned_phone_and_signs_in() {
        var sent: List<Any?> = emptyList()
        backend.onLogin = { province, person, contact, pin ->
            sent = listOf(province, person, contact, pin)
            DataResult.Success(Unit)
        }
        val model = atLogin().apply { login() }
        assertEquals(listOf(selected, null, Contact.Phone("5550142"), "12345"), sent)
        assertEquals(1, signedIn)
        assertEquals("", model.pin)
        model.login()
        assertEquals(1, backend.calls.count { it == "login" })
    }

    @Test fun an_empty_form_is_not_sent() {
        val model = atLogin("", "").apply { login() }
        assertEquals(FieldError.CONTACT_MISSING, model.contactProblem)
        assertEquals(FieldError.PIN_MISSING, model.pinProblem)
        assertFalse("login" in backend.calls)
    }

    @Test fun a_rejected_pin_is_cleared_and_shows_the_server_text() {
        val model = failingLogin(DataError.LoginRejected("PIN scaduto"))
        assertEquals("PIN scaduto", (model.notice as Notice.Rejected).serverText)
        assertEquals("", model.pin)
        assertFalse(model.busy)
    }

    @Test fun a_network_failure_leaves_the_outcome_unknown_and_never_retries() {
        for (error in listOf(DataError.Offline, DataError.Timeout, DataError.ServerUnavailable(500))) {
            backend.calls.clear()
            val model = failingLogin(error)
            assertEquals(Notice.Unsure, model.notice)
            assertEquals(1, backend.calls.count { it == "login" })
        }
    }

    @Test fun after_unknown_a_saved_session_of_this_province_signs_in() {
        backend.onCurrentProvince = { DataResult.Success(selected) }
        failingLogin(DataError.Unknown("x"))
        assertEquals(1, signedIn)
    }

    @Test fun after_unknown_without_that_session_a_new_pin_is_offered() {
        backend.onCurrentProvince = { DataResult.Success(Samples.province) }
        val model = failingLogin(DataError.Unknown("x"))
        assertEquals(Notice.Unknown, model.notice)
        assertEquals(0, signedIn)
        assertEquals("", model.pin)
    }

    @Test fun after_unknown_with_an_expired_session_the_old_one_does_not_count() {
        backend.onCurrentProvince = { DataResult.Success(selected) }
        backend.onLogin = { _, _, _, _ -> DataResult.Failure(DataError.Unknown(null)) }
        val model = model(selected, DataError.SessionExpired(null))
        model.editContact("555 0142")
        model.editPin("1")
        model.login()
        assertEquals(Notice.Unknown, model.notice)
        assertEquals(0, signedIn)
    }

    @Test fun already_in_progress_is_ignored_and_blocks_are_not_a_refused_pin() {
        val ignored = failingLogin(DataError.AlreadyInProgress)
        assertNull(ignored.notice)
        assertFalse(ignored.busy)
        assertEquals("12345", ignored.pin)

        val blocked = failingLogin(DataError.UpdateRequired(2000))
        assertEquals(DataError.UpdateRequired(2000), blocked.block)
        assertNull(blocked.notice)
    }

    @Test fun back_is_ignored_while_the_login_runs_and_the_result_still_arrives() {
        val answer = CompletableDeferred<DataResult<Unit>>()
        backend.onLogin = { _, _, _, _ -> answer.await() }
        val model = atLogin().apply {
            login()
            back()
        }
        assertEquals(Step.LOGIN, model.step)
        answer.complete(DataResult.Success(Unit))
        assertEquals(1, signedIn)
    }

    @Test fun a_login_outlives_an_access_that_is_gone_but_does_not_sign_it_in() {
        val answer = CompletableDeferred<DataResult<Unit>>()
        var finished = false
        backend.onLogin = { _, _, _, _ -> answer.await().also { finished = true } }
        atLogin().login()
        scope.cancel()
        answer.complete(DataResult.Success(Unit))
        assertTrue(finished)
        assertEquals(0, signedIn)
    }

    @Test fun leaving_the_screen_forgets_the_pin() {
        val model = atLogin().apply { back() }
        assertEquals(Step.CHOOSE, model.step)
        assertEquals("", model.pin)
    }

    @Test fun the_request_needs_every_field() {
        val model = atLogin("").apply {
            openRequest()
            requestPin()
        }
        assertEquals(RequestField.entries.toSet(), model.requestProblems.keys)
        assertFalse("requestPin" in backend.calls)
    }

    @Test fun after_a_requested_pin_the_login_is_the_complete_one() {
        var person: PersonalData? = null
        backend.onLogin = { _, p, _, _ ->
            person = p
            DataResult.Success(Unit)
        }
        val model = atLogin().apply { openRequest() }
        assertEquals("555 0142", model.sendTo)
        model.fillRequest()
        model.requestPin()
        assertEquals(Step.LOGIN, model.step)
        assertEquals(Notice.PinSent, model.notice)
        assertEquals("mario@example.test", model.contact)
        assertEquals("", model.pin)
        model.editPin("999")
        model.login()
        assertEquals(PersonalData("Mario", "Rossi", LocalDate.of(1980, 1, 31)), person)
    }

    @Test fun a_request_without_answer_says_to_wait() {
        backend.onRequestPin = { _, _, _ -> DataResult.Failure(DataError.Timeout) }
        val model = atLogin().apply {
            openRequest()
            fillRequest()
            requestPin()
        }
        assertEquals(Step.REQUEST, model.step)
        assertEquals(Notice.PinUnsure, model.notice)
        assertFalse(model.busy)
    }

    @Test fun after_an_expired_session_the_request_reads_the_privacy_statement_first() {
        backend.onConfig = { DataResult.Failure(DataError.Offline) }
        val model = model(Samples.province, DataError.SessionExpired("Scaduto"))
        model.openRequest()
        assertEquals(Step.LOGIN, model.step)
        assertEquals(Notice.Failed(DataError.Offline), model.notice)
        assertFalse(model.busy)
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, mapOf("provincePrivacyStatement" to "Testo%20privacy"))) }
        model.openRequest()
        assertEquals(Step.REQUEST, model.step)
        assertEquals("Testo privacy", model.privacy)
        assertNull(model.notice)
    }

    @Test fun retry_after_a_block_with_an_expired_session_reads_the_province_without_cache() {
        backend.onLogin = { _, _, _, _ -> DataResult.Failure(DataError.UpdateRequired(2000)) }
        val model = model(Samples.province, DataError.SessionExpired("Scaduto"))
        model.editContact("555 0142")
        model.editPin("1")
        model.login()
        assertEquals(DataError.UpdateRequired(2000), model.block)
        model.retryBlock()
        assertNull(model.block)
        assertEquals(Step.LOGIN, model.step)
        assertTrue("config(true)" in backend.calls)
    }

    @Test fun the_data_of_a_request_are_not_used_with_another_contact() {
        var person: PersonalData? = PersonalData("X", "Y", LocalDate.of(1990, 1, 1))
        backend.onLogin = { _, p, _, _ ->
            person = p
            DataResult.Success(Unit)
        }
        val model = atLogin().apply {
            openRequest()
            fillRequest()
            requestPin()
        }
        model.editContact("altra@example.test")
        model.editPin("999")
        model.login()
        assertNull(person)
    }

    @Test fun an_expired_session_starts_from_the_pin_and_asks_before_changing_avis() {
        val model = model(Samples.province, DataError.SessionExpired("Scaduto"))
        assertEquals(Step.LOGIN, model.step)
        model.back()
        assertEquals(Step.CHOOSE, model.step)
        model.pick(modena)
        model.editContact("555 0142")
        model.editPin("1")
        model.login()
        assertTrue(model.confirmChange)
        assertFalse("login" in backend.calls)
        model.acceptChange()
        assertEquals(1, signedIn)
    }
}
