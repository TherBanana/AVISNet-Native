package dev.avisnet.next.app.booking

import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.avisnet.next.app.FakeBackend
import dev.avisnet.next.app.Samples
import dev.avisnet.next.app.done
import dev.avisnet.next.app.save
import dev.avisnet.next.app.show
import dev.avisnet.next.data.AppointmentPage
import dev.avisnet.next.data.DataError
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.protocol.BookingConfirmation
import dev.avisnet.next.protocol.BookingDay
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.BookingStatus
import dev.avisnet.next.protocol.BookingWeek
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.ProvinceConfig
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class BookingScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val backend = FakeBackend().apply {
        onCurrentProvince = { DataResult.Success(Samples.province) }
        onConfig = { DataResult.Success(ProvinceConfig(1, mapOf("MessaggioPreConfermaPrenotazione" to "Porta%20un%20documento%20valido%20e%20la%20tessera%20sanitaria."))) }
    }
    private val clicks = mutableListOf<String>()

    private fun show(dark: Boolean = false, scale: Float = 1f) {
        val scope = CoroutineScope(Dispatchers.Main)
        val model = BookingModel(backend, scope, CoroutineScope(Dispatchers.Main), {}, {}, {})
        rule.show(dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                BookingScreen(model, { clicks += "close" }, { clicks += "agenda" })
            }
        }
    }

    private fun toSummary() {
        rule.onNodeWithContentDescription("giovedì 14 gennaio").performScrollTo().performClick()
        rule.onNodeWithText("8:30").performScrollTo().performClick()
    }

    private fun walk(prefix: String, dark: Boolean = false, scale: Float = 1f) {
        show(dark, scale)
        rule.onNodeWithText("Scegli giorno e ora").assertIsNotEnabled()
        toSummary()
        rule.save("$prefix-quando")
        rule.onNodeWithText("Continua: 14 gennaio, 8:30").performClick()
        rule.onNodeWithText("Prenota la donazione").assertIsNotEnabled()
        rule.save("$prefix-riepilogo")
        rule.onNodeWithText("Ho letto").performScrollTo().performClick()
        rule.onNodeWithText("Prenota la donazione").assertIsEnabled().performClick()
        rule.onNodeWithText("Torna alla tessera").assertExists()
        rule.save("$prefix-fatto")
    }

    @Test fun from_the_day_to_the_booking() = walk("booking")

    @Test fun dark() = walk("booking-dark", dark = true)

    @Test @Config(qualifiers = "+w360dp-h640dp") fun narrow() = walk("booking-360")

    @Test fun large_text() = walk("booking-font2", scale = 2f)

    @Test fun a_day_without_places_cannot_be_chosen() {
        show()
        rule.onNodeWithContentDescription("mercoledì 13 gennaio").assertIsNotEnabled()
        rule.onNodeWithContentDescription("giovedì 14 gennaio").performClick()
        rule.onNodeWithContentDescription("giovedì 14 gennaio").assertIsSelected()
    }

    @Test fun with_several_types_it_asks_and_the_chip_changes_the_answer() {
        backend.onTypes = { done(listOf("PLASMA", "SANGUE INTERO").mapIndexed { i, label -> BookingOption(label, BookingId.of("$i")) }) }
        show()
        rule.onNodeWithText("Cosa vuoi donare?").assertIsDisplayed()
        rule.save("booking-cosa")
        rule.onNodeWithText("Plasma").performClick()
        rule.onNodeWithText("Quando vuoi donare?").assertIsDisplayed()
        rule.onNodeWithText("Plasma").performClick()
        rule.onNodeWithText("Cosa vuoi donare?").assertIsDisplayed()
    }

    @Test fun the_trial_build_says_that_it_does_not_send() {
        backend.bookingEnabled = false
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, emptyMap())) }
        show()
        toSummary()
        rule.onNodeWithText("Continua: 14 gennaio, 8:30").performClick()
        rule.onNodeWithText("Versione di prova: l’invio delle richieste è disattivato.").assertIsDisplayed()
        rule.onNodeWithText("Prenota la donazione").assertIsNotEnabled()
        rule.save("booking-prova")
        assertTrue("book" !in backend.calls)
    }

    @Test fun an_existing_booking_points_to_the_agenda() {
        backend.onTypes = {
            DataResult.Success(BookingOutcome.AlreadyExists(ExistingBooking(ExistingBookingCode.MOBILE, "", "Hai una prenotazione per il 14/01/2027.", null, null, null)))
        }
        show()
        rule.save("booking-esiste")
        rule.onNodeWithText("Vai all’agenda").performClick()
        assertEquals(listOf("agenda"), clicks)
    }

    @Test fun an_uncertain_outcome_offers_only_the_agenda() {
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, emptyMap())) }
        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.Timeout) }
        show()
        toSummary()
        rule.onNodeWithText("Continua: 14 gennaio, 8:30").performClick()
        rule.onNodeWithText("Giorno, ora e sede sono giusti").performScrollTo().performClick()
        rule.onNodeWithText("Prenota la donazione").performClick()
        rule.onNodeWithText("Prenota la donazione").assertDoesNotExist()
        rule.onNodeWithText("Non sappiamo se", substring = true).assertIsDisplayed()
        rule.save("booking-incerto")
        rule.onNodeWithText("Vai all’agenda").performClick()
        assertEquals(listOf("agenda"), clicks)
    }

    private fun unsureWithMessage(name: String, scale: Float) {
        backend.onBook = { _, _, _ -> DataResult.Failure(DataError.Timeout) }
        show(scale = scale)
        toSummary()
        rule.onNodeWithText("Continua: 14 gennaio, 8:30").performClick()
        rule.onNodeWithText("Ho letto").performScrollTo().performClick()
        rule.onNodeWithText("Prenota la donazione").performClick()
        rule.save(name)
        rule.onNodeWithText("Non sappiamo se", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Vai all’agenda").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "+w360dp-h640dp") fun the_doubt_is_visible_on_a_small_screen() = unsureWithMessage("booking-incerto-360", 1f)

    @Test @Config(qualifiers = "+w360dp-h640dp") fun the_doubt_is_visible_with_large_text() = unsureWithMessage("booking-incerto-font2", 2f)

    @Test fun the_check_shows_the_appointments_and_continues_only_on_request() {
        backend.bookingUnsure = true
        backend.onAppointments = { DataResult.Success(AppointmentPage(listOf(Samples.next), 1)) }
        show()
        rule.onNodeWithText("Controlla i tuoi appuntamenti").assertIsDisplayed()
        rule.onNodeWithText("Giovedì 14 gennaio").assertIsDisplayed()
        rule.save("booking-controllo")
        rule.onNodeWithText("Prenota un nuovo appuntamento").performClick()
        rule.onNodeWithText("Quando vuoi donare?").assertIsDisplayed()
    }

    @Test fun no_places_for_a_type_offers_to_change_it() {
        backend.onTypes = { done(listOf("Plasma", "Sangue intero").mapIndexed { i, label -> BookingOption(label, BookingId.of("$i")) }) }
        backend.onMonths = { done(emptyList()) }
        show()
        rule.onNodeWithText("Plasma").performClick()
        rule.onNodeWithText("Per questa scelta non ci sono posti. Prova a cambiarla.").assertIsDisplayed()
        rule.save("booking-vuoto")
        rule.onNodeWithText("Cambia").performClick()
        rule.onNodeWithText("Cosa vuoi donare?").assertIsDisplayed()
    }

    private fun places() {
        backend.onPlaces = {
            done(listOf("CENTRO TRASFUSIONALE", "FORLÌ", "MODENA NORD", "MODENA SUD", "SASSUOLO").mapIndexed { i, label -> BookingOption(label, BookingId.of("$i")) })
        }
    }

    @Test fun places_can_be_searched() {
        places()
        show()
        rule.onNodeWithText("Dove vuoi donare?").assertIsDisplayed()
        rule.onNodeWithText("Cerca la sede").performTextInput("forli")
        rule.onNodeWithText("Forlì").assertIsDisplayed()
        rule.onNodeWithText("Sassuolo").assertDoesNotExist()
        rule.onNodeWithText("forli").performTextReplacement("zzz")
        rule.onNodeWithText("Nessuna sede trovata.").assertIsDisplayed()
        rule.onNodeWithText("zzz").performTextReplacement("nord")
        rule.onNodeWithText("Modena Nord").performClick()
        rule.onNodeWithText("Quando vuoi donare?").assertIsDisplayed()
    }

    @Test fun a_favorite_place_goes_on_top_and_does_not_choose() {
        places()
        show()
        rule.onNodeWithText("Preferite").assertDoesNotExist()
        rule.onNodeWithContentDescription("Preferita: Sassuolo").assertIsOff().performClick()
        rule.onNodeWithText("Preferite").assertIsDisplayed()
        rule.onNodeWithContentDescription("Preferita: Sassuolo").assertIsOn()
        val top = rule.onNodeWithText("Sassuolo").fetchSemanticsNode().boundsInRoot.top
        assertTrue(top < rule.onNodeWithText("Centro Trasfusionale").fetchSemanticsNode().boundsInRoot.top)
        rule.onNodeWithText("Dove vuoi donare?").assertIsDisplayed()
        rule.save("booking-dove")
    }

    @Test @Config(qualifiers = "+w360dp-h640dp") fun places_with_large_text() {
        places()
        backend.favoritePlaces = setOf("1/4")
        show(dark = true, scale = 2f)
        rule.onNodeWithText("Preferite").assertExists()
        rule.save("booking-dove-font2")
    }

    @Test fun a_convocation_is_not_called_an_appointment() {
        backend.onTypes = { DataResult.Success(BookingOutcome.AlreadyExists(ExistingBooking(ExistingBookingCode.CONVOCATION, "", null, null, null, null))) }
        show()
        rule.onNodeWithText("Hai già una convocazione").assertIsDisplayed()
        rule.onNodeWithText("Hai già un appuntamento").assertDoesNotExist()
    }

    @Test fun a_block_can_be_closed() {
        backend.onTypes = { DataResult.Failure(DataError.UpdateRequired(2000)) }
        show()
        rule.save("booking-blocco")
        rule.onNodeWithContentDescription("Chiudi").performClick()
        assertEquals(listOf("close"), clicks)
    }

    @Test fun a_double_tap_on_continue_books_nothing() {
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, emptyMap())) }
        show()
        toSummary()
        val point = rule.onNodeWithText("Continua: 14 gennaio, 8:30").fetchSemanticsNode().boundsInRoot.center
        repeat(3) {
            rule.onRoot().performTouchInput { click(point) }
            rule.waitForIdle()
        }
        rule.onNodeWithText("Prenota la donazione").assertIsNotEnabled()
        rule.save("booking-spunta")
        assertTrue("book" !in backend.calls)
    }

    @Test fun a_proposal_is_not_told_as_a_booking() {
        backend.onConfig = { DataResult.Success(ProvinceConfig(1, emptyMap())) }
        backend.onBook = { _, _, _ -> done(BookingConfirmation(BookingStatus.PROPOSAL, null)) }
        show()
        toSummary()
        rule.onNodeWithText("Continua: 14 gennaio, 8:30").performClick()
        rule.onNodeWithText("Giorno, ora e sede sono giusti").performScrollTo().performClick()
        rule.onNodeWithText("Prenota la donazione").performClick()
        rule.onNodeWithText("Richiesta\ninviata").assertExists()
        rule.onNodeWithText("Aggiungi al calendario").assertDoesNotExist()
        rule.save("booking-richiesta")
    }

    @Test fun empty_week_empty_agenda_and_error_have_words() {
        backend.onDays = { done(emptyList()) }
        show()
        rule.onNodeWithText("In questa settimana non ci sono posti liberi. Prova la successiva.").assertIsDisplayed()
        backend.onDays = { DataResult.Failure(DataError.Offline) }
        rule.onNodeWithContentDescription("Settimana successiva").performClick()
        rule.onNodeWithText("Riprova").assertIsDisplayed()
        rule.save("booking-errore")
    }

    @Test fun days_and_ranges() {
        fun date(month: Int, day: Int) = LocalDate.of(2027, month, day)
        val week = BookingWeek("", date(1, 11), date(1, 17))
        assertEquals((11..16).map { date(1, it) }, shownDays(week, listOf(BookingDay("", date(1, 12)))))
        assertEquals((11..17).map { date(1, it) }, shownDays(week, listOf(BookingDay("", date(1, 17)))))
        assertEquals(listOf(date(2, 3)), shownDays(BookingWeek("", date(1, 1), date(3, 1)), listOf(BookingDay("", date(2, 3)))))
        assertEquals("11–16 gennaio", rangeText(listOf(date(1, 11), date(1, 16))))
        assertEquals("29 gennaio – 3 febbraio", rangeText(listOf(date(1, 29), date(2, 3))))
        assertEquals("", rangeText(emptyList()))
    }

    @Test fun the_calendar_event_is_in_italian_time() {
        val intent = calendarIntent("Donazione", "Centro", LocalDate.of(2027, 1, 14), LocalTime.of(8, 30))
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(Instant.parse("2027-01-14T07:30:00Z").toEpochMilli(), intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0))
    }
}
