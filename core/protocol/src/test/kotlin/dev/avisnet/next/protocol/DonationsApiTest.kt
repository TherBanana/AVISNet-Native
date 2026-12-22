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

class DonationsApiTest {
    // ---- fixtures: synthetic data only ----

    private fun text(value: String): JsonPrimitive = JsonPrimitive(value)

    /** A donation with every key the contract lists (docs/api/10-v1-endpoints.md, 7.1), synthetic values. */
    private val fullDonation: JsonObject = JsonObject(
        linkedMapOf<String, JsonElement>(
            "IDSezione" to JsonPrimitive(12),
            "Numero" to JsonPrimitive(77),
            "DataOraXCG" to text("20261218101530"),
            "DisplayPuntoPrelievo" to text("Centro Trasfusionale"),
            "DisplayTipoDonazione" to text("Sangue intero"),
        ),
    )

    private fun donation(vararg changes: Pair<String, JsonElement>): JsonObject = JsonObject(fullDonation + changes)

    private fun donationWithout(vararg keys: String): JsonObject = JsonObject(fullDonation - keys.toSet())

    private fun resultOf(vararg items: JsonObject): String = JsonArray(items.toList()).toString()

    /** Parses [item] through the wire path: one list call whose `Result` holds only it. */
    private suspend fun parsed(item: JsonObject): Donation {
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntities", resultOf(item))
        return DonationsApi(env.client).list(env.credentials).single()
    }

    private fun assertMalformed(error: Throwable) {
        val e = assertIs<ProtocolException>(error)
        assertIs<ProtocolError.Malformed>(e.error)
        assertNull(e.cause)
        assertTrue(e.message.orEmpty().startsWith("Malformed reply:"), "unexpected message: ${e.message}")
    }

    private val countUrl = "https://example.test/avis/Server/WebServices/DonazioneWS.asmx/GetEntitiesCount"
    private val listUrl = "https://example.test/avis/Server/WebServices/DonazioneWS.asmx/GetEntities"

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text.trimIndent())

    private fun expectedListArgument(maxRows: Int): JsonElement = json(
        """
        {"MaxRows":$maxRows,"OrderByExpression":"Data DESC","StartPage":0,"StartRow":null,
         "IDSezioneDonatore":12,"NumeroDonatore":3456,"SoloUltimo":0}
        """,
    )

    // ---- request ----

    @Test
    fun list_sends_the_documented_argument() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntities", "[]")
        env.enqueueEntity("Donazione", "GetEntities", "[]")
        val api = DonationsApi(env.client)

        api.list(env.credentials)
        api.list(env.credentials, maxRows = 20)

        assertEquals(listOf(listUrl, listUrl), env.http.calls.map { it.url })
        assertEquals(10, DonationsApi.DEFAULT_PAGE_SIZE)
        val first = env.sentEntity("Donazione", "GetEntities", 0)
        // The whole Argument, paging and donor key included.
        assertEquals(expectedListArgument(maxRows = 10), first["Argument"])
        assertEquals(expectedListArgument(maxRows = 20), env.sentEntity("Donazione", "GetEntities", 1)["Argument"])
        assertEquals(JsonPrimitive("it-IT"), first["Locale"])
        // The list never carries the donation key: that belongs to latest/detail only.
        val argument = first.getValue("Argument").jsonObject
        assertFalse("IDSezione" in argument)
        assertFalse("Numero" in argument)
        // Every number is a JSON number, the donor key parts included.
        for (key in listOf("MaxRows", "StartPage", "IDSezioneDonatore", "NumeroDonatore", "SoloUltimo")) {
            val value = argument.getValue(key)
            assertIs<JsonPrimitive>(value)
            assertFalse(value.isString, "$key must be a JSON number")
            assertTrue(value.content.toIntOrNull() != null, "$key must be an integer")
        }
        assertEquals(JsonNull, argument["StartRow"])
    }

    @Test
    fun list_rejects_non_positive_max_rows() = runTest {
        val env = ApiTestEnv()
        val api = DonationsApi(env.client)

        for (bad in listOf(0, -1, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("maxRows $bad") { api.list(env.credentials, maxRows = bad) }
        }
        // Nothing was sent.
        assertTrue(env.http.calls.isEmpty())
    }

    @Test
    fun count_uses_GetEntitiesCount_with_the_list_argument() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntitiesCount", "7")
        val api = DonationsApi(env.client)

        val count = api.count(env.credentials)

        assertEquals(7, count)
        assertEquals(listOf(countUrl), env.http.calls.map { it.url })
        val sent = env.sentEntity("Donazione", "GetEntitiesCount")
        assertEquals(expectedListArgument(maxRows = 10), sent["Argument"])
        assertEquals(JsonPrimitive("it-IT"), sent["Locale"])
    }

    @Test
    fun latest_sends_SoloUltimo_1_with_explicit_null_keys() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntities", resultOf(fullDonation))

        DonationsApi(env.client).latest(env.credentials)

        assertEquals(listOf(listUrl), env.http.calls.map { it.url })
        val argument = env.sentEntity("Donazione", "GetEntities")["Argument"]
        // The whole Argument: donor key and paging included, IDSezione and Numero present as JSON null.
        assertEquals(
            json(
                """
                {"MaxRows":1,"OrderByExpression":"IDSezione ASC","StartPage":0,"StartRow":null,
                 "IDSezioneDonatore":12,"NumeroDonatore":3456,"IDSezione":null,"Numero":null,"SoloUltimo":1}
                """,
            ),
            argument,
        )
        val keys = argument!!.jsonObject
        assertTrue("IDSezione" in keys, "IDSezione must be present")
        assertTrue("Numero" in keys, "Numero must be present")
        assertEquals(JsonNull, keys["IDSezione"])
        assertEquals(JsonNull, keys["Numero"])
        assertEquals(JsonPrimitive(1), keys["SoloUltimo"])
    }

    @Test
    fun detail_sends_the_donation_key_as_integers() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntities", resultOf(fullDonation))

        DonationsApi(env.client).detail(env.credentials, RecordKey(12, 77))

        assertEquals(listOf(listUrl), env.http.calls.map { it.url })
        val argument = env.sentEntity("Donazione", "GetEntities")["Argument"]
        // The whole Argument: the donor key (12 / 3456) and the donation key (12 / 77), all integers.
        assertEquals(
            json(
                """
                {"MaxRows":1,"OrderByExpression":"IDSezione ASC","StartPage":0,"StartRow":null,
                 "IDSezioneDonatore":12,"NumeroDonatore":3456,"IDSezione":12,"Numero":77,"SoloUltimo":0}
                """,
            ),
            argument,
        )
        val keys = argument!!.jsonObject
        for (key in listOf("IDSezioneDonatore", "NumeroDonatore", "IDSezione", "Numero", "SoloUltimo")) {
            val value = keys.getValue(key)
            assertIs<JsonPrimitive>(value)
            assertFalse(value.isString, "$key must be a JSON number")
        }
    }

    @Test
    fun detail_key_differs_from_donor_key_in_the_request() = runTest {
        // The donor and the donation have different numbers: the two keys must not be mixed up.
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntities", "[]")

        DonationsApi(env.client).detail(env.credentials, RecordKey(5, 902))

        val keys = env.sentEntity("Donazione", "GetEntities").getValue("Argument").jsonObject
        assertEquals(JsonPrimitive(12), keys["IDSezioneDonatore"])
        assertEquals(JsonPrimitive(3456), keys["NumeroDonatore"])
        assertEquals(JsonPrimitive(5), keys["IDSezione"])
        assertEquals(JsonPrimitive(902), keys["Numero"])
    }

    @Test
    fun application_error_is_thrown_as_ProtocolException() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntityError("Donazione", "GetEntitiesCount", "Errore di prova")
        env.enqueueEntityError("Donazione", "GetEntities", "Altro errore")
        env.enqueueEntityError("Donazione", "GetEntities", "Terzo errore")
        env.enqueueEntityError("Donazione", "GetEntities", "Quarto errore")
        val api = DonationsApi(env.client)

        val count = assertFailsWith<ProtocolException> { api.count(env.credentials) }
        val list = assertFailsWith<ProtocolException> { api.list(env.credentials) }
        val latest = assertFailsWith<ProtocolException> { api.latest(env.credentials) }
        val detail = assertFailsWith<ProtocolException> { api.detail(env.credentials, RecordKey(12, 77)) }

        assertEquals(ProtocolError.Application("Errore di prova"), count.error)
        assertEquals(ProtocolError.Application("Altro errore"), list.error)
        assertEquals(ProtocolError.Application("Terzo errore"), latest.error)
        assertEquals(ProtocolError.Application("Quarto errore"), detail.error)
    }

    // ---- count ----

    @Test
    fun count_reads_number_numeric_string_and_null() = runTest {
        // [RF1]
        val expected = listOf("3" to 3, "\"3\"" to 3, "\" 3 \"" to 3, "null" to 0, null to 0, "0" to 0, "-4" to 0)
        for ((resultJson, count) in expected) {
            val env = ApiTestEnv()
            env.enqueueEntity("Donazione", "GetEntitiesCount", resultJson)

            assertEquals(count, DonationsApi(env.client).count(env.credentials), "Result $resultJson")
        }
    }

    @Test
    fun count_non_numeric_result_is_Malformed_without_content() = runTest {
        for (resultJson in listOf("\"SECRET-TEXT\"", "[]", "[3]", """{"n":3}""", "2.5", "true")) {
            val env = ApiTestEnv()
            env.enqueueEntity("Donazione", "GetEntitiesCount", resultJson)

            val e = assertFailsWith<ProtocolException>("Result $resultJson") { DonationsApi(env.client).count(env.credentials) }

            assertMalformed(e)
            assertNoLeak(e, listOf("SECRET-TEXT"))
        }
    }

    // ---- parsing ----

    @Test
    fun list_parses_a_full_donation() = runTest {
        val item = parsed(fullDonation)

        assertEquals(
            Donation(
                key = RecordKey(12, 77),
                date = LocalDate.of(2026, 12, 18),
                time = LocalTime.of(10, 15, 30),
                collectionPoint = "Centro Trasfusionale",
                donationType = "Sangue intero",
            ),
            item,
        )
    }

    @Test
    fun parses_datetime14_into_date_and_time() = runTest {
        val item = parsed(donation("DataOraXCG" to text("20261218101530")))

        assertEquals(LocalDate.of(2026, 12, 18), item.date)
        assertEquals(LocalTime.of(10, 15, 30), item.time)

        // 24-hour clock (`HH`, not the legacy's 12-hour `hh`): 15:45 is 15:45, not 03:45.
        val afternoon = parsed(donation("DataOraXCG" to text("20260305154500")))
        assertEquals(LocalDate.of(2026, 3, 5), afternoon.date)
        assertEquals(LocalTime.of(15, 45), afternoon.time)

        val midnight = parsed(donation("DataOraXCG" to text("20261231000000")))
        assertEquals(LocalDate.of(2026, 12, 31), midnight.date)
        assertEquals(LocalTime.MIDNIGHT, midnight.time)

        // Surrounding blanks are trimmed; a JSON number is read as its digits.
        assertEquals(LocalTime.of(10, 15, 30), parsed(donation("DataOraXCG" to text(" 20261218101530 "))).time)
        val asNumber = parsed(donation("DataOraXCG" to JsonPrimitive(20261218101530L)))
        assertEquals(LocalDate.of(2026, 12, 18), asNumber.date)
        assertEquals(LocalTime.of(10, 15, 30), asNumber.time)
    }

    @Test
    fun invalid_time_on_a_valid_date_keeps_the_date() = runTest {
        // [RF3]
        for (value in listOf("20261218250000", "20261218106099", "20261218240000", "20261218AB1530")) {
            val item = parsed(donation("DataOraXCG" to text(value)))

            assertEquals(LocalDate.of(2026, 12, 18), item.date, "DataOraXCG $value")
            assertNull(item.time, "DataOraXCG $value")
            // The rest of the item is read.
            assertEquals("Centro Trasfusionale", item.collectionPoint)
        }
    }

    @Test
    fun parses_date_only_value() = runTest {
        // [RF3] C10: the server may send only `yyyyMMdd`.
        val item = parsed(donation("DataOraXCG" to text("20261218")))

        assertEquals(LocalDate.of(2026, 12, 18), item.date)
        assertNull(item.time)
        assertEquals(RecordKey(12, 77), item.key)
        assertEquals("Centro Trasfusionale", item.collectionPoint)
        assertEquals("Sangue intero", item.donationType)
        // Blanks around it do not change that.
        assertNull(parsed(donation("DataOraXCG" to text(" 20261218 "))).time)
    }

    @Test
    fun no_date_sentinels_give_null_date() = runTest {
        // [RF3]
        val badDates = listOf<JsonElement?>(
            text("00000000"),
            text("00000000000000"),
            text("00010101"),
            text("00010101000000"),
            text("18991231235959"),
            text("18991231"),
            text(""),
            text("   "),
            text("garbage"),
            text("garbage1234567"),
            text("2026-12-18"),
            text("2026-12-18 10:15"),
            text("202612181015"),
            text("2026121810153"),
            text("20261340"),
            text("20261340101530"),
            text("Nessun valore"),
            text("null"),
            JsonNull,
            JsonObject(emptyMap()),
            JsonArray(emptyList()),
            null,
        )
        for (bad in badDates) {
            val item = parsed(if (bad == null) donationWithout("DataOraXCG") else donation("DataOraXCG" to bad))

            assertNull(item.date, "DataOraXCG $bad")
            assertNull(item.time, "DataOraXCG $bad")
            // The other fields are not affected.
            assertEquals("Centro Trasfusionale", item.collectionPoint, "DataOraXCG $bad")
            assertEquals("Sangue intero", item.donationType, "DataOraXCG $bad")
            assertEquals(RecordKey(12, 77), item.key, "DataOraXCG $bad")
        }
    }

    @Test
    fun placeholder_collection_point_and_type_become_null() = runTest {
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
                    donationWithout("DisplayPuntoPrelievo", "DisplayTipoDonazione")
                } else {
                    donation("DisplayPuntoPrelievo" to placeholder, "DisplayTipoDonazione" to placeholder)
                },
            )
            assertNull(item.collectionPoint, "DisplayPuntoPrelievo $placeholder")
            assertNull(item.donationType, "DisplayTipoDonazione $placeholder")
            // The rest of the item is read.
            assertEquals(LocalDate.of(2026, 12, 18), item.date)
            assertEquals(RecordKey(12, 77), item.key)
        }

        // The two fields are independent, and real values are trimmed.
        val onlyPoint = parsed(donation("DisplayPuntoPrelievo" to text("  Sede Prova "), "DisplayTipoDonazione" to text("Nessun valore")))
        assertEquals("Sede Prova", onlyPoint.collectionPoint)
        assertNull(onlyPoint.donationType)
        val onlyType = parsed(donation("DisplayPuntoPrelievo" to text("Nessun valore"), "DisplayTipoDonazione" to text(" Plasma ")))
        assertNull(onlyType.collectionPoint)
        assertEquals("Plasma", onlyType.donationType)
    }

    @Test
    fun key_is_null_when_a_part_is_missing_but_the_item_is_kept() = runTest {
        val missingSection = parsed(donationWithout("IDSezione"))
        assertNull(missingSection.key)
        assertEquals("Centro Trasfusionale", missingSection.collectionPoint)
        assertEquals(LocalDate.of(2026, 12, 18), missingSection.date)

        assertNull(parsed(donationWithout("Numero")).key)
        assertNull(parsed(donation("Numero" to text("abc"))).key)
        assertNull(parsed(donation("IDSezione" to JsonNull)).key)
        assertNull(parsed(donation("Numero" to text("1.5"))).key)

        // Numeric strings are keys, as in the other models.
        assertEquals(RecordKey(12, 77), parsed(donation("IDSezione" to text("12"), "Numero" to text(" 77 "))).key)
    }

    @Test
    fun unknown_fields_are_ignored() = runTest {
        val withExtras = JsonObject(
            fullDonation + mapOf(
                "CampoNuovo" to text("valore"),
                "Annidato" to json("""{"DisplayPuntoPrelievo":"Altro","Lista":[1,2]}"""),
                "Nullo" to JsonNull,
            ),
        )

        assertEquals(parsed(fullDonation), parsed(withExtras))
    }

    @Test
    fun donor_without_donations_gets_empty_list_zero_count_and_null_latest() = runTest {
        // [RF1] `[]`, `null` and an absent `Result` are all "no donations".
        for (resultJson in listOf("[]", "null", null)) {
            val env = ApiTestEnv()
            env.enqueueEntity("Donazione", "GetEntities", resultJson)
            env.enqueueEntity("Donazione", "GetEntitiesCount", "0")
            env.enqueueEntity("Donazione", "GetEntities", resultJson)
            val api = DonationsApi(env.client)

            assertEquals(emptyList(), api.list(env.credentials), "list, Result $resultJson")
            assertEquals(0, api.count(env.credentials), "count")
            assertNull(api.latest(env.credentials), "latest, Result $resultJson")
        }
        // Count with `0` and with a `null` or absent Result (an array is not a count).
        for (resultJson in listOf("0", "null", null)) {
            val env = ApiTestEnv()
            env.enqueueEntity("Donazione", "GetEntitiesCount", resultJson)

            assertEquals(0, DonationsApi(env.client).count(env.credentials), "count, Result $resultJson")
        }
    }

    @Test
    fun latest_and_detail_return_the_first_item_or_null() = runTest {
        val env = ApiTestEnv()
        val first = donation("Numero" to JsonPrimitive(77), "DataOraXCG" to text("20261218101530"))
        val second = donation("Numero" to JsonPrimitive(60), "DataOraXCG" to text("20260101"))
        env.enqueueEntity("Donazione", "GetEntities", resultOf(first, second))
        env.enqueueEntity("Donazione", "GetEntities", resultOf(first, second))
        env.enqueueEntity("Donazione", "GetEntities", "[]")
        env.enqueueEntity("Donazione", "GetEntities", "[]")
        val api = DonationsApi(env.client)

        val latest = api.latest(env.credentials)
        val detail = api.detail(env.credentials, RecordKey(12, 77))

        val expected = Donation(
            key = RecordKey(12, 77),
            date = LocalDate.of(2026, 12, 18),
            time = LocalTime.of(10, 15, 30),
            collectionPoint = "Centro Trasfusionale",
            donationType = "Sangue intero",
        )
        assertEquals(expected, latest)
        assertEquals(expected, detail)
        assertNull(api.latest(env.credentials))
        assertNull(api.detail(env.credentials, RecordKey(12, 77)))
    }

    @Test
    fun an_item_with_only_unknown_or_empty_fields_is_kept_as_an_empty_donation() = runTest {
        // [RF1][RF2] A sparse row is shown (with "no date" text), not dropped.
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntities", "[{},{\"DataOraXCG\":null,\"DisplayPuntoPrelievo\":\"Nessun valore\"}]")

        val items = DonationsApi(env.client).list(env.credentials)

        val empty = Donation(key = null, date = null, time = null, collectionPoint = null, donationType = null)
        assertEquals(listOf(empty, empty), items)
    }

    @Test
    fun non_object_items_are_Malformed_without_content() = runTest {
        val secrets = listOf("SECRET-TEXT", "Centro Trasfusionale", "20261218", "12|77")
        val results = listOf(
            "\"SECRET-TEXT\"",
            "42",
            "true",
            """{"DisplayPuntoPrelievo":"Centro Trasfusionale","DataOraXCG":"20261218101530"}""",
            "[1]",
            """["SECRET-TEXT"]""",
            "[null]",
            """[[{"DisplayPuntoPrelievo":"Centro Trasfusionale"}]]""",
            // One good item does not hide a bad one: the contract changed, say so.
            """[{"IDSezione":12,"Numero":77,"DisplayPuntoPrelievo":"Centro Trasfusionale"},"SECRET-TEXT"]""",
            """[{"IDSezione":12,"Numero":77},null]""",
        )
        for (resultJson in results) {
            val env = ApiTestEnv()
            env.enqueueEntity("Donazione", "GetEntities", resultJson)
            env.enqueueEntity("Donazione", "GetEntities", resultJson)
            env.enqueueEntity("Donazione", "GetEntities", resultJson)
            val api = DonationsApi(env.client)

            val errors = listOf(
                assertFailsWith<ProtocolException>("list, Result $resultJson") { api.list(env.credentials) },
                assertFailsWith<ProtocolException>("latest, Result $resultJson") { api.latest(env.credentials) },
                assertFailsWith<ProtocolException>("detail, Result $resultJson") { api.detail(env.credentials, RecordKey(12, 77)) },
            )

            for (e in errors) {
                assertMalformed(e)
                assertNoLeak(e, secrets)
            }
        }
    }

    @Test
    fun server_order_is_preserved() = runTest {
        val env = ApiTestEnv()
        // Neither ascending nor descending by date, nor by key: the list keeps the server's order.
        val items = listOf(
            donation("Numero" to JsonPrimitive(3), "DataOraXCG" to text("20261220101530")),
            donation("Numero" to JsonPrimitive(1), "DataOraXCG" to text("20261218")),
            donation("Numero" to JsonPrimitive(2), "DataOraXCG" to text("20270105090000")),
            donation("Numero" to JsonPrimitive(9), "DataOraXCG" to text("00000000")),
            donation("Numero" to JsonPrimitive(4), "DataOraXCG" to text("20261218101530")),
        )
        env.enqueueEntity("Donazione", "GetEntities", resultOf(*items.toTypedArray()))

        val result = DonationsApi(env.client).list(env.credentials)

        assertEquals(listOf(3, 1, 2, 9, 4), result.map { it.key?.number })
        assertEquals(
            listOf(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 18), LocalDate.of(2027, 1, 5), null, LocalDate.of(2026, 12, 18)),
            result.map { it.date },
        )
    }

    @Test
    fun localized_texts_pass_through_unchanged() = runTest {
        // [RF4] No recasing (the legacy `toProperCase` is a no-op), no translation, only the trim.
        val env = ApiTestEnv(locale = "de-DE")
        val points = listOf(
            "Centro trasfusionale Bozen/Bolzano",
            "Mühlbach/Rio di Pusteria",
            "Sede d'Angelo",
            "Hauptstraße 5",
            "CENTRO prelievi",
        )
        val types = listOf("Vollblut", "Plasmaspende für Ärzte", "Sangue intero", "Piastrine", "PLASMA")
        val items = points.zip(types).map { (point, type) ->
            donation("DisplayPuntoPrelievo" to text(point), "DisplayTipoDonazione" to text(type))
        }
        env.enqueueEntity("Donazione", "GetEntities", resultOf(*items.toTypedArray()))

        val result = DonationsApi(env.client).list(env.credentials)

        assertEquals(JsonPrimitive("de-DE"), env.sentEntity("Donazione", "GetEntities")["Locale"])
        assertEquals(points, result.map { it.collectionPoint })
        assertEquals(types, result.map { it.donationType })
        assertEquals("Centro trasfusionale Bozen/Bolzano", result.first().collectionPoint)
        assertEquals("Vollblut", parsed(donation("DisplayTipoDonazione" to text("Vollblut"))).donationType)
    }

    // ---- privacy ----

    @Test
    fun toString_of_donation_is_redacted() = runTest {
        val item = parsed(fullDonation)
        val secrets = listOf("Centro Trasfusionale", "Sangue intero", "2026", "1218", "10:15", "12", "77", "RecordKey")

        val rendered = item.toString()

        assertEquals("Donation(***)", rendered)
        for (secret in secrets) assertFalse(secret in rendered, "'$secret' in $rendered")
        // Derived text does not leak either: copy keeps the override, and the empty item is redacted too.
        assertEquals("Donation(***)", item.copy(collectionPoint = "Altro").toString())
        assertEquals("Donation(***)", parsed(JsonObject(emptyMap())).toString())
        // The key that the item carries is redacted by itself.
        assertEquals("RecordKey(***)", item.key.toString())
    }

    @Test
    fun errors_never_quote_the_reply() = runTest {
        // The server's own `Error` text is shown to the user (see ProtocolError); a malformed
        // reply, by contrast, carries a fixed message even when the body holds personal data.
        val env = ApiTestEnv()
        env.enqueueEntity("Donazione", "GetEntities", """[{"IDSezione":12,"DisplayPuntoPrelievo":"Centro Trasfusionale"}, 5]""")

        val e = assertFailsWith<ProtocolException> { DonationsApi(env.client).list(env.credentials) }

        assertMalformed(e)
        assertNoLeak(e, listOf("Centro Trasfusionale", "IDSezione"))
    }
}
