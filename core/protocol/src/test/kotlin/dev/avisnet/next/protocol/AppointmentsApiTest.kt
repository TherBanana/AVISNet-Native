package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class AppointmentsApiTest {
    // ---- fixtures: synthetic data only ----

    private fun text(value: String): JsonPrimitive = JsonPrimitive(value)

    /** An appointment with every key the contract lists (docs/api/10-v1-endpoints.md, 5.1), synthetic values. */
    private val fullAppointment: JsonObject = JsonObject(
        linkedMapOf<String, JsonElement>(
            "IDSezione" to JsonPrimitive(12),
            "Numero" to JsonPrimitive(77),
            "Tipo" to JsonPrimitive(1),
            "Passato" to JsonPrimitive(false),
            "DataXCG" to text("20261218"),
            "OraXCG" to text("08:30"),
            "Dove" to text("Centro Trasfusionale"),
            "Cosa" to text("Donazione"),
            "Mobile" to JsonPrimitive(false),
            "ConEsame" to JsonPrimitive(false),
            "ConDonazione" to JsonPrimitive(true),
            "IDSezioneEsame" to JsonPrimitive(12),
            "NumeroEsame" to JsonPrimitive(501),
            "IDSezioneDonazione" to JsonPrimitive(12),
            "NumeroDonazione" to JsonPrimitive(902),
        ),
    )

    private fun appointment(vararg changes: Pair<String, JsonElement>): JsonObject = JsonObject(fullAppointment + changes)

    private fun appointmentWithout(vararg keys: String): JsonObject = JsonObject(fullAppointment - keys.toSet())

    private fun resultOf(vararg items: JsonObject): String = JsonArray(items.toList()).toString()

    /** Parses [item] through the wire path: one list call whose `Result` holds only it. */
    private suspend fun parsed(item: JsonObject): Appointment {
        val env = ApiTestEnv()
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", resultOf(item))
        return AppointmentsApi(env.client).list(env.credentials, AppointmentDirection.UPCOMING).single()
    }

    private fun assertMalformed(error: Throwable) {
        val e = assertIs<ProtocolException>(error)
        assertIs<ProtocolError.Malformed>(e.error)
        assertNull(e.cause)
        assertTrue(e.message.orEmpty().startsWith("Malformed reply:"), "unexpected message: ${e.message}")
    }

    private val countUrl = "https://example.test/avis/Server/WebServices/DonatoreAppuntamentoWS.asmx/GetEntitiesCount"
    private val listUrl = "https://example.test/avis/Server/WebServices/DonatoreAppuntamentoWS.asmx/GetEntities"

    private fun expectedArgument(maxRows: Int, prossimi: Int): JsonElement = Json.parseToJsonElement(
        """
        {"MaxRows":$maxRows,"OrderByExpression":"Data DESC","StartPage":0,"StartRow":null,
         "Prossimi":$prossimi,"IDSezioneDonatore":12,"NumeroDonatore":3456}
        """.trimIndent(),
    )

    // ---- request ----

    @Test
    fun count_sends_the_documented_argument_for_upcoming_and_past() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("DonatoreAppuntamento", "GetEntitiesCount", "4")
        env.enqueueEntity("DonatoreAppuntamento", "GetEntitiesCount", "2")
        val api = AppointmentsApi(env.client)

        api.count(env.credentials, AppointmentDirection.UPCOMING)
        api.count(env.credentials, AppointmentDirection.PAST)

        assertEquals(listOf(countUrl, countUrl), env.http.calls.map { it.url })
        val upcoming = env.sentEntity("DonatoreAppuntamento", "GetEntitiesCount", 0)
        val past = env.sentEntity("DonatoreAppuntamento", "GetEntitiesCount", 1)
        assertEquals(expectedArgument(maxRows = 10, prossimi = 1), upcoming["Argument"])
        assertEquals(expectedArgument(maxRows = 10, prossimi = -1), past["Argument"])
        assertEquals(JsonNull, upcoming.getValue("Argument").jsonObject["StartRow"])
        assertEquals(JsonPrimitive("it-IT"), upcoming["Locale"])
        // Prossimi is a number (1 / -1), neither a boolean nor a string; so are the donor key parts.
        for (sent in listOf(upcoming, past)) {
            val argument = sent.getValue("Argument").jsonObject
            for (key in listOf("Prossimi", "IDSezioneDonatore", "NumeroDonatore", "MaxRows", "StartPage")) {
                val value = argument.getValue(key)
                assertIs<JsonPrimitive>(value)
                assertFalse(value.isString, "$key must be a JSON number")
                assertTrue(value.content.toIntOrNull() != null, "$key must be an integer")
            }
        }
        assertEquals(JsonPrimitive(1), upcoming.getValue("Argument").jsonObject["Prossimi"])
        assertEquals(JsonPrimitive(-1), past.getValue("Argument").jsonObject["Prossimi"])
    }

    @Test
    fun list_sends_GetEntities_argument_with_max_rows() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", "[]")
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", "[]")
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", "[]")
        val api = AppointmentsApi(env.client)

        api.list(env.credentials, AppointmentDirection.UPCOMING)
        api.list(env.credentials, AppointmentDirection.PAST, maxRows = 20)
        api.list(env.credentials, AppointmentDirection.UPCOMING, maxRows = 30)

        assertEquals(listOf(listUrl, listUrl, listUrl), env.http.calls.map { it.url })
        assertEquals(10, AppointmentsApi.DEFAULT_PAGE_SIZE)
        assertEquals(expectedArgument(maxRows = 10, prossimi = 1), env.sentEntity("DonatoreAppuntamento", "GetEntities", 0)["Argument"])
        assertEquals(expectedArgument(maxRows = 20, prossimi = -1), env.sentEntity("DonatoreAppuntamento", "GetEntities", 1)["Argument"])
        assertEquals(expectedArgument(maxRows = 30, prossimi = 1), env.sentEntity("DonatoreAppuntamento", "GetEntities", 2)["Argument"])
    }

    @Test
    fun list_rejects_non_positive_max_rows() = runTest {
        val env = ApiTestEnv()
        val api = AppointmentsApi(env.client)

        for (bad in listOf(0, -1, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("maxRows $bad") {
                api.list(env.credentials, AppointmentDirection.UPCOMING, maxRows = bad)
            }
        }
        // Nothing was sent.
        assertTrue(env.http.calls.isEmpty())
    }

    @Test
    fun direction_wire_values_are_the_documented_numbers() {
        assertEquals(1, AppointmentDirection.UPCOMING.wire)
        assertEquals(-1, AppointmentDirection.PAST.wire)
        assertEquals(2, AppointmentDirection.entries.size)
    }

    @Test
    fun application_error_is_thrown_as_ProtocolException() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntityError("DonatoreAppuntamento", "GetEntitiesCount", "Errore di prova")
        env.enqueueEntityError("DonatoreAppuntamento", "GetEntities", "Altro errore")
        val api = AppointmentsApi(env.client)

        val count = assertFailsWith<ProtocolException> { api.count(env.credentials, AppointmentDirection.UPCOMING) }
        val list = assertFailsWith<ProtocolException> { api.list(env.credentials, AppointmentDirection.UPCOMING) }

        assertEquals(ProtocolError.Application("Errore di prova"), count.error)
        assertEquals(ProtocolError.Application("Altro errore"), list.error)
    }

    // ---- count ----

    @Test
    fun count_reads_number_numeric_string_and_null() = runTest {
        // [RF1]
        val expected = listOf("3" to 3, "\"3\"" to 3, "\" 3 \"" to 3, "null" to 0, null to 0, "0" to 0, "-4" to 0)
        for ((resultJson, count) in expected) {
            val env = ApiTestEnv()
            env.enqueueEntity("DonatoreAppuntamento", "GetEntitiesCount", resultJson)

            assertEquals(count, AppointmentsApi(env.client).count(env.credentials, AppointmentDirection.PAST), "Result $resultJson")
        }
    }

    @Test
    fun count_non_numeric_result_is_Malformed_without_content() = runTest {
        for (resultJson in listOf("\"SECRET-TEXT\"", "[]", "[3]", """{"n":3}""", "2.5", "true")) {
            val env = ApiTestEnv()
            env.enqueueEntity("DonatoreAppuntamento", "GetEntitiesCount", resultJson)

            val e = assertFailsWith<ProtocolException>("Result $resultJson") {
                AppointmentsApi(env.client).count(env.credentials, AppointmentDirection.UPCOMING)
            }

            assertMalformed(e)
            assertNoLeak(e, listOf("SECRET-TEXT"))
        }
    }

    // ---- parsing ----

    @Test
    fun list_parses_a_full_appointment() = runTest {
        val item = parsed(fullAppointment)

        assertEquals(
            Appointment(
                key = RecordKey(12, 77),
                type = AppointmentType.SCHEDULED,
                isPast = false,
                date = LocalDate.of(2026, 12, 18),
                time = LocalTime.of(8, 30),
                place = "Centro Trasfusionale",
                activity = "Donazione",
                isMobile = false,
                hasExam = false,
                hasDonation = true,
                examKey = RecordKey(12, 501),
                donationKey = RecordKey(12, 902),
            ),
            item,
        )
        // A past appointment followed by a donation, created from the mobile app.
        val past = parsed(
            appointment(
                "Tipo" to JsonPrimitive(2),
                "Passato" to JsonPrimitive(true),
                "Mobile" to JsonPrimitive(true),
                "ConEsame" to JsonPrimitive(true),
                "DataXCG" to text("20250310"),
                "OraXCG" to text("9:05"),
            ),
        )
        assertEquals(AppointmentType.EXAMS, past.type)
        assertTrue(past.isPast)
        assertTrue(past.isMobile)
        assertTrue(past.hasExam)
        assertEquals(LocalDate.of(2025, 3, 10), past.date)
        assertEquals(LocalTime.of(9, 5), past.time)
    }

    @Test
    fun list_maps_every_tipo_code_and_unknown_to_NONE() = runTest {
        val known = listOf(
            0 to AppointmentType.NONE,
            1 to AppointmentType.SCHEDULED,
            2 to AppointmentType.EXAMS,
            3 to AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT,
            4 to AppointmentType.PROPOSAL,
            5 to AppointmentType.WAITING_LIST,
            6 to AppointmentType.APPROVED_FROM_PROPOSAL,
            7 to AppointmentType.APPROVED_FROM_CONVOCATION,
            8 to AppointmentType.APPROVED_FROM_WAITING_LIST,
        )
        for ((code, type) in known) {
            assertEquals(type, parsed(appointment("Tipo" to JsonPrimitive(code))).type, "Tipo $code")
            assertEquals(type, parsed(appointment("Tipo" to text(code.toString()))).type, "Tipo \"$code\"")
            assertEquals(code, type.code)
            assertEquals(type, AppointmentType.fromCode(code))
        }
        assertEquals(known.map { it.second }, AppointmentType.entries.toList())

        // Beyond 8, negative, not a number, null or absent: not recognised.
        for (other in listOf<JsonElement>(JsonPrimitive(9), JsonPrimitive(-1), JsonPrimitive(1000), text("x"), text(""), text("1.5"), JsonNull)) {
            assertEquals(AppointmentType.NONE, parsed(appointment("Tipo" to other)).type, "Tipo $other")
        }
        assertEquals(AppointmentType.NONE, parsed(appointmentWithout("Tipo")).type)
        // The rest of the item is still read.
        assertEquals("Centro Trasfusionale", parsed(appointment("Tipo" to JsonPrimitive(9))).place)

        assertEquals(AppointmentType.NONE, AppointmentType.fromCode(null))
        assertEquals(AppointmentType.NONE, AppointmentType.fromCode(9))
        assertEquals(AppointmentType.NONE, AppointmentType.fromCode(-1))
        assertEquals(AppointmentType.NONE, AppointmentType.fromCode(Int.MIN_VALUE))
        assertEquals(AppointmentType.NONE, AppointmentType.fromCode(Int.MAX_VALUE))
    }

    @Test
    fun no_date_sentinels_and_bad_formats_give_null_date_and_time() = runTest {
        // [RF3]
        val badDates = listOf<JsonElement?>(
            text("00000000"),
            text("00010101"),
            text("2026-12-18"),
            text("20261218083000"),
            text("20261340"),
            text("181226"),
            text(""),
            text("   "),
            text("Nessun valore"),
            text("null"),
            JsonNull,
            JsonObject(emptyMap()),
            null,
        )
        // NOTE: a DataXCG that is not exactly 8 digits (12, 14, 17...) reads as null on purpose (strict parseDate8,
        // plan ruling). The legacy (non-strict moment) reads the first 8 digits of any length: whether the
        // server ever sends longer values is open, see docs/api/99-open-questions.md (C10).
        for (bad in badDates) {
            val item = parsed(if (bad == null) appointmentWithout("DataXCG") else appointment("DataXCG" to bad))
            assertNull(item.date, "DataXCG $bad")
            // The time and the other fields are not affected.
            assertEquals(LocalTime.of(8, 30), item.time, "DataXCG $bad")
            assertEquals("Centro Trasfusionale", item.place, "DataXCG $bad")
            assertEquals(RecordKey(12, 77), item.key, "DataXCG $bad")
        }

        val badTimes = listOf<JsonElement?>(
            text("25:99"),
            text("24:00"),
            text("10:15:00"),
            text("0830"),
            text("8:3"),
            text("00000000"),
            text(""),
            text("Nessun valore"),
            JsonNull,
            JsonPrimitive(830),
            null,
        )
        for (bad in badTimes) {
            val item = parsed(if (bad == null) appointmentWithout("OraXCG") else appointment("OraXCG" to bad))
            assertNull(item.time, "OraXCG $bad")
            assertEquals(LocalDate.of(2026, 12, 18), item.date, "OraXCG $bad")
        }

        // Surrounding blanks are trimmed; a single-digit hour is accepted (`H:mm`).
        val trimmed = parsed(appointment("DataXCG" to text(" 20261218 "), "OraXCG" to text(" 8:05 ")))
        assertEquals(LocalDate.of(2026, 12, 18), trimmed.date)
        assertEquals(LocalTime.of(8, 5), trimmed.time)
    }

    @Test
    fun placeholder_place_and_activity_become_null() = runTest {
        // [RF2]
        val placeholders = listOf<JsonElement?>(
            text("Nessun valore"),
            text(" NESSUN VALORE "),
            text(""),
            text("   "),
            text("null"),
            text("undefined"),
            JsonNull,
            JsonObject(emptyMap()),
            JsonArray(emptyList()),
            null,
        )
        for (placeholder in placeholders) {
            val item = parsed(
                if (placeholder == null) {
                    appointmentWithout("Dove", "Cosa")
                } else {
                    appointment("Dove" to placeholder, "Cosa" to placeholder)
                },
            )
            assertNull(item.place, "Dove $placeholder")
            assertNull(item.activity, "Cosa $placeholder")
            // The rest of the item is read.
            assertEquals(LocalDate.of(2026, 12, 18), item.date)
        }

        // The two fields are independent, and real values are trimmed.
        val onlyPlace = parsed(appointment("Dove" to text("  Sede Prova "), "Cosa" to text("Nessun valore")))
        assertEquals("Sede Prova", onlyPlace.place)
        assertNull(onlyPlace.activity)
    }

    @Test
    fun key_is_null_when_a_part_is_missing_but_the_item_is_kept() = runTest {
        val missingSection = parsed(appointmentWithout("IDSezione"))
        assertNull(missingSection.key)
        assertEquals("Centro Trasfusionale", missingSection.place)

        assertNull(parsed(appointmentWithout("Numero")).key)
        assertNull(parsed(appointment("Numero" to text("abc"))).key)
        assertNull(parsed(appointment("IDSezione" to JsonNull)).key)
        assertNull(parsed(appointment("Numero" to text("1.5"))).key)

        // Numeric strings are keys, as in the other models.
        assertEquals(RecordKey(12, 77), parsed(appointment("IDSezione" to text("12"), "Numero" to text(" 77 "))).key)

        // The linked exam and donation keys follow the same rule, each on its own.
        val noExam = parsed(appointment("IDSezioneEsame" to JsonNull))
        assertNull(noExam.examKey)
        assertEquals(RecordKey(12, 902), noExam.donationKey)
        assertEquals(RecordKey(12, 77), noExam.key)

        val noDonation = parsed(appointment("NumeroDonazione" to JsonNull))
        assertEquals(RecordKey(12, 501), noDonation.examKey)
        assertNull(noDonation.donationKey)

        val none = parsed(appointmentWithout("IDSezioneEsame", "NumeroEsame", "IDSezioneDonazione", "NumeroDonazione"))
        assertNull(none.examKey)
        assertNull(none.donationKey)
        assertEquals(RecordKey(12, 77), none.key)
    }

    @Test
    fun flags_accept_booleans_numbers_and_text() = runTest {
        val item = parsed(
            appointment(
                "Passato" to text("true"),
                "Mobile" to JsonPrimitive(1),
                "ConEsame" to text("0"),
                "ConDonazione" to text("TRUE"),
            ),
        )
        assertTrue(item.isPast)
        assertTrue(item.isMobile)
        assertFalse(item.hasExam)
        assertTrue(item.hasDonation)

        val other = parsed(
            appointment(
                "Passato" to JsonPrimitive(false),
                "Mobile" to JsonPrimitive(0),
                "ConEsame" to text("1"),
                "ConDonazione" to text("false"),
            ),
        )
        assertFalse(other.isPast)
        assertFalse(other.isMobile)
        assertTrue(other.hasExam)
        assertFalse(other.hasDonation)

        // Absent, null or unreadable flags are false (a missing `Passato` is not "past").
        val flagKeys = listOf("Passato", "Mobile", "ConEsame", "ConDonazione")
        val absent = parsed(appointmentWithout(*flagKeys.toTypedArray()))
        for (flag in listOf(absent.isPast, absent.isMobile, absent.hasExam, absent.hasDonation)) assertFalse(flag)
        for (unreadable in listOf<JsonElement>(JsonNull, text("forse"), text(""), text("Nessun valore"), JsonObject(emptyMap()), JsonPrimitive(2))) {
            val item = parsed(appointment(*flagKeys.map { it to unreadable }.toTypedArray()))
            for (flag in listOf(item.isPast, item.isMobile, item.hasExam, item.hasDonation)) assertFalse(flag, "flag $unreadable")
        }
    }

    @Test
    fun unknown_fields_are_ignored() = runTest {
        val withExtras = JsonObject(
            fullAppointment + mapOf(
                "CampoNuovo" to text("valore"),
                "Annidato" to Json.parseToJsonElement("""{"Dove":"Altro","Lista":[1,2]}"""),
                "Nullo" to JsonNull,
            ),
        )

        assertEquals(parsed(fullAppointment), parsed(withExtras))
    }

    @Test
    fun empty_null_and_absent_result_give_empty_list() = runTest {
        // [RF1]
        for (resultJson in listOf("[]", "null", null)) {
            val env = ApiTestEnv()
            env.enqueueEntity("DonatoreAppuntamento", "GetEntities", resultJson)

            val result = AppointmentsApi(env.client).list(env.credentials, AppointmentDirection.PAST)

            assertEquals(emptyList(), result, "Result $resultJson")
        }
    }

    @Test
    fun an_item_with_only_unknown_or_empty_fields_is_kept_as_an_empty_appointment() = runTest {
        // [RF1][RF2] A donor can have a sparse row: it is shown (with "no date" text), not dropped.
        val env = ApiTestEnv()
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", "[{},{\"Tipo\":null,\"Dove\":\"Nessun valore\"}]")

        val items = AppointmentsApi(env.client).list(env.credentials, AppointmentDirection.UPCOMING)

        val empty = Appointment(
            key = null,
            type = AppointmentType.NONE,
            isPast = false,
            date = null,
            time = null,
            place = null,
            activity = null,
            isMobile = false,
            hasExam = false,
            hasDonation = false,
            examKey = null,
            donationKey = null,
        )
        assertEquals(listOf(empty, empty), items)
    }

    @Test
    fun non_object_items_are_Malformed_without_content() = runTest {
        val secrets = listOf("SECRET-TEXT", "Centro Trasfusionale", "20261218", "12|77")
        val results = listOf(
            "\"SECRET-TEXT\"",
            "42",
            "true",
            """{"Dove":"Centro Trasfusionale","DataXCG":"20261218"}""",
            "[1]",
            """["SECRET-TEXT"]""",
            "[null]",
            """[[{"Dove":"Centro Trasfusionale"}]]""",
            // One good item does not hide a bad one: the contract changed, say so.
            """[{"IDSezione":12,"Numero":77,"Dove":"Centro Trasfusionale"},"SECRET-TEXT"]""",
            """[{"IDSezione":12,"Numero":77},null]""",
        )
        for (resultJson in results) {
            val env = ApiTestEnv()
            env.enqueueEntity("DonatoreAppuntamento", "GetEntities", resultJson)

            val e = assertFailsWith<ProtocolException>("Result $resultJson") {
                AppointmentsApi(env.client).list(env.credentials, AppointmentDirection.UPCOMING)
            }

            assertMalformed(e)
            assertNoLeak(e, secrets)
        }
    }

    @Test
    fun server_order_is_preserved() = runTest {
        val env = ApiTestEnv()
        // Neither ascending nor descending by date, nor by key: the list keeps the server's order.
        val items = listOf(
            appointment("Numero" to JsonPrimitive(3), "DataXCG" to text("20261220")),
            appointment("Numero" to JsonPrimitive(1), "DataXCG" to text("20261218")),
            appointment("Numero" to JsonPrimitive(2), "DataXCG" to text("20270105")),
            appointment("Numero" to JsonPrimitive(9), "DataXCG" to text("00000000")),
            appointment("Numero" to JsonPrimitive(4), "DataXCG" to text("20261218")),
        )
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", resultOf(*items.toTypedArray()))

        val result = AppointmentsApi(env.client).list(env.credentials, AppointmentDirection.UPCOMING)

        assertEquals(listOf(3, 1, 2, 9, 4), result.map { it.key?.number })
        assertEquals(
            listOf(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 18), LocalDate.of(2027, 1, 5), null, LocalDate.of(2026, 12, 18)),
            result.map { it.date },
        )
    }

    @Test
    fun localized_place_text_passes_through_unchanged() = runTest {
        // [RF4]
        val env = ApiTestEnv(locale = "de-DE")
        val places = listOf(
            "Ospedale di Bolzano/Bozen - Blutspendezentrum Süd",
            "Mühlbach/Rio di Pusteria",
            "Sede d'Angelo",
            "Hauptstraße 5",
            "CENTRO prelievi",
        )
        val items = places.map { appointment("Dove" to text(it), "Cosa" to text("Spende für $it")) }
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", resultOf(*items.toTypedArray()))

        val result = AppointmentsApi(env.client).list(env.credentials, AppointmentDirection.UPCOMING)

        assertEquals(JsonPrimitive("de-DE"), env.sentEntity("DonatoreAppuntamento", "GetEntities")["Locale"])
        assertEquals(places, result.map { it.place })
        assertEquals(places.map { "Spende für $it" }, result.map { it.activity })
    }

    // ---- privacy ----

    @Test
    fun toString_of_appointment_is_redacted() = runTest {
        val item = parsed(fullAppointment)
        val secrets = listOf("Centro Trasfusionale", "Donazione", "2026", "1218", "08:30", "12", "77", "501", "902", "RecordKey")

        val rendered = item.toString()

        assertEquals("Appointment(***)", rendered)
        for (secret in secrets) assertFalse(secret in rendered, "'$secret' in $rendered")
        // Derived text does not leak either: copy keeps the override, and the empty item is redacted too.
        assertEquals("Appointment(***)", item.copy(place = "Altro").toString())
        // The key that the item carries is redacted by itself.
        assertEquals("RecordKey(***)", item.key.toString())
        assertEquals("RecordKey(***)", item.examKey.toString())
    }

    @Test
    fun errors_never_quote_the_reply() = runTest {
        // The server's own `Error` text is shown to the user (see ProtocolError); a malformed
        // reply, by contrast, carries a fixed message even when the body holds personal data.
        val env = ApiTestEnv()
        env.enqueueEntity("DonatoreAppuntamento", "GetEntities", """[{"IDSezione":12,"Dove":"Centro Trasfusionale"}, 5]""")

        val e = assertFailsWith<ProtocolException> { AppointmentsApi(env.client).list(env.credentials, AppointmentDirection.PAST) }

        assertMalformed(e)
        assertNoLeak(e, listOf("Centro Trasfusionale", "IDSezione"))
    }
}
