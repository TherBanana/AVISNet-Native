package dev.avisnet.next.protocol

import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive

/**
 * Guards over the whole API surface: the reads never reach a write endpoint, and the writes are
 * the only functions that carry [ServerStateChange].
 */
class ApiGuardsTest {
    private val writeMethods = listOf("PrenotaOrario", "CancellaPrenotazione", "PrenotaOrarioEsami", "CancellaPrenotazioneEsami", "SetDeviceID", "SetLanguageDonatore", "SetDisponibilita", "SetInvioReferto", "SetRinunciaBenemerenze")
    private val today = LocalDate.of(2026, 12, 18)

    /** An envelope that satisfies `Replies.custom` and `Replies.entity` at once: all levels ok, no data. */
    private val genericOkReply: String = run {
        val ok = """{"OperationOK":true,"Error":null}"""
        val reply = """{"BaseOR":$ok,"LoginOR":$ok,"MethodOR":$ok,"BaseOperationReply":$ok,"LoginOperationReply":$ok,"OperationReply":$ok}"""
        // ASMX gives `d` as a JSON string holding the reply.
        """{"d":${JsonPrimitive(reply)}}"""
    }

    @Test
    fun read_apis_never_call_write_endpoints() = runTest {
        val env = ApiTestEnv()
        env.http.fallback = { genericOkReply }
        val credentials = env.credentials
        val booking = BookingApi(env.client)
        val choice = BookingChoice(BookingId.of("7", isNumber = true), BookingId.of("1"))
        val target = BookingTarget(BookingKey("12", "77"), isProposal = false)

        // Every read of the ten APIs.
        val donor = DonorApi(env.client)
        donor.fetchProfile(credentials)
        donor.fetchSectionName(credentials, 12)
        val appointments = AppointmentsApi(env.client)
        appointments.count(credentials, AppointmentDirection.UPCOMING)
        appointments.list(credentials, AppointmentDirection.UPCOMING)
        appointments.list(credentials, AppointmentDirection.PAST)
        val donations = DonationsApi(env.client)
        donations.count(credentials)
        donations.list(credentials)
        donations.latest(credentials)
        donations.detail(credentials, RecordKey(12, 77))
        val exams = ExamsApi(env.client)
        exams.list(credentials)
        exams.last(credentials)
        SuspensionsApi(env.client).list(credentials, 10)
        MeritsApi(env.client).list(credentials, 10)
        MeritsApi(env.client).latest(credentials)
        SectionApi(env.client).mine(credentials)
        FormsApi(env.client).categories(credentials)
        FormsApi(env.client).documents(credentials, 3)
        NotificationsApi(env.client).list(credentials, today.minusDays(30))
        LanguageApi(env.client).get(credentials)
        booking.donationTypes(credentials)
        booking.places(credentials)
        booking.months(credentials, choice, today)
        booking.weeks(credentials, choice, today, BookingId.of("202612"), replacing = target)
        booking.days(credentials, choice, BookingWeek("w", today, today.plusDays(6)))
        booking.timeSlots(credentials, choice, today)
        booking.existingBooking(credentials, target)

        val urls = env.http.calls.map { it.url }
        for (write in writeMethods) {
            assertTrue(urls.none { it.endsWith("/$write") }, "a read called $write")
        }
        // Every read was in fact exercised (the guard is not vacuous), each on its own endpoint.
        val expected = listOf(
            env.server.entityUrl("Donatore", "GetEntities"),
            env.server.entityUrl("Sezione", "ReadByKey"),
            env.server.entityUrl("DonatoreAppuntamento", "GetEntitiesCount"),
            env.server.entityUrl("DonatoreAppuntamento", "GetEntities"),
            env.server.entityUrl("Donazione", "GetEntitiesCount"),
            env.server.entityUrl("Donazione", "GetEntities"),
            env.server.serviceUrl("DonatoreEsameWS", "GetElencoEsamiPerDonatore"),
            env.server.serviceUrl("DonatoreEsameWS", "GetElencoRefertiPerEsami"),
            env.server.entityUrl("DonatoreSospensione", "GetEntities"),
            env.server.entityUrl("DonatoreBenemerenza", "GetEntities"),
            env.server.entityUrl("Sezione", "GetEntities"),
            env.server.entityUrl("MobileCategoriaDocumento", "GetEntities"),
            env.server.entityUrl("MobileDocumento", "GetEntities"),
            env.server.entityUrl("MobileNotifica", "GetEntities"),
            env.server.serviceUrl("LanguageWS", "GetLanguageDonatore"),
            env.server.serviceUrl("CalendarioDonatoreWS", "GetElencoTipiPrelievo"),
            env.server.serviceUrl("CalendarioDonatoreWS", "GetElencoSediPrelievo"),
            env.server.serviceUrl("CalendarioDonatoreWS", "GetMesiPerDonazione"),
            env.server.serviceUrl("CalendarioDonatoreWS", "GetSettimanePerDonazione"),
            env.server.serviceUrl("CalendarioDonatoreWS", "GetGiorniPerDonazione"),
            env.server.serviceUrl("CalendarioDonatoreWS", "GetFasceOrariePerDonazione"),
            env.server.serviceUrl("CalendarioDonatoreWS", "GetPrenotazioneInfo"),
        )
        for (url in expected) {
            assertTrue(url in urls, "read endpoint not called: $url")
        }
        // Nothing else was called either: no calibration (already calibrated), no surprise endpoint.
        assertEquals(expected.toSet(), urls.toSet())
    }

    @Test
    fun write_operations_carry_ServerStateChange_and_reads_do_not() {
        val apis = listOf(
            DonorApi::class.java,
            AppointmentsApi::class.java,
            DonationsApi::class.java,
            ExamsApi::class.java,
            SuspensionsApi::class.java,
            MeritsApi::class.java,
            SectionApi::class.java,
            FormsApi::class.java,
            NotificationsApi::class.java,
            LanguageApi::class.java,
            ChoicesApi::class.java,
            BookingApi::class.java,
        )
        val writes = mutableSetOf<String>()
        val reads = mutableSetOf<String>()
        for (api in apis) {
            for (method in api.publicApiMethods()) {
                val name = "${api.simpleName}.${method.name}"
                if (method.isAnnotationPresent(ServerStateChange::class.java)) writes += name else reads += name
            }
        }

        assertEquals(
            setOf("BookingApi.book", "BookingApi.cancel", "NotificationsApi.registerDevice", "LanguageApi.set", "ChoicesApi.setAvailability", "ChoicesApi.setPaperReport", "ChoicesApi.setWaivesMerits"),
            writes,
        )
        // The reads are the exact set below: a public method added later (a write without the annotation,
        // say) fails here until it is classified, and `read_apis_never_call_write_endpoints` exercises it.
        assertEquals(
            setOf(
                "DonorApi.fetchProfile", "DonorApi.fetchSectionName",
                "AppointmentsApi.count", "AppointmentsApi.list",
                "DonationsApi.count", "DonationsApi.list", "DonationsApi.latest", "DonationsApi.detail",
                "ExamsApi.list", "ExamsApi.last",
                "SuspensionsApi.list", "MeritsApi.list", "MeritsApi.latest", "SectionApi.mine",
                "FormsApi.categories", "FormsApi.documents",
                "NotificationsApi.list",
                "LanguageApi.get",
                "BookingApi.donationTypes", "BookingApi.places", "BookingApi.months", "BookingApi.weeks",
                "BookingApi.days", "BookingApi.timeSlots", "BookingApi.existingBooking",
            ),
            reads,
        )
        assertFalse(reads.any { it.endsWith(".book") || it.endsWith(".cancel") })
    }

    @Test
    fun the_scanned_classes_are_every_Api_class_of_the_main_sources() {
        val declared = File("src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { API_CLASS.findAll(it.readText()).map { match -> match.groupValues[1] } }
            .toSet()

        // LoginApi is left out on purpose: it is the login flow (PIN and credentials), not a donor API;
        // it has its own tests (LoginApiTest).
        assertEquals(
            setOf("DonorApi", "AppointmentsApi", "DonationsApi", "ExamsApi", "SuspensionsApi", "MeritsApi", "SectionApi", "FormsApi", "NotificationsApi", "LanguageApi", "ChoicesApi", "BookingApi"),
            declared - "LoginApi",
        )
        assertTrue("LoginApi" in declared, "the scan must see the Api classes at all")
    }

    private companion object {
        val API_CLASS = Regex("""(?m)^class (\w+Api)\b""")
    }

    /** Public, declared, non-synthetic methods: the compiler's `$default` bridges are synthetic and excluded. */
    private fun Class<*>.publicApiMethods(): List<Method> =
        declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && !it.isBridge }
}
