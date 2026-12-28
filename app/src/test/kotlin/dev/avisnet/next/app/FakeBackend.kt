package dev.avisnet.next.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.avisnet.next.app.about.UpdateCheck
import dev.avisnet.next.app.notices.AlertSystem
import dev.avisnet.next.app.notices.NoticeAlerts
import dev.avisnet.next.data.AppointmentPage
import dev.avisnet.next.data.DataResult
import dev.avisnet.next.data.DonationPage
import dev.avisnet.next.data.ProvinceMenu
import dev.avisnet.next.data.SelectedProvince
import dev.avisnet.next.data.Tesserino
import dev.avisnet.next.data.TrackerSnapshot
import dev.avisnet.next.protocol.*
import dev.avisnet.next.protocol.BookingChangeDecision
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.BookingTarget
import dev.avisnet.next.protocol.Exam
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ExistingBookingCode
import dev.avisnet.next.protocol.FormCategory
import dev.avisnet.next.protocol.FormDocument
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONObject

internal fun release(version: String, notes: String = "") = JSONObject().put("tag_name", "v$version").put("body", notes).toString()

/** Un [Backend] finto: ogni risposta e' una lambda sostituibile (puo' sospendersi); [calls] registra i nomi. Solo dati sintetici. */
class FakeBackend : Backend {
    val calls = mutableListOf<String>()

    var onCurrentProvince: suspend () -> DataResult<SelectedProvince?> = { DataResult.Success(null) }
    var onProvinces: suspend (Boolean) -> DataResult<TrackerSnapshot> = { DataResult.Success(Samples.tracker()) }
    var onSelect: suspend (Province) -> DataResult<ProvinceConfig> = { DataResult.Success(ProvinceConfig(1, emptyMap())) }
    var onConfig: suspend (SelectedProvince) -> DataResult<ProvinceConfig> = { DataResult.Success(ProvinceConfig(1, emptyMap())) }
    var onRequestPin: suspend (SelectedProvince, PersonalData, Contact) -> DataResult<Unit> = { _, _, _ -> DataResult.Success(Unit) }
    var onLogin: suspend (SelectedProvince, PersonalData?, Contact, String) -> DataResult<Unit> = { _, _, _, _ -> DataResult.Success(Unit) }
    var onLogout: suspend () -> DataResult<Unit> = { DataResult.Success(Unit) }
    var onCard: suspend () -> DataResult<Tesserino?> = { DataResult.Success(Samples.card()) }
    var onNext: suspend () -> DataResult<Appointment?> = { DataResult.Success(Samples.next) }
    var onAppointments: suspend (AppointmentDirection) -> DataResult<AppointmentPage> = {
        val rows = if (it == AppointmentDirection.UPCOMING) listOf(Samples.next) else Samples.past
        DataResult.Success(AppointmentPage(rows, rows.size))
    }
    var onDonations: suspend () -> DataResult<DonationPage> = { DataResult.Success(DonationPage(Samples.donations, Samples.donations.size)) }
    var onNotices: suspend () -> DataResult<List<MobileNotification>> = { DataResult.Success(Samples.notices) }

    val type = BookingOption("Sangue intero", BookingId.of("1"))
    val place = BookingOption("Centro Trasfusionale", BookingId.of("7", isNumber = true))
    var onTypes: suspend (BookingId?) -> DataResult<BookingOutcome<List<BookingOption>>> = { done(listOf(type)) }
    var onPlaces: suspend (BookingId?) -> DataResult<BookingOutcome<List<BookingOption>>> = { done(listOf(place)) }
    var onMonths: suspend () -> DataResult<BookingOutcome<List<BookingOption>>> = {
        done(listOf(BookingOption("gennaio 2027", BookingId.of("1", isNumber = true)), BookingOption("febbraio 2027", BookingId.of("2", isNumber = true))))
    }
    var onWeeks: suspend (BookingId) -> DataResult<BookingOutcome<List<BookingWeek>>> = { done(if (it.text == "1") Samples.weeks else emptyList()) }
    var onDays: suspend (BookingWeek) -> DataResult<BookingOutcome<List<BookingDay>>> = { week ->
        done(listOf(1L, 3L, 5L).map { BookingDay("", week.start.plusDays(it)) })
    }
    var onSlots: suspend (LocalDate) -> DataResult<BookingOutcome<List<TimeSlot>>> = {
        done(listOf("7:30", "8:00", "8:30", "9:00", "9:30", "10:00").map(Samples::slot))
    }
    var onBook: suspend (BookingChoice, LocalDate, TimeSlot) -> DataResult<BookingOutcome<BookingConfirmation>> = { _, _, _ ->
        done(BookingConfirmation(BookingStatus.CONFIRMED, null))
    }
    override var bookingEnabled = true
    override var bookingUnsure = false
    override var bookingUnsureKind = BookingKind.DONATION

    val phone = FakePhone()
    override val alerts = NoticeAlerts(File.createTempFile("alerts", null).apply { delete(); deleteOnExit() }, phone)

    /** La risposta di GitHub; [release] ne scrive una. */
    var onLatestRelease: suspend () -> String = { release("0.0.1") }
    override val updates by lazy {
        val saved = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("updates-test", Context.MODE_PRIVATE)
        UpdateCheck(saved, "0.11.0") { calls += "release"; onLatestRelease() }
    }
    override var favoritePlaces = emptySet<String>()

    override suspend fun bookingTypes(place: BookingId?, replacing: BookingTarget?, kind: BookingKind) = call("types") { kinds += kind; replaced += replacing; onTypes(place) }
    override suspend fun bookingPlaces(type: BookingId?, replacing: BookingTarget?, kind: BookingKind) = call("places") { kinds += kind; replaced += replacing; onPlaces(type) }
    override suspend fun bookingMonths(choice: BookingChoice, replacing: BookingTarget?) = call("months") { replaced += replacing; onMonths() }
    override suspend fun bookingWeeks(choice: BookingChoice, month: BookingId, replacing: BookingTarget?) = call("weeks(${month.text})") { replaced += replacing; onWeeks(month) }
    override suspend fun bookingDays(choice: BookingChoice, week: BookingWeek, replacing: BookingTarget?) = call("days(${week.start})") { replaced += replacing; onDays(week) }
    override suspend fun bookingSlots(choice: BookingChoice, day: LocalDate) = call("slots($day)") { onSlots(day) }
    override suspend fun book(choice: BookingChoice, day: LocalDate, slot: TimeSlot, replacing: BookingTarget?) = call("book") { replaced += replacing; onBook(choice, day, slot) }

    /** L'appuntamento sostituito, chiamata per chiamata. */
    val kinds = mutableListOf<BookingKind>()
    val replaced = mutableListOf<BookingTarget?>()
    var onExisting: suspend (BookingTarget) -> DataResult<ExistingBooking?> = {
        DataResult.Success(ExistingBooking(ExistingBookingCode.MOBILE, "ESISTEPRENOTAZIONEMOBILE", "Hai una prenotazione", LocalDate.of(2027, 1, 14), it.key, null))
    }
    var onDecision: suspend (ExistingBooking) -> DataResult<BookingChangeDecision> = { DataResult.Success(BookingChangeDecision.Allowed) }
    var onCancel: suspend (BookingTarget) -> DataResult<Unit> = { DataResult.Success(Unit) }
    override suspend fun existingBooking(target: BookingTarget) = call("existing") { onExisting(target) }
    override suspend fun changeDecision(existing: ExistingBooking) = call("decision") { onDecision(existing) }
    override suspend fun cancelBooking(target: BookingTarget) = call("cancel") { onCancel(target) }

    override suspend fun currentProvince() = call("currentProvince") { onCurrentProvince() }
    override suspend fun provinces(forceRefresh: Boolean) = call("provinces($forceRefresh)") { onProvinces(forceRefresh) }
    override suspend fun select(province: Province) = call("select") { onSelect(province) }
    override suspend fun config(province: SelectedProvince, forceRefresh: Boolean) = call("config($forceRefresh)") { onConfig(province) }
    override suspend fun requestPin(province: SelectedProvince, person: PersonalData, contact: Contact) =
        call("requestPin") { onRequestPin(province, person, contact) }

    override suspend fun login(province: SelectedProvince, person: PersonalData?, contact: Contact, pin: String) =
        call("login") { onLogin(province, person, contact, pin) }

    override suspend fun logout() = call("logout") { onLogout() }
    override suspend fun card() = call("card") { onCard() }
    override suspend fun nextAppointment() = call("next") { onNext() }
    override suspend fun appointments(direction: AppointmentDirection) = call("appointments($direction)") { onAppointments(direction) }
    override suspend fun donations() = call("donations") { onDonations() }
    override suspend fun notices() = call("notices") { onNotices() }

    var onExams: suspend () -> DataResult<List<Exam>> = { DataResult.Success(Samples.exams) }
    var menu = ProvinceMenu(exams = true, suspensions = true, merits = true, section = true)
    override var choicesEnabled = true
    var onAvailability: suspend (Set<java.time.DayOfWeek>, ConvocationType) -> DataResult<Unit> = { _, _ -> DataResult.Success(Unit) }
    var onChoice: suspend (Boolean) -> DataResult<Unit> = { DataResult.Success(Unit) }
    override suspend fun setAvailability(days: Set<java.time.DayOfWeek>, contact: ConvocationType) = call("setAvailability") { onAvailability(days, contact) }
    override suspend fun setPaperReport(on: Boolean) = call("setPaperReport($on)") { onChoice(on) }
    override suspend fun setWaivesMerits(on: Boolean) = call("setWaivesMerits($on)") { onChoice(on) }
    var onSuspensions: suspend () -> DataResult<List<Suspension>> = { DataResult.Success(Samples.suspensions) }
    var onMerits: suspend () -> DataResult<List<Merit>> = { DataResult.Success(Samples.merits) }
    var onSection: suspend () -> DataResult<Section?> = { DataResult.Success(Samples.section) }
    override suspend fun menu() = call("menu") { DataResult.Success(menu) }
    override suspend fun suspensions() = call("suspensions") { onSuspensions() }
    override suspend fun merits() = call("merits") { onMerits() }
    override suspend fun section() = call("section") { onSection() }
    override suspend fun exams() = call("exams") { onExams() }

    var onForms: suspend () -> DataResult<List<FormCategory>> = { DataResult.Success(Samples.formCategories) }
    var onFormFile: suspend (FormDocument) -> DataResult<ByteArray?> = { DataResult.Success("%PDF-prova".toByteArray()) }
    override suspend fun formCategories() = call("forms") { onForms() }
    override suspend fun formDocuments(category: Int) = call("formDocuments($category)") { DataResult.Success(Samples.formDocuments[category].orEmpty()) }
    override suspend fun formFile(document: FormDocument) = call("formFile(${document.id})") { onFormFile(document) }

    private suspend fun <T> call(name: String, body: suspend () -> T): T {
        calls += name
        return body()
    }
}

fun <T> done(value: T): DataResult<BookingOutcome<T>> = DataResult.Success(BookingOutcome.Done(value))

/** Dati di esempio, inventati (gli stessi del design). */
object Samples {
    val province = SelectedProvince("1", "https://example.test/avis")

    fun tracker(names: List<String> = listOf("Bergamo", "Bologna", "Brescia", "Mantova", "Modena", "Parma")) = TrackerSnapshot(
        TrackerInfo(1, null, 1, null, null, null, names.mapIndexed { i, name -> Province("$i", name, emptyMap(), "https://example.test/$i", 1) }),
        updateSuggested = false,
    )

    fun card(first: String? = "Mario", last: String? = "Rossi", total: Int? = 23, fiscalCode: String? = "RSSMRA80A31H501Z", group: String? = "0", rh: String? = "+") =
        Tesserino(
            DonorProfile(
                key = RecordKey(12, 3456),
                card = MembershipCard(12, "AB", "000123", "SOCIO DONATORE", "Avis Comunale di Prova", null, null, null),
                person = PersonalDetails(first, last, Sex.MALE, LocalDate.of(1980, 1, 31), Municipality("Roma", "RM"), "Italiana", fiscalCode),
                residence = PostalAddress(null, null, null, null, null, null),
                domicile = PostalAddress(null, null, null, null, null, null),
                contacts = DonorContacts(null, "555 0142", null, "mario.rossi@example.test"),
                work = WorkDetails(null, null, null, null, null),
                document = IdentityDocument(null, null, null, null),
                roles = DonorRoles(isVolunteer = false, isCouncillor = false),
                blood = BloodProfile(group, null, rh, null, null, null, null),
                summary = DonationSummary(total, LocalDate.of(2026, 10, 1), "Sangue intero", LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 10)),
                choices = PersonalChoices(false, false, false, false, null, false, false),
                availability = DonorAvailability(emptySet(), null, null, null, null, null),
            ),
            sectionName = "Avis Comunale di Prova",
        )

    fun appointment(date: LocalDate?, type: AppointmentType = AppointmentType.SCHEDULED, past: Boolean = false, activity: String? = "Sangue intero", time: LocalTime? = LocalTime.of(8, 30), donated: Boolean = false, exam: Boolean = false) =
        Appointment(RecordKey(12, 77), type, past, date, time, "Centro Trasfusionale", activity, false, exam, donated, null, null)

    val exams = listOf(
        Exam(RecordKey(12, 88), LocalDate.of(2026, 3, 10), "CENTRO TRASFUSIONALE"),
        Exam(RecordKey(12, 61), LocalDate.of(2025, 3, 4), "CENTRO TRASFUSIONALE"),
        Exam(null, null, null),
    )
    val suspensions = listOf(
        Suspension(RecordKey(12, 5), LocalDate.of(2026, 12, 1), null, LocalDate.of(2027, 1, 15), "ESEMPIO DI DESCRIZIONE"),
        Suspension(RecordKey(12, 6), LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), null, null),
        Suspension(RecordKey(12, 2), LocalDate.of(2024, 5, 2), LocalDate.of(2024, 6, 2), null, null),
    )
    val merits = listOf(
        Merit(RecordKey(12, 3), LocalDate.of(2026, 6, 14), "DISTINTIVO IN ARGENTO", false),
        Merit(RecordKey(12, 1), LocalDate.of(2022, 6, 14), "DISTINTIVO IN RAME", true),
    )
    val formCategories = listOf(FormCategory(1, "Donazione"), FormCategory(2, "Iscrizione"))
    val formDocuments = mapOf(
        1 to listOf(
            FormDocument(7, "Questionario prima della donazione", isFile = true, fileName = "questionario.pdf", link = null),
            FormDocument(8, "Consigli per il donatore", isFile = false, fileName = null, link = "https://example.test/consigli"),
            FormDocument(9, "Collegamento sbagliato", isFile = false, fileName = null, link = null),
        ),
    )
    val section = Section("AVIS COMUNALE DI PROVA", "0001", "VIA DI PROVA 1", "PROVA", "00100", "prova@example.test", "555 0100", null, null)
    val weeks = listOf(11, 18).map { BookingWeek("", LocalDate.of(2027, 1, it), LocalDate.of(2027, 1, it + 6)) }
    fun slot(time: String) = TimeSlot(LocalTime.parse(time.padStart(5, '0')), time, "1", "12", "3", "-1", "0")

    val next = appointment(LocalDate.of(2027, 1, 14))
    val past = listOf(
        appointment(LocalDate.of(2026, 10, 1), past = true, donated = true),
        appointment(LocalDate.of(2026, 6, 24), past = true, donated = true),
        appointment(LocalDate.of(2026, 3, 10), AppointmentType.EXAMS, past = true, activity = "Esami di controllo", exam = true),
    )
    val donations = listOf(
        "2026-10-01", "2026-06-24", "2025-12-03", "2025-08-28", "2025-05-14", "2025-01-29", "2024-11-20", "2024-06-12", "2024-02-21",
        "2023-12-14", "2023-09-06", "2023-05-31", "2023-02-15", "2022-12-01", "2022-08-24", "2022-05-11", "2022-01-26",
        "2021-11-10", "2021-07-07", "2021-03-24", "2020-12-02", "2020-09-09", "2020-02-05",
    ).mapIndexed { i, day -> Donation(RecordKey(12, 900 + i), LocalDate.parse(day), LocalTime.of(8, 30), "Centro Trasfusionale", "Sangue intero") }
    val notices = listOf(
        MobileNotification("Prenotazione confermata", "Ti aspettiamo giovedì 14 gennaio alle 8:30.", LocalDate.of(2026, 12, 22), LocalTime.of(9, 12), NotificationType.GENERIC),
        MobileNotification("Hai una benemerenza", "Puoi ritirarla nella tua sezione.", LocalDate.of(2026, 12, 18), LocalTime.of(11, 0), NotificationType.MERIT),
        MobileNotification("Sospensione terminata", "Puoi tornare a donare.", LocalDate.of(2026, 12, 10), LocalTime.of(10, 0), NotificationType.SUSPENSION),
    )
}

class FakePhone : AlertSystem {
    override var allowed = true
    var scheduled = false
    val shown = mutableListOf<String?>()
    var expired = 0
    override fun schedule() { scheduled = true }
    override fun cancel() { scheduled = false }
    override fun show(id: String, notice: MobileNotification) { shown += notice.title }
    override fun showExpired() { expired++ }
    override fun clear() = shown.clear()
}
