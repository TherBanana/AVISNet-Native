package dev.avisnet.next.data

import dev.avisnet.next.protocol.BookingChoice
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingKey
import dev.avisnet.next.protocol.BookingTarget
import dev.avisnet.next.protocol.DevicePlatform
import dev.avisnet.next.protocol.DeviceRegistration
import dev.avisnet.next.protocol.TimeSlot
import java.time.LocalDate
import java.time.LocalTime

// The environment shared by the tests of the booking wizard, of the writes and of the device registration (Task 8):
// the read environment of Task 7 plus the two repositories that depend on the run-time switches. Synthetic data only.
// No test of this module ever calls a write against anything but a `FakeHttp`.

internal const val BOOKING_SERVICE = "CalendarioDonatoreWS"
internal const val DEVICE_SERVICE = "MobileNotificaWS"

/** Place 7 is a number id, type "1" a string id: both keep their JSON type. */
internal val BOOKING_CHOICE = BookingChoice(place = BookingId.of("7", isNumber = true), type = BookingId.of("1"))

/** Every field differs from the others, from the choice and from the donor (12/3456): a swap shows in a request. */
internal val BOOKING_SLOT = TimeSlot(
    time = LocalTime.of(10, 15),
    timeText = "10:15",
    calendarType = "4",
    calendarSectionId = "21",
    calendarNumber = "345",
    ppfodId = "678",
    machineNumber = "9",
)

internal val BOOKING_TARGET = BookingTarget(BookingKey("12", "77"), isProposal = true)

internal val BOOKING_DAY: LocalDate = LocalDate.of(2026, 12, 28)

/** The `Error` of `MethodOR` that means "a booking already exists" (a `|` in it): code, text, date, section, number, days. */
internal const val EXISTING_ERROR = "ESISTEPRENOTAZIONEMOBILE|Hai gia una prenotazione|20270115|12|77|3"

internal const val DEVICE_TOKEN = "TOKEN-SYNTH-7731"
internal const val DEVICE_INSTALLATION = "INSTALL-SYNTH-4410"

internal val DEVICE = DeviceRegistration(
    pushToken = DEVICE_TOKEN,
    installationId = DEVICE_INSTALLATION,
    platform = DevicePlatform.ANDROID,
    appVersion = "1046",
    hasNotificationPermission = true,
    ignoresBatteryOptimization = null,
)

/** A [DataConfig] with the two independent write switches set as asked (both off by default, as the real default is). */
internal fun writesConfig(booking: Boolean = false, device: Boolean = false, choices: Boolean = false): DataConfig =
    DataConfig(READ_TRACKER, READ_INSTALLED, bookingWritesEnabled = booking, deviceRegistrationEnabled = device, choiceWritesEnabled = choices)

/** A session store that counts how many times the session was LOADED: "before reading the session" needs a counter. */
internal class CountingStore(private val inner: InMemorySessionStore = InMemorySessionStore(readSession())) : SessionStore {
    @Volatile
    var loadCount = 0
        private set

    override suspend fun load(): Session? {
        loadCount++
        return inner.load()
    }

    override suspend fun save(session: Session) = inner.save(session)

    override suspend fun clear() = inner.clear()
}

/**
 * [BookingRepository] and [DeviceRepository] built the way `DataLayer` builds them (over the [ReadEnv] access), with the
 * given switches and a clock fixed at noon of [today].
 */
internal class WriteEnv(
    today: LocalDate = LocalDate.of(2026, 12, 19),
    store: SessionStore = InMemorySessionStore(readSession()),
    booking: Boolean = false,
    device: Boolean = false,
    choices: Boolean = false,
) {
    val read = ReadEnv(store)
    val http: FakeHttp get() = read.http
    val config = writesConfig(booking, device, choices)
    val booking = BookingRepository(read.access, config, fixedClock(today))
    val devices = DeviceRepository(read.access, config)
    val choices = ChoiceRepository(read.access, config)

    fun choiceUrl(method: String): String = read.server.serviceUrl("DonatoreWS", method)

    fun bookingUrl(method: String): String = read.server.serviceUrl(BOOKING_SERVICE, method)

    val deviceUrl: String get() = read.server.serviceUrl(DEVICE_SERVICE, "SetDeviceID")

    /** Every request that went to one of the methods that change state on the server. */
    val writeRequests: List<FakeHttp.Call>
        get() = http.calls.filter { call -> WRITE_METHODS.any { call.url.endsWith("/$it") } }

    companion object {
        val WRITE_METHODS = listOf("PrenotaOrario", "CancellaPrenotazione", "PrenotaOrarioEsami", "CancellaPrenotazioneEsami", "SetDeviceID", "SetLanguageDonatore", "SetDisponibilita", "SetInvioReferto", "SetRinunciaBenemerenze")
    }
}
