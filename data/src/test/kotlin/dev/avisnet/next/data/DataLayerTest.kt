package dev.avisnet.next.data

import dev.avisnet.next.protocol.AppointmentDirection
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.FilePort
import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.ProvinceServer
import dev.avisnet.next.protocol.ServerStateChange
import java.io.InputStream
import java.lang.reflect.Modifier
import java.time.Clock
import java.time.LocalDate
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The root of composition: ONE set of collaborators shared by every repository (one identity, one handshake cache, one
 * clock calibration, one session, one access guard), nothing constructible from outside, no OkHttp type in sight. All
 * on a `FakeHttp`.
 */
@OptIn(ExperimentalCoroutinesApi::class, ServerStateChange::class)
class DataLayerTest {
    private companion object {
        const val PIN = "PIN-1357-TRAP"
        const val PHONE = "3331234567"
        val TODAY: LocalDate = LocalDate.of(2026, 12, 19)
        val CONTACT = Contact.Phone(PHONE)
    }

    private class Env(
        today: LocalDate = TODAY,
        store: SessionStore = InMemorySessionStore(),
        config: DataConfig = writesConfig(),
    ) {
        val http = FakeHttp()
        val layer = DataLayer(config, http, store, fixedClock(today))
        val server = ProvinceServer(READ_ROOT)
        val handshakeUrl: String = server.serviceUrl("HandshakeWS", "Handshake")
        val timestampUrl: String = server.serviceUrl("LoginWS", "GetTimestamp")
        val shortLoginUrl: String = server.serviceUrl("LoginWS", "AvisNetMobileShortLogin")

        fun entityUrl(entity: String, operation: String): String = server.entityUrl(entity, operation)

        fun bookingUrl(method: String): String = server.serviceUrl(BOOKING_SERVICE, method)

        fun urls(): List<String> = http.calls.map { it.url }
    }

    // ======================================================================================
    // Identity: one of everything
    // ======================================================================================

    /**
     * How many DISTINCT instances (by identity) of [type] are reachable from [root] through the fields of the project's own
     * classes (collections are not entered: they hold no collaborator, and the transport and the clock are not entered
     * either). Fields are read with reflection, private ones included.
     */
    private fun distinctInstances(root: Any, type: Class<*>): Int {
        val seen: MutableSet<Any> = java.util.Collections.newSetFromMap(IdentityHashMap())
        val found: MutableSet<Any> = java.util.Collections.newSetFromMap(IdentityHashMap())

        fun walk(value: Any?) {
            if (value == null || value is HttpPort || value is Clock || !value.javaClass.name.startsWith("dev.avisnet.next.")) return
            if (!seen.add(value)) return
            if (type.isInstance(value)) found += value
            var cls: Class<*>? = value.javaClass
            while (cls != null && cls.name.startsWith("dev.avisnet.next.")) {
                for (field in cls.declaredFields) {
                    if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
                    field.isAccessible = true
                    walk(field.get(value))
                }
                cls = cls.superclass
            }
        }
        walk(root)
        return found.size
    }

    private class Holder(val first: ProvinceClients, val second: ProvinceClients)

    @Test
    fun the_instance_counter_sees_two_instances_and_one_and_none() {
        val http = FakeHttp()
        val one = ProvinceClients(http)
        assertEquals(2, distinctInstances(Holder(ProvinceClients(http), ProvinceClients(http)), ProvinceClients::class.java))
        assertEquals(1, distinctInstances(Holder(one, one), ProvinceClients::class.java))
        assertEquals(0, distinctInstances(Holder(one, one), SessionManager::class.java))
    }

    @Test
    fun exactly_one_instance_of_each_shared_collaborator_is_reachable_from_the_layer() {
        val layer = Env().layer

        for (type in listOf(ProvinceClients::class.java, SessionManager::class.java, ProvinceRepository::class.java, AuthRepository::class.java, SignedAccess::class.java)) {
            assertEquals(1, distinctInstances(layer, type), "${type.simpleName}: one per layer, shared by everybody")
        }
        for (type in listOf(DonorRepository::class.java, AppointmentRepository::class.java, DonationRepository::class.java, ExamRepository::class.java, MembershipRepository::class.java, FormRepository::class.java, NotificationRepository::class.java, BookingRepository::class.java, DeviceRepository::class.java, ChoiceRepository::class.java)) {
            assertEquals(1, distinctInstances(layer, type), type.simpleName)
        }
    }

    @Test
    fun the_properties_always_return_the_same_instance() {
        val layer = Env().layer

        assertSame(layer.auth, layer.auth)
        assertSame(layer.provinces, layer.provinces)
        assertSame(layer.donor, layer.donor)
        assertSame(layer.appointments, layer.appointments)
        assertSame(layer.donations, layer.donations)
        assertSame(layer.exams, layer.exams)
        assertSame(layer.membership, layer.membership)
        assertSame(layer.forms, layer.forms)
        assertSame(layer.notifications, layer.notifications)
        assertSame(layer.booking, layer.booking)
        assertSame(layer.devices, layer.devices)
        assertSame(layer.choices, layer.choices)
    }

    @Test
    fun the_layer_exposes_exactly_the_twelve_repositories_and_nothing_else() {
        val getters = DataLayer::class.java.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
        assertEquals(
            mapOf(
                "getAppointments" to AppointmentRepository::class.java,
                "getAuth" to AuthRepository::class.java,
                "getBooking" to BookingRepository::class.java,
                "getChoices" to ChoiceRepository::class.java,
                "getDevices" to DeviceRepository::class.java,
                "getDonations" to DonationRepository::class.java,
                "getDonor" to DonorRepository::class.java,
                "getExams" to ExamRepository::class.java,
                "getForms" to FormRepository::class.java,
                "getMembership" to MembershipRepository::class.java,
                "getNotifications" to NotificationRepository::class.java,
                "getProvinces" to ProvinceRepository::class.java,
            ),
            getters.associate { it.name to it.returnType }.toSortedMap(),
            "no session manager, no signed access, no clients registry out of the layer",
        )
        val constructor = DataLayer::class.java.declaredConstructors.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.single()
        assertEquals(listOf(DataConfig::class.java, HttpPort::class.java, SessionStore::class.java, Clock::class.java, FilePort::class.java), constructor.parameterTypes.toList())
    }

    // ======================================================================================
    // The sharing, seen from the requests
    // ======================================================================================

    @Test
    fun wiring_shares_one_clients_registry() = guarded {
        // Two repositories, one clock calibration and one handshake: with a registry or a cache each there would be two.
        val env = Env(store = InMemorySessionStore(readSession()))
        env.http.enqueue(env.handshakeUrl, handshakeReply())
        env.http.enqueue(env.timestampUrl, timestampReply())
        env.http.enqueue(env.entityUrl("Donatore", "GetEntities"), entityOk("[]"))
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntitiesCount"), entityOk("0"))
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntities"), entityOk("[]"))
        env.http.enqueue(env.entityUrl("MobileNotifica", "GetEntities"), entityOk("[]"))
        env.http.enqueue(env.bookingUrl("GetElencoTipiPrelievo"), customOk("""{"TipiPrelievo":{"a":1}}"""))

        assertIs<DataResult.Success<*>>(env.layer.donor.tesserino())
        assertIs<DataResult.Success<*>>(env.layer.appointments.page(AppointmentDirection.UPCOMING))
        assertIs<DataResult.Success<*>>(env.layer.notifications.recent())
        assertIs<DataResult.Success<*>>(env.layer.booking.donationTypes())

        assertEquals(1, env.http.callsTo(env.timestampUrl).size, "one calibration of the clock for the four repositories")
        assertEquals(1, env.http.callsTo(env.handshakeUrl).size, "one handshake for the four repositories")
    }

    @Test
    fun the_login_and_the_reads_share_the_handshake_the_session_and_the_store() = guarded {
        val store = InMemorySessionStore()
        val env = Env(store = store)
        env.http.enqueue(env.handshakeUrl, handshakeReply())
        env.http.enqueue(env.shortLoginUrl, loginReply())
        env.http.enqueue(env.timestampUrl, timestampReply())
        env.http.enqueue(env.entityUrl("Donatore", "GetEntities"), entityOk("[]"))

        assertEquals(DataResult.Success(Unit), env.layer.auth.shortLogin(READ_PROVINCE, CONTACT, PIN))
        assertIs<DataResult.Success<*>>(env.layer.donor.tesserino())

        assertEquals(1, env.http.callsTo(env.handshakeUrl).size, "the handshake of the login is the one the read uses")
        assertEquals(1, store.saveCount, "one session manager: one save")
        assertEquals(
            listOf(env.handshakeUrl, env.shortLoginUrl, env.timestampUrl, env.entityUrl("Donatore", "GetEntities")),
            env.urls(),
        )
    }

    @Test
    fun the_access_guard_is_shared_so_a_double_tap_on_login_is_one_request() = guarded {
        val env = Env()
        env.http.enqueue(env.handshakeUrl, handshakeReply())
        val gate = env.http.enqueueGated(env.shortLoginUrl, loginReply())
        var second: DataResult<Unit>? = null

        val first = launch { env.layer.auth.shortLogin(READ_PROVINCE, CONTACT, PIN) }
        runCurrent()
        val tap = launch { second = env.layer.auth.shortLogin(READ_PROVINCE, CONTACT, PIN) }
        runCurrent()

        assertEquals(DataResult.Failure(DataError.AlreadyInProgress), second)
        assertEquals(1, env.http.callsTo(env.shortLoginUrl).size)
        gate.open()
        advanceUntilIdle()
        assertTrue(tap.isCompleted, "the second tap is done")
        assertTrue(first.isCompleted, "the first login is done")
        assertEquals(1, env.http.callsTo(env.shortLoginUrl).size)
    }

    @Test
    fun logout_in_auth_is_seen_by_every_repository() = guarded {
        val env = Env(store = InMemorySessionStore(readSession()))

        assertEquals(DataResult.Success(Unit), env.layer.auth.logout())

        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.layer.donor.tesserino())
        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.layer.appointments.next())
        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.layer.donations.latest())
        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.layer.notifications.recent())
        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.layer.booking.donationTypes())
        assertEquals(0, env.http.calls.size)
    }

    @Test
    fun end_to_end_read_only_flow() = guarded {
        val env = Env()
        env.http.fallback = { url ->
            check(url.startsWith(READ_TRACKER)) { "unexpected request" }
            trackerJson(provinces = listOf(trackerProvince(root = READ_ROOT)))
        }
        env.http.enqueue(env.handshakeUrl, handshakeReply())
        env.http.enqueue(env.shortLoginUrl, loginReply())
        env.http.enqueue(env.timestampUrl, timestampReply())
        env.http.enqueue(env.entityUrl("Donatore", "GetEntities"), entityOk(resultOf(donorRow())))
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntitiesCount"), entityOk("1"))
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntities"), entityOk(resultOf(appointmentRow())))
        env.http.enqueue(env.entityUrl("Donazione", "GetEntitiesCount"), entityOk("1"))
        env.http.enqueue(env.entityUrl("Donazione", "GetEntities"), entityOk(resultOf(donationRow())))
        env.http.enqueue(env.entityUrl("MobileNotifica", "GetEntities"), entityOk(resultOf(notificationRow())))

        val snapshot = (env.layer.provinces.tracker() as DataResult.Success).value
        val province = snapshot.info.provinces.single()
        assertIs<DataResult.Success<*>>(env.layer.provinces.select(province))
        assertEquals(DataResult.Success(Unit), env.layer.auth.shortLogin(province.toSelected(), CONTACT, PIN))
        val tesserino = assertNotNull((env.layer.donor.tesserino() as DataResult.Success).value)
        val appointments = (env.layer.appointments.page(AppointmentDirection.UPCOMING) as DataResult.Success).value
        val donations = (env.layer.donations.page() as DataResult.Success).value
        val notifications = (env.layer.notifications.recent() as DataResult.Success).value

        assertEquals("Sezione di Prova", tesserino.sectionName)
        assertEquals(1, appointments.items.size)
        assertEquals(1, donations.items.size)
        assertEquals(1, notifications.size)
        assertEquals("GET", env.http.calls.first().method)
        assertTrue(env.http.calls.first().url.startsWith(READ_TRACKER))
        assertEquals(
            listOf(
                env.handshakeUrl,
                env.shortLoginUrl,
                env.timestampUrl,
                env.entityUrl("Donatore", "GetEntities"),
                env.entityUrl("DonatoreAppuntamento", "GetEntitiesCount"),
                env.entityUrl("DonatoreAppuntamento", "GetEntities"),
                env.entityUrl("Donazione", "GetEntitiesCount"),
                env.entityUrl("Donazione", "GetEntities"),
                env.entityUrl("MobileNotifica", "GetEntities"),
            ),
            env.urls().drop(1),
        )
        for (method in WriteEnv.WRITE_METHODS) assertTrue(env.urls().none { it.endsWith("/$method") }, "no request to $method")

        assertEquals(DataResult.Success(Unit), env.layer.auth.logout())
        val before = env.http.calls.size
        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.layer.donor.tesserino())
        assertEquals(before, env.http.calls.size, "after the logout a read sends nothing")
        assertEquals(DataResult.Success(null), env.layer.auth.currentSession())
    }

    // ======================================================================================
    // The writes through the layer, and the clock
    // ======================================================================================

    @Test
    fun the_layer_built_with_the_default_config_cannot_write() = guarded {
        val http = FakeHttp()
        val layer = DataLayer(DataConfig(READ_TRACKER, READ_INSTALLED), http, InMemorySessionStore(readSession()), fixedClock(TODAY))

        assertEquals(DataResult.Failure(DataError.WritesDisabled), layer.booking.book(BOOKING_CHOICE, BOOKING_DAY, BOOKING_SLOT))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), layer.booking.cancel(BOOKING_TARGET))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), layer.devices.register(DEVICE))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), layer.choices.setPaperReport(true))
        assertEquals(0, http.calls.size)
    }

    @Test
    fun the_two_switches_of_the_config_reach_their_own_repository_only() = guarded {
        val http = FakeHttp()
        val layer = DataLayer(writesConfig(booking = false, device = true), http, InMemorySessionStore(readSession()), fixedClock(TODAY))
        val server = ProvinceServer(READ_ROOT)
        http.enqueue(server.serviceUrl("HandshakeWS", "Handshake"), handshakeReply())
        http.enqueue(server.serviceUrl(DEVICE_SERVICE, "SetDeviceID"), simpleReply(ok = true))

        assertEquals(DataResult.Success(Unit), layer.devices.register(DEVICE))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), layer.booking.cancel(BOOKING_TARGET))
        assertEquals(DataResult.Failure(DataError.WritesDisabled), layer.choices.setPaperReport(true))

        assertEquals(1, http.calls.count { it.url.endsWith("/SetDeviceID") })
        assertEquals(0, http.calls.count { it.url.endsWith("/CancellaPrenotazione") })
    }

    @Test
    fun the_injected_clock_reaches_the_wizard_and_the_notifications() = guarded {
        val today = LocalDate.of(2020, 2, 29)
        val env = Env(today = today, store = InMemorySessionStore(readSession()))
        env.http.enqueue(env.handshakeUrl, handshakeReply())
        env.http.enqueue(env.timestampUrl, timestampReply())
        env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customOk("""{"Mesi":{"a":"1"}}"""))
        env.http.enqueue(env.bookingUrl("GetSettimanePerDonazione"), customOk("""{"Settimane":{"a":"20200101-20200107"}}"""))
        env.http.enqueue(env.entityUrl("MobileNotifica", "GetEntities"), entityOk("[]"))
        val choice = BOOKING_CHOICE

        env.layer.booking.months(choice)
        env.layer.booking.weeks(choice, BookingId.of("1"))
        env.layer.notifications.recent()

        assertEquals(JsonPrimitive("20200229"), sentFields(env.http.callsTo(env.bookingUrl("GetMesiPerDonazione")).single())["StartDate"])
        assertEquals(JsonPrimitive("20200229"), sentFields(env.http.callsTo(env.bookingUrl("GetSettimanePerDonazione")).single())["StartDate"])
        assertEquals("20200214", sentArgument(env.http.callsTo(env.entityUrl("MobileNotifica", "GetEntities")).single()).getValue("DaData").jsonPrimitive.content)
    }

    @Test
    fun the_injected_clock_drives_the_server_clocks_the_tracker_buster_and_the_appointments() = guarded {
        // 2020-01-01: far from the system date, so a repository that reads the system clock is told apart.
        val today = LocalDate.of(2020, 1, 1)
        val clock = fixedClock(today)
        val env = Env(today = today, store = InMemorySessionStore(readSession()))
        env.http.fallback = { url ->
            check(url.startsWith(READ_TRACKER)) { "unexpected request" }
            trackerJson()
        }
        env.http.enqueue(env.handshakeUrl, handshakeReply())
        env.http.enqueue(env.timestampUrl, timestampReply())
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntitiesCount"), entityOk("2"))
        env.http.enqueue(env.entityUrl("DonatoreAppuntamento", "GetEntities"), entityOk(resultOf(appointmentRow(date = "20200115", number = 1), appointmentRow(date = "20191231", number = 2))))
        env.http.enqueue(env.bookingUrl("GetMesiPerDonazione"), customOk("""{"Mesi":{"a":"1"}}"""))

        env.layer.provinces.tracker()
        val page = (env.layer.appointments.page(AppointmentDirection.UPCOMING) as DataResult.Success).value
        env.layer.booking.months(BOOKING_CHOICE)

        assertEquals("$READ_TRACKER?ts=${clock.millis()}", env.http.calls.first().url, "the cache-buster is the injected clock")
        assertEquals(listOf(2, 1), page.items.map { it.key!!.number }, "20191231 is one day from 2020-01-01, 20200115 is fourteen")
        // The server clock is calibrated against the injected device clock: the signed timestamp is the server's, to the millisecond.
        val signed = sentFields(env.http.callsTo(env.bookingUrl("GetMesiPerDonazione")).single())
        assertEquals(SERVER_TIMESTAMP, signed.getValue("Timestamp").jsonPrimitive.content)
    }

    // ======================================================================================
    // Surface
    // ======================================================================================

    private val layerClasses: List<Class<*>> = listOf(
        DataLayer::class.java,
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

    /** The types in the public surface of [cls] (methods, public constructors, ALL fields) whose name starts with a prefix of [prefixes]. */
    private fun typesWithPrefix(cls: Class<*>, prefixes: List<String>): List<String> {
        val names = mutableListOf<String>()
        for (method in publicApiMethods(cls)) {
            names += method.genericParameterTypes.map { it.typeName }
            names += method.genericReturnType.typeName
        }
        for (constructor in cls.declaredConstructors.filter { Modifier.isPublic(it.modifiers) }) names += constructor.genericParameterTypes.map { it.typeName }
        for (field in cls.declaredFields) names += field.genericType.typeName
        return names.filter { name -> prefixes.any { prefix -> prefix in name } }
    }

    private class FakeRepository {
        @Suppress("unused")
        fun read(input: InputStream): InputStream = input
    }

    @Test
    fun datalayer_does_not_depend_on_okhttp_types() {
        val prefixes = listOf("okhttp" + "3.", "ok" + "io.")
        for (cls in layerClasses) assertEquals(emptyList(), typesWithPrefix(cls, prefixes), "${cls.simpleName} shows an OkHttp or Okio type")
    }

    @Test
    fun the_type_guard_fails_on_a_fake_class() {
        assertEquals(listOf("java.io.InputStream", "java.io.InputStream"), typesWithPrefix(FakeRepository::class.java, listOf("java.io.")))
    }

    /** The classes whose public constructors can be called without a `SignedAccess` (which only `DataLayer` has). */
    private fun constructibleFromOutside(classes: List<Class<*>>): List<String> = classes.filter { cls ->
        cls.declaredConstructors.any { constructor ->
            Modifier.isPublic(constructor.modifiers) && !constructor.isSynthetic && SignedAccess::class.java !in constructor.parameterTypes
        }
    }.map { it.simpleName }

    @Test
    fun repositories_are_built_only_by_DataLayer() {
        // An `internal` constructor is public in the bytecode: what the compiler enforces is that a public constructor
        // cannot take the internal `SignedAccess`. Every repository of the signed access takes it, so `:app` cannot build one.
        val withAccess = listOf(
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
        )
        assertEquals(emptyList(), constructibleFromOutside(withAccess))
        // Not vacuous: the guard sees a class that anyone can build.
        assertEquals(listOf("FakeRepository"), constructibleFromOutside(listOf(FakeRepository::class.java)))
    }
}
