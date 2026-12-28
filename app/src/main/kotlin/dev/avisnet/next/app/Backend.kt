package dev.avisnet.next.app

import dev.avisnet.next.app.about.UpdateCheck
import dev.avisnet.next.app.booking.BookingMark
import dev.avisnet.next.app.booking.FavoritePlaces
import dev.avisnet.next.app.notices.NoticeAlerts
import dev.avisnet.next.data.AppointmentPage
import dev.avisnet.next.data.DataLayer
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.DonationPage
import dev.avisnet.next.data.MAX_PAGE_ROWS
import dev.avisnet.next.data.ProvinceMenu
import dev.avisnet.next.data.SelectedProvince
import dev.avisnet.next.data.Tesserino
import dev.avisnet.next.data.TrackerSnapshot
import dev.avisnet.next.data.map
import dev.avisnet.next.protocol.Appointment
import dev.avisnet.next.protocol.AppointmentDirection
import dev.avisnet.next.protocol.BookingChangeDecision
import dev.avisnet.next.protocol.BookingChoice
import dev.avisnet.next.protocol.BookingConfirmation
import dev.avisnet.next.protocol.BookingDay
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.BookingTarget
import dev.avisnet.next.protocol.BookingWeek
import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.ConvocationType
import dev.avisnet.next.protocol.Exam
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.FormCategory
import dev.avisnet.next.protocol.FormDocument
import dev.avisnet.next.protocol.Merit
import dev.avisnet.next.protocol.MobileNotification
import dev.avisnet.next.protocol.PersonalData
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceConfig
import dev.avisnet.next.protocol.RecordKey
import dev.avisnet.next.protocol.Section
import dev.avisnet.next.protocol.ServerStateChange
import dev.avisnet.next.protocol.Suspension
import dev.avisnet.next.protocol.TimeSlot
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Tutto cio' che le schermate chiedono al livello dati, in una sola interfaccia: i test usano un finto [Backend].
 * Sono LETTURE e accesso, piu' DUE scritture: [book] e [cancelBooking], spente se non lo dice la build. Registrare il
 * dispositivo non passa di qui.
 */
interface Backend {
    suspend fun currentProvince(): DataResult<SelectedProvince?>
    suspend fun provinces(forceRefresh: Boolean): DataResult<TrackerSnapshot>
    suspend fun select(province: Province): DataResult<ProvinceConfig>

    /** La configurazione di una provincia gia' scelta. Dopo un blocco "Riprova" vuole [forceRefresh]: vale una cache di un'ora. */
    suspend fun config(province: SelectedProvince, forceRefresh: Boolean): DataResult<ProvinceConfig>
    suspend fun requestPin(province: SelectedProvince, person: PersonalData, contact: Contact): DataResult<Unit>

    /** Con [person] e' il login completo, senza e' quello breve (contatto e PIN). */
    suspend fun login(province: SelectedProvince, person: PersonalData?, contact: Contact, pin: String): DataResult<Unit>
    suspend fun logout(): DataResult<Unit>

    suspend fun card(): DataResult<Tesserino?>
    suspend fun nextAppointment(): DataResult<Appointment?>
    suspend fun appointments(direction: AppointmentDirection): DataResult<AppointmentPage>
    suspend fun donations(): DataResult<DonationPage>
    suspend fun notices(): DataResult<List<MobileNotification>>

    /** Quali pagine facoltative mostra la provincia. */
    suspend fun menu(): DataResult<ProvinceMenu>
    suspend fun suspensions(): DataResult<List<Suspension>>
    suspend fun merits(): DataResult<List<Merit>>
    suspend fun section(): DataResult<Section?>
    suspend fun exams(): DataResult<List<Exam>>

    suspend fun formCategories(): DataResult<List<FormCategory>>
    suspend fun formDocuments(category: Int): DataResult<List<FormDocument>>

    /** Il file di un modulo, `null` se il server non lo consegna. */
    suspend fun formFile(document: FormDocument): DataResult<ByteArray?>

    /** Gli avvisi come notifiche del telefono (controllo periodico: solo letture). */
    val alerts: NoticeAlerts

    /** Le nuove versioni dell'app, chieste a GitHub: il server dell'Avis non c'entra. */
    val updates: UpdateCheck

    suspend fun bookingTypes(place: BookingId?, replacing: BookingTarget?, kind: BookingKind): DataResult<BookingOutcome<List<BookingOption>>>
    suspend fun bookingPlaces(type: BookingId?, replacing: BookingTarget?, kind: BookingKind): DataResult<BookingOutcome<List<BookingOption>>>
    suspend fun bookingMonths(choice: BookingChoice, replacing: BookingTarget?): DataResult<BookingOutcome<List<BookingOption>>>
    suspend fun bookingWeeks(choice: BookingChoice, month: BookingId, replacing: BookingTarget?): DataResult<BookingOutcome<List<BookingWeek>>>
    suspend fun bookingDays(choice: BookingChoice, week: BookingWeek, replacing: BookingTarget?): DataResult<BookingOutcome<List<BookingDay>>>
    suspend fun bookingSlots(choice: BookingChoice, day: LocalDate): DataResult<BookingOutcome<List<TimeSlot>>>

    /** Se questa build puo' davvero prenotare. */
    val bookingEnabled: Boolean

    /** Un invio e' partito e il suo esito non e' noto; dura oltre la sessione e il processo (vedi `BookingMark`). */
    var bookingUnsure: Boolean

    /** Se quell'invio era una donazione o esami. */
    var bookingUnsureKind: BookingKind

    /** Le sedi preferite su questo telefono (vedi `FavoritePlaces`); al server non arrivano. */
    var favoritePlaces: Set<String>

    /**
     * SCRIVE sul server: prenota davvero un posto. Solo dal tocco sul pulsante del riepilogo, mai ripetuta da sola: dopo un
     * guasto l'esito e' incerto (vedi `BookingRepository`).
     */
    suspend fun book(choice: BookingChoice, day: LocalDate, slot: TimeSlot, replacing: BookingTarget?): DataResult<BookingOutcome<BookingConfirmation>>

    /** Lo stato dell'appuntamento [target], `null` se il server non ne dice niente. */
    suspend fun existingBooking(target: BookingTarget): DataResult<ExistingBooking?>

    /** Se la provincia permette di spostare o cancellare [existing]. */
    suspend fun changeDecision(existing: ExistingBooking): DataResult<BookingChangeDecision>

    /** SCRIVE sul server: cancella davvero l'appuntamento. Vale tutto quello che e' scritto per [book]. */
    suspend fun cancelBooking(target: BookingTarget): DataResult<Unit>

    /** Se questa build puo' davvero modificare scelte personali e disponibilita'. */
    val choicesEnabled: Boolean

    /** SCRIVONO sul server, solo dal tocco sulla conferma (vedi `ChoiceRepository`). La disponibilita' si sostituisce tutta. */
    suspend fun setAvailability(days: Set<DayOfWeek>, contact: ConvocationType): DataResult<Unit>
    suspend fun setPaperReport(on: Boolean): DataResult<Unit>
    suspend fun setWaivesMerits(on: Boolean): DataResult<Unit>
}

/** Il [Backend] vero: una sola [DataLayer] per processo (la crea [AvisApplication]). */
class DataLayerBackend(
    private val layer: DataLayer,
    override val bookingEnabled: Boolean,
    override val choicesEnabled: Boolean,
    private val bookingMark: BookingMark,
    private val favorites: FavoritePlaces,
    override val alerts: NoticeAlerts,
    override val updates: UpdateCheck,
) : Backend {
    override var bookingUnsure by bookingMark::raised
    override var bookingUnsureKind by bookingMark::kind
    override var favoritePlaces by favorites::keys

    override suspend fun currentProvince() = layer.auth.currentSession().map { it?.province }
    override suspend fun provinces(forceRefresh: Boolean) = layer.provinces.tracker(forceRefresh)
    override suspend fun select(province: Province) = layer.provinces.select(province)
    override suspend fun config(province: SelectedProvince, forceRefresh: Boolean) = layer.provinces.config(province, forceRefresh)
    override suspend fun requestPin(province: SelectedProvince, person: PersonalData, contact: Contact) =
        layer.auth.requestPin(province, person, contact)

    override suspend fun login(province: SelectedProvince, person: PersonalData?, contact: Contact, pin: String) =
        if (person == null) layer.auth.shortLogin(province, contact, pin) else layer.auth.login(province, person, contact, pin)

    override suspend fun logout() = layer.auth.logout()
    override suspend fun card() = layer.donor.tesserino()
    override suspend fun nextAppointment() = layer.appointments.next()
    override suspend fun appointments(direction: AppointmentDirection) = layer.appointments.page(direction, MAX_PAGE_ROWS)
    override suspend fun donations() = layer.donations.page(MAX_PAGE_ROWS)
    override suspend fun notices() = layer.notifications.recent()
    override suspend fun menu() = layer.membership.menu()
    override suspend fun suspensions() = layer.membership.suspensions()
    override suspend fun merits() = layer.membership.merits()
    override suspend fun section() = layer.membership.section()
    override suspend fun exams() = layer.exams.list()

    override suspend fun formCategories() = layer.forms.categories()
    override suspend fun formDocuments(category: Int) = layer.forms.documents(category)
    override suspend fun formFile(document: FormDocument) = layer.forms.file(document)

    override suspend fun bookingTypes(place: BookingId?, replacing: BookingTarget?, kind: BookingKind) = layer.booking.donationTypes(place, replacing, kind)
    override suspend fun bookingPlaces(type: BookingId?, replacing: BookingTarget?, kind: BookingKind) = layer.booking.places(type, replacing, kind)
    override suspend fun bookingMonths(choice: BookingChoice, replacing: BookingTarget?) = layer.booking.months(choice, replacing)
    override suspend fun bookingWeeks(choice: BookingChoice, month: BookingId, replacing: BookingTarget?) = layer.booking.weeks(choice, month, replacing)
    override suspend fun bookingDays(choice: BookingChoice, week: BookingWeek, replacing: BookingTarget?) = layer.booking.days(choice, week, replacing)
    override suspend fun bookingSlots(choice: BookingChoice, day: LocalDate) = layer.booking.timeSlots(choice, day)

    @OptIn(ServerStateChange::class)
    override suspend fun book(choice: BookingChoice, day: LocalDate, slot: TimeSlot, replacing: BookingTarget?) = layer.booking.book(choice, day, slot, replacing)

    override suspend fun existingBooking(target: BookingTarget) = layer.booking.existingBooking(target)
    override suspend fun changeDecision(existing: ExistingBooking) = layer.booking.changeDecision(existing)

    @OptIn(ServerStateChange::class)
    override suspend fun cancelBooking(target: BookingTarget) = layer.booking.cancel(target)

    @OptIn(ServerStateChange::class)
    override suspend fun setAvailability(days: Set<DayOfWeek>, contact: ConvocationType) = layer.choices.setAvailability(days, contact)

    @OptIn(ServerStateChange::class)
    override suspend fun setPaperReport(on: Boolean) = layer.choices.setPaperReport(on)

    @OptIn(ServerStateChange::class)
    override suspend fun setWaivesMerits(on: Boolean) = layer.choices.setWaivesMerits(on)
}
