package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class BookingApiTest {
    private val service = "CalendarioDonatoreWS"
    private val today = LocalDate.of(2026, 12, 18)
    private val existingError = "ESISTEPRENOTAZIONEMOBILE|Hai già una prenotazione|20270115|12|77|3"

    // Place 7 arrives as a JSON number, type "1" as a string: both kinds are exercised.
    private val choice = BookingChoice(place = BookingId.of("7", isNumber = true), type = BookingId.of("1"))
    private val week = BookingWeek("14-20 dicembre", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20))

    private fun <T> BookingOutcome<T>.done(): T = when (this) {
        is BookingOutcome.Done -> value
        is BookingOutcome.AlreadyExists -> fail("unexpected AlreadyExists")
    }

    private fun assertMalformed(error: Throwable) {
        val e = assertIs<ProtocolException>(error)
        assertIs<ProtocolError.Malformed>(e.error)
        assertNull(e.cause)
        assertTrue(e.message.orEmpty().startsWith("Malformed reply:"), "unexpected message: ${e.message}")
    }

    private fun primitive(o: JsonObject, key: String): JsonPrimitive = o.getValue(key) as JsonPrimitive

    private fun labels(options: List<BookingOption>): List<String> = options.map { it.label }

    private fun env(reply: String, method: String): ApiTestEnv {
        val env = ApiTestEnv()
        env.enqueueCustom(service, method, reply)
        return env
    }

    // ---- BookingId ----

    @Test
    fun BookingId_keeps_the_json_type() {
        val number = BookingId.fromJson(JsonPrimitive(7))
        assertTrue(number.isNumber)
        assertEquals("7", number.text)
        assertEquals(JsonPrimitive(7), number.json)
        assertFalse(number.json.isString)

        val string = BookingId.fromJson(JsonPrimitive("3"))
        assertFalse(string.isNumber)
        assertEquals("3", string.text)
        assertTrue(string.json.isString)

        val fraction = BookingId.fromJson(JsonPrimitive(7.5))
        assertFalse(fraction.isNumber)
        assertEquals("7.5", fraction.text)
        assertTrue(fraction.json.isString)

        assertNotEquals(BookingId.of("3"), BookingId.of("3", isNumber = true))
        assertEquals(BookingId.of("3"), BookingId.of("3"))
        assertEquals(BookingId.of("3", true).hashCode(), BookingId.of("3", true).hashCode())
        assertEquals(BookingId.fromJson(JsonPrimitive(3)), BookingId.of("3", isNumber = true))
        assertFailsWith<IllegalArgumentException> { BookingId.of("x", isNumber = true) }
        assertFailsWith<IllegalArgumentException> { BookingId.of("7.5", isNumber = true) }
        assertFailsWith<IllegalArgumentException> { BookingId.of("", isNumber = true) }
        // M3: a numeric id is canonical, so its text and its JSON never diverge.
        for (text in listOf("007", "+5", "٣", "-0", " 5", "5 ")) {
            assertFailsWith<IllegalArgumentException>(text) { BookingId.of(text, isNumber = true) }
        }
        assertEquals("-5", BookingId.of("-5", isNumber = true).text)
        assertEquals("0", BookingId.of("0", isNumber = true).text)
        // A string id keeps whatever the server wrote.
        assertEquals("007", BookingId.of("007").text)
    }

    @Test
    fun BookingId_from_other_primitives_is_a_string_id() {
        assertFalse(BookingId.fromJson(JsonPrimitive(true)).isNumber)
        assertFalse(BookingId.fromJson(JsonPrimitive("12")).isNumber)
        assertEquals("true", BookingId.fromJson(JsonPrimitive(true)).text)
        // A string that looks like a number stays a string: the type comes from the JSON, not the text.
        assertTrue(BookingId.fromJson(JsonPrimitive("12")).json.isString)
    }

    // ---- donationTypes ----

    @Test
    fun donationTypes_send_PuntoPrelievo_only_when_place_is_given() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, "GetElencoTipiPrelievo", """{"TipiPrelievo":{"Aferesi":"3"}}""")
        env.enqueueCustom(service, "GetElencoTipiPrelievo", """{"TipiPrelievo":{"Aferesi":"3"}}""")
        val api = BookingApi(env.client)

        api.donationTypes(env.credentials)
        api.donationTypes(env.credentials, place = BookingId.of("7", isNumber = true))

        assertEquals(
            "https://example.test/avis/Server/WebServices/CalendarioDonatoreWS.asmx/GetElencoTipiPrelievo",
            env.http.calls.first().url,
        )
        val first = env.sentCustom(service, "GetElencoTipiPrelievo", 0)
        assertFalse("PuntoPrelievo" in first)
        assertEquals(JsonPrimitive(false), first["SostituisciPrenotazioneEsistente"])
        assertFalse(primitive(first, "SostituisciPrenotazioneEsistente").isString)
        val second = env.sentCustom(service, "GetElencoTipiPrelievo", 1)
        assertEquals(JsonPrimitive(7), second["PuntoPrelievo"])
        assertFalse(primitive(second, "PuntoPrelievo").isString)
        assertEquals(JsonPrimitive(false), second["SostituisciPrenotazioneEsistente"])
        // Only the base fields and the documented ones are sent.
        assertEquals(
            setOf("IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale", "SostituisciPrenotazioneEsistente"),
            first.keys,
        )
    }

    @Test
    fun donationTypes_are_sorted_by_label_and_ids_kept() = runTest {
        val env = env("""{"TipiPrelievo":{"Sangue intero":"1","Aferesi":"3"}}""", "GetElencoTipiPrelievo")

        val types = BookingApi(env.client).donationTypes(env.credentials).done()

        assertEquals(
            listOf(BookingOption("Aferesi", BookingId.of("3")), BookingOption("Sangue intero", BookingId.of("1"))),
            types,
        )
        assertTrue(types.none { it.id.isNumber })
    }

    @Test
    fun sort_is_stable_for_labels_that_differ_only_by_case_or_repeat_after_trim() = runTest {
        val env = env("""{"TipiPrelievo":{"b":1,"B ":2,"a":3,"A":4}}""", "GetElencoTipiPrelievo")

        val types = BookingApi(env.client).donationTypes(env.credentials).done()

        // Case-insensitive; equal labels keep the order of the server.
        assertEquals(listOf("a", "A", "b", "B"), labels(types))
        assertEquals(listOf("3", "4", "1", "2"), types.map { it.id.text })
    }

    // ---- places ----

    @Test
    fun places_send_IDTipoDonazione_only_when_type_is_given() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, "GetElencoSediPrelievo", """{"SediPrelievo":{"Sede A":1}}""")
        env.enqueueCustom(service, "GetElencoSediPrelievo", """{"SediPrelievo":{"Sede A":1}}""")
        env.enqueueCustom(service, "GetElencoSediPrelievo", """{"SediPrelievo":{"Sede A":1}}""")
        val api = BookingApi(env.client)

        api.places(env.credentials)
        api.places(env.credentials, type = BookingId.of("1"))
        api.places(env.credentials, type = BookingId.of("3", isNumber = true))

        val first = env.sentCustom(service, "GetElencoSediPrelievo", 0)
        assertFalse("IDTipoDonazione" in first)
        assertEquals(JsonPrimitive(false), first["SostituisciPrenotazioneEsistente"])
        val second = env.sentCustom(service, "GetElencoSediPrelievo", 1)
        assertEquals(JsonPrimitive("1"), second["IDTipoDonazione"])
        assertTrue(primitive(second, "IDTipoDonazione").isString)
        val third = env.sentCustom(service, "GetElencoSediPrelievo", 2)
        assertEquals(JsonPrimitive(3), third["IDTipoDonazione"])
        assertFalse(primitive(third, "IDTipoDonazione").isString)
    }

    @Test
    fun places_keep_numeric_ids_and_sort_case_insensitively() = runTest {
        val env = env("""{"SediPrelievo":{"Sede B":2,"sede a":1}}""", "GetElencoSediPrelievo")

        val places = BookingApi(env.client).places(env.credentials).done()

        assertEquals(
            listOf(BookingOption("sede a", BookingId.of("1", true)), BookingOption("Sede B", BookingId.of("2", true))),
            places,
        )
    }

    @Test
    fun sorting_keeps_non_ascii_labels_intact() = runTest { // [RF4]
        val labels = listOf("Östliches Zentrum", "Bolzano/Bozen", "Zentrum", "Mühlbach", "L'Aquila", "Straße")
        val body = labels.withIndex().joinToString(",", "{\"SediPrelievo\":{", "}}") { (i, l) -> "\"$l\":${i + 1}" }
        val env = env(body, "GetElencoSediPrelievo")

        val places = BookingApi(env.client).places(env.credentials).done()

        assertEquals(labels.toSet(), places.map { it.label }.toSet())
        assertEquals(labels.size, places.size)
        for ((i, l) in labels.withIndex()) {
            assertEquals(BookingId.of("${i + 1}", true), places.single { it.label == l }.id)
        }
        // CASE_INSENSITIVE_ORDER, independent of the locale: ASCII first, then the umlaut.
        assertEquals(
            listOf("Bolzano/Bozen", "L'Aquila", "Mühlbach", "Straße", "Zentrum", "Östliches Zentrum"),
            places.map { it.label },
        )
    }

    @Test
    fun locale_follows_the_client_on_every_read() = runTest { // [RF4]
        val env = ApiTestEnv(locale = "de-DE")
        env.enqueueCustom(service, "GetElencoSediPrelievo", """{"SediPrelievo":{"Bolzano/Bozen":1}}""")
        env.enqueueCustom(service, "GetElencoSediPrelievo", """{"SediPrelievo":{"Bolzano/Bozen":1}}""")
        val api = BookingApi(env.client)

        api.places(env.credentials)
        env.locale = "it-IT"
        api.places(env.credentials)

        assertEquals(JsonPrimitive("de-DE"), env.sentCustom(service, "GetElencoSediPrelievo", 0)["Locale"])
        assertEquals(JsonPrimitive("it-IT"), env.sentCustom(service, "GetElencoSediPrelievo", 1)["Locale"])
    }

    // ---- months ----

    @Test
    fun months_send_the_documented_fields() = runTest {
        val env = env("""{"Mesi":{"Dicembre 2026":202612,"Gennaio 2027":"202701","Novembre":"X9"}}""", "GetMesiPerDonazione")

        val months = BookingApi(env.client).months(env.credentials, choice, today).done()

        val sent = env.sentCustom(service, "GetMesiPerDonazione")
        assertEquals(JsonPrimitive(7), sent["SedeDonatore"])
        assertFalse(primitive(sent, "SedeDonatore").isString)
        assertEquals(JsonPrimitive("1"), sent["TipoDonazione"])
        assertTrue(primitive(sent, "TipoDonazione").isString)
        assertEquals(JsonPrimitive("20261218"), sent["StartDate"])
        assertTrue(primitive(sent, "StartDate").isString)
        assertEquals(JsonNull, sent["IDSezione"])
        assertEquals(JsonNull, sent["Numero"])
        assertEquals(JsonPrimitive(false), sent["Proposta"])
        assertEquals(JsonPrimitive(false), sent["SostituisciPrenotazioneEsistente"])
        assertEquals(
            setOf(
                "IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale", "SedeDonatore", "TipoDonazione",
                "StartDate", "IDSezione", "Numero", "Proposta", "SostituisciPrenotazioneEsistente",
            ),
            sent.keys,
        )
        // Server order is kept (not alphabetical), ids are opaque and keep their JSON type.
        assertEquals(
            listOf(
                BookingOption("Dicembre 2026", BookingId.of("202612", isNumber = true)),
                BookingOption("Gennaio 2027", BookingId.of("202701")),
                BookingOption("Novembre", BookingId.of("X9")),
            ),
            months,
        )
    }

    @Test
    fun the_months_order_of_the_server_is_not_alphabetical() = runTest {
        val env = env("""{"Mesi":{"Dicembre":1,"Gennaio":2,"Febbraio":3,"Aprile":4}}""", "GetMesiPerDonazione")

        val months = BookingApi(env.client).months(env.credentials, choice, today).done()

        assertEquals(listOf("Dicembre", "Gennaio", "Febbraio", "Aprile"), labels(months))
    }

    @Test
    fun replacing_sends_target_strings_and_true() = runTest {
        val target = BookingTarget(BookingKey("12", "77"), isProposal = true)
        val env = ApiTestEnv()
        env.enqueueCustom(service, "GetElencoTipiPrelievo", """{"TipiPrelievo":{"Aferesi":3}}""")
        env.enqueueCustom(service, "GetElencoSediPrelievo", """{"SediPrelievo":{"Sede":1}}""")
        env.enqueueCustom(service, "GetMesiPerDonazione", """{"Mesi":{"Dicembre":1}}""")
        env.enqueueCustom(service, "GetSettimanePerDonazione", """{"Settimane":{"S":"20261214-20261220"}}""")
        env.enqueueCustom(service, "GetGiorniPerDonazione", """{"Giorni":{"Venerdì":"20261218"}}""")
        val api = BookingApi(env.client)

        api.donationTypes(env.credentials, replacing = target)
        api.places(env.credentials, replacing = target)
        api.months(env.credentials, choice, today, replacing = target)
        api.weeks(env.credentials, choice, today, BookingId.of("1"), replacing = target)
        api.days(env.credentials, choice, week, replacing = target)

        // Types and places: only the boolean.
        for (method in listOf("GetElencoTipiPrelievo", "GetElencoSediPrelievo")) {
            val sent = env.sentCustom(service, method)
            assertEquals(JsonPrimitive(true), sent["SostituisciPrenotazioneEsistente"], method)
            assertFalse("IDSezione" in sent, method)
            assertFalse("Numero" in sent, method)
            assertFalse("Proposta" in sent, method)
        }
        for (method in listOf("GetMesiPerDonazione", "GetSettimanePerDonazione", "GetGiorniPerDonazione")) {
            val sent = env.sentCustom(service, method)
            assertEquals(JsonPrimitive("12"), sent["IDSezione"], method)
            assertTrue(primitive(sent, "IDSezione").isString)
            assertEquals(JsonPrimitive("77"), sent["Numero"], method)
            assertTrue(primitive(sent, "Numero").isString)
            assertEquals(JsonPrimitive(true), sent["Proposta"], method)
            assertEquals(JsonPrimitive(true), sent["SostituisciPrenotazioneEsistente"], method)
        }
    }

    @Test
    fun replacing_a_non_proposal_sends_Proposta_false() = runTest {
        val target = BookingTarget(BookingKey("12", "77"), isProposal = false)
        val env = env("""{"Mesi":{"Dicembre":1}}""", "GetMesiPerDonazione")

        BookingApi(env.client).months(env.credentials, choice, today, replacing = target)

        val sent = env.sentCustom(service, "GetMesiPerDonazione")
        assertEquals(JsonPrimitive(false), sent["Proposta"])
        assertEquals(JsonPrimitive(true), sent["SostituisciPrenotazioneEsistente"])
        assertEquals(JsonPrimitive("77"), sent["Numero"])
    }

    // ---- weeks ----

    @Test
    fun weeks_send_Month_as_string_and_parse_range() = runTest {
        val env = env(
            """{"Settimane":{"14-20 dicembre":"20261214-20261220","21-27 dicembre":"20261221-20261227"}}""",
            "GetSettimanePerDonazione",
        )

        val weeks = BookingApi(env.client)
            .weeks(env.credentials, choice, today, BookingId.of("202612", isNumber = true)).done()

        val sent = env.sentCustom(service, "GetSettimanePerDonazione")
        assertEquals(JsonPrimitive("202612"), sent["Month"])
        assertTrue(primitive(sent, "Month").isString)
        assertEquals(JsonPrimitive("20261218"), sent["StartDate"])
        assertEquals(JsonPrimitive(7), sent["SedeDonatore"])
        assertEquals(
            listOf(
                BookingWeek("14-20 dicembre", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20)),
                BookingWeek("21-27 dicembre", LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 27)),
            ),
            weeks,
        )
    }

    @Test
    fun weeks_days_and_slots_keep_the_order_of_the_server() = runTest {
        // Labels and values deliberately not in alphabetical order: chronological order is the server's.
        val env = ApiTestEnv()
        env.enqueueCustom(
            service, "GetSettimanePerDonazione",
            """{"Settimane":{"Z prima":"20261214-20261220","M seconda":"20261221-20261227","A terza":"20261228-20270103"}}""",
        )
        env.enqueueCustom(
            service, "GetGiorniPerDonazione",
            """{"Giorni":{"Martedì":"20261222","Lunedì":"20261221","Venerdì":"20261218"}}""",
        )
        env.enqueueCustom(
            service, "GetFasceOrariePerDonazione",
            """{"FasceOrarie":{"k1":"1|12|345|678|11:00|2","k2":"1|12|345|678|08:30|2","k3":"1|12|345|678|09:45|2"}}""",
        )
        val api = BookingApi(env.client)

        val weeks = api.weeks(env.credentials, choice, today, BookingId.of("1")).done()
        val days = api.days(env.credentials, choice, week).done()
        val slots = api.timeSlots(env.credentials, choice, today).done()

        assertEquals(listOf("Z prima", "M seconda", "A terza"), weeks.map { it.label })
        assertEquals(LocalDate.of(2027, 1, 3), weeks.last().end)
        assertEquals(listOf("Martedì", "Lunedì", "Venerdì"), days.map { it.label })
        assertEquals(LocalDate.of(2026, 12, 22), days.first().date)
        assertEquals(listOf("11:00", "08:30", "09:45"), slots.map { it.timeText })
    }

    // ---- days ----

    @Test
    fun days_send_the_range_as_numbers_by_default() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, "GetGiorniPerDonazione", """{"Giorni":{"Lunedì 14":"20261214"}}""")
        env.enqueueCustom(service, "GetGiorniPerDonazione", """{"Giorni":{"Lunedì 14":"20261214"}}""")

        BookingApi(env.client).days(env.credentials, choice, week)
        BookingApi(env.client, sendDayRangeAsStrings = true).days(env.credentials, choice, week)

        val numbers = env.sentCustom(service, "GetGiorniPerDonazione", 0)
        assertEquals(JsonPrimitive(20261214), numbers["StartDate"])
        assertEquals(JsonPrimitive(20261220), numbers["EndDate"])
        assertFalse(primitive(numbers, "StartDate").isString)
        assertFalse(primitive(numbers, "EndDate").isString)
        assertEquals(JsonPrimitive(7), numbers["SedeDonatore"])
        assertEquals(JsonPrimitive("1"), numbers["TipoDonazione"])
        assertEquals(JsonNull, numbers["IDSezione"])
        assertEquals(JsonNull, numbers["Numero"])
        assertEquals(JsonPrimitive(false), numbers["Proposta"])
        assertEquals(JsonPrimitive(false), numbers["SostituisciPrenotazioneEsistente"])
        val strings = env.sentCustom(service, "GetGiorniPerDonazione", 1)
        assertEquals(JsonPrimitive("20261214"), strings["StartDate"])
        assertEquals(JsonPrimitive("20261220"), strings["EndDate"])
        assertTrue(primitive(strings, "StartDate").isString)
        assertTrue(primitive(strings, "EndDate").isString)
    }

    @Test
    fun days_parse_date8_values() = runTest {
        val env = env("""{"Giorni":{"Lunedì 14":"20261214","Venerdì 18":"20261218"}}""", "GetGiorniPerDonazione")

        val days = BookingApi(env.client).days(env.credentials, choice, week).done()

        assertEquals(
            listOf(BookingDay("Lunedì 14", LocalDate.of(2026, 12, 14)), BookingDay("Venerdì 18", LocalDate.of(2026, 12, 18))),
            days,
        )
    }

    // ---- time slots ----

    @Test
    fun timeSlots_send_GiornoDonazione_without_replacement_fields() = runTest {
        val env = env("""{"FasceOrarie":{"10:15":"1|12|345|678|10:15|2"}}""", "GetFasceOrariePerDonazione")

        BookingApi(env.client).timeSlots(env.credentials, choice, LocalDate.of(2026, 12, 18))

        val sent = env.sentCustom(service, "GetFasceOrariePerDonazione")
        assertEquals(JsonPrimitive(7), sent["SedeDonatore"])
        assertEquals(JsonPrimitive("1"), sent["TipoDonazione"])
        assertEquals(JsonPrimitive("20261218"), sent["GiornoDonazione"])
        assertTrue(primitive(sent, "GiornoDonazione").isString)
        assertEquals(
            setOf("IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale", "SedeDonatore", "TipoDonazione", "GiornoDonazione"),
            sent.keys,
        )
    }

    @Test
    fun timeSlots_unpack_the_six_fields_of_the_value() = runTest { // [RF3]
        val expected = TimeSlot(LocalTime.of(10, 15), "10:15", "1", "12", "345", "678", "2")
        val value = "1|12|345|678|10:15|2"
        // D3: the value is always read, whether the key is the time or the six fields.
        for (key in listOf("10:15", value)) {
            val env = env("""{"FasceOrarie":{"$key":"$value"}}""", "GetFasceOrariePerDonazione")
            assertEquals(listOf(expected), BookingApi(env.client).timeSlots(env.credentials, choice, today).done(), "key $key")
        }
        // Fields beyond the sixth are ignored.
        val extra = env("""{"FasceOrarie":{"k":"$value|extra|more"}}""", "GetFasceOrariePerDonazione")
        assertEquals(listOf(expected), BookingApi(extra.client).timeSlots(extra.credentials, choice, today).done())
        // `9:05` is readable.
        val short = env("""{"FasceOrarie":{"k":"1|12|345|678|9:05|2"}}""", "GetFasceOrariePerDonazione")
        assertEquals(
            listOf(TimeSlot(LocalTime.of(9, 5), "9:05", "1", "12", "345", "678", "2")),
            BookingApi(short.client).timeSlots(short.credentials, choice, today).done(),
        )
        // `10.15` is not a time, but the slot stays bookable with its raw text.
        val dotted = env("""{"FasceOrarie":{"k":"1|12|345|678|10.15|2"}}""", "GetFasceOrariePerDonazione")
        val slot = BookingApi(dotted.client).timeSlots(dotted.credentials, choice, today).done().single()
        assertNull(slot.time)
        assertEquals("10.15", slot.timeText)
        assertEquals("2", slot.machineNumber)
    }

    @Test
    fun timeSlots_keep_the_server_order_and_the_raw_fields() = runTest {
        val env = env(
            """{"FasceOrarie":{"b":"1|12|345|678|11:00|2","a":"1|12|345|679| 08:30 |3"}}""",
            "GetFasceOrariePerDonazione",
        )

        val slots = BookingApi(env.client).timeSlots(env.credentials, choice, today).done()

        assertEquals(listOf("11:00", " 08:30 "), slots.map { it.timeText })
        assertEquals(LocalTime.of(8, 30), slots[1].time)
        assertEquals("679", slots[1].ppfodId)
    }

    // ---- tolerance of the calendar maps ----

    @Test
    fun unparsable_calendar_entries_are_dropped() = runTest { // [RF3]
        val env = ApiTestEnv()
        env.enqueueCustom(
            service, "GetSettimanePerDonazione",
            """{"Settimane":{"Rotta":"x-y","Senza trattino":"2026121420261220","Tre":"20261214-20261220-20261227",
               "Impossibile":"20261340-20261220","Segnaposto":"00000000-00000000","Buona":"20261214-20261220"}}""",
        )
        env.enqueueCustom(
            service, "GetGiorniPerDonazione",
            """{"Giorni":{"Rotto":"2026-12-18","Zero":"00000000","Vuoto":"","Buono":"20261218"}}""",
        )
        env.enqueueCustom(
            service, "GetFasceOrariePerDonazione",
            """{"FasceOrarie":{"a":"1|12|345|678|10:15","b":"1|12|345|678||2","c":"1|12|345|678|   |2","d":"","e":"1|12|345|678|10:15|2"}}""",
        )
        val api = BookingApi(env.client)

        val weeks = api.weeks(env.credentials, choice, today, BookingId.of("1")).done()
        val days = api.days(env.credentials, choice, week).done()
        val slots = api.timeSlots(env.credentials, choice, today).done()

        assertEquals(
            listOf(BookingWeek("Buona", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 20))),
            weeks,
        )
        assertEquals(listOf(BookingDay("Buono", LocalDate.of(2026, 12, 18))), days)
        assertEquals(1, slots.size)
        assertEquals("10:15", slots.single().timeText)
        assertEquals("2", slots.single().machineNumber)
    }

    @Test
    fun calendar_with_only_unreadable_entries_is_Malformed() = runTest {
        val cases = listOf(
            "GetSettimanePerDonazione" to """{"Settimane":{"a":"x-y","b":"nothing"}}""",
            "GetGiorniPerDonazione" to """{"Giorni":{"a":"2026-12-18","b":"SECRET-TEXT"}}""",
            "GetFasceOrariePerDonazione" to """{"FasceOrarie":{"a":"1|12|345|678|10:15","b":"SECRET-TEXT"}}""",
            "GetMesiPerDonazione" to """{"Mesi":{"a":{"x":1},"b":null}}""",
            "GetElencoTipiPrelievo" to """{"TipiPrelievo":{"a":[1],"b":null}}""",
            "GetElencoSediPrelievo" to """{"SediPrelievo":{"a":{"x":1}}}""",
        )
        for ((method, body) in cases) {
            val env = env(body, method)
            val api = BookingApi(env.client)

            val e = assertFailsWith<ProtocolException>(method) {
                when (method) {
                    "GetSettimanePerDonazione" -> api.weeks(env.credentials, choice, today, BookingId.of("1"))
                    "GetGiorniPerDonazione" -> api.days(env.credentials, choice, week)
                    "GetFasceOrariePerDonazione" -> api.timeSlots(env.credentials, choice, today)
                    "GetMesiPerDonazione" -> api.months(env.credentials, choice, today)
                    "GetElencoTipiPrelievo" -> api.donationTypes(env.credentials)
                    else -> api.places(env.credentials)
                }
            }

            assertMalformed(e)
            assertNoLeak(e, listOf("SECRET-TEXT", env.credentials.saltedPassword, "3456"))
        }
    }

    @Test
    fun option_maps_drop_entries_with_non_primitive_or_null_id_and_non_string_calendar_values() = runTest { // [RF3]
        val env = ApiTestEnv()
        env.enqueueCustom(
            service, "GetElencoTipiPrelievo",
            """{"TipiPrelievo":{"Aferesi":3,"Rotta":{"x":1},"Nulla":null,"Lista":[1],"Sangue intero":"1"}}""",
        )
        env.enqueueCustom(
            service, "GetElencoSediPrelievo",
            """{"SediPrelievo":{"Rotta":{"x":1},"Nulla":null,"Sede":4}}""",
        )
        env.enqueueCustom(service, "GetMesiPerDonazione", """{"Mesi":{"Rotto":{"x":1},"Nullo":null,"Dicembre":"202612"}}""")
        env.enqueueCustom(
            service, "GetSettimanePerDonazione",
            """{"Settimane":{"Numero":20261214,"Oggetto":{"x":"20261214-20261220"},"Buona":"20261214-20261220"}}""",
        )
        env.enqueueCustom(
            service, "GetGiorniPerDonazione",
            """{"Giorni":{"Numero":20261218,"Booleano":true,"Buono":"20261218"}}""",
        )
        env.enqueueCustom(
            service, "GetFasceOrariePerDonazione",
            """{"FasceOrarie":{"Numero":10,"Oggetto":{"x":"1|12|345|678|10:15|2"},"Buona":"1|12|345|678|10:15|2"}}""",
        )
        val api = BookingApi(env.client)

        assertEquals(
            listOf(BookingOption("Aferesi", BookingId.of("3", true)), BookingOption("Sangue intero", BookingId.of("1"))),
            api.donationTypes(env.credentials).done(),
        )
        assertEquals(listOf(BookingOption("Sede", BookingId.of("4", true))), api.places(env.credentials).done())
        assertEquals(listOf(BookingOption("Dicembre", BookingId.of("202612"))), api.months(env.credentials, choice, today).done())
        assertEquals(
            listOf("Buona"),
            api.weeks(env.credentials, choice, today, BookingId.of("1")).done().map { it.label },
        )
        assertEquals(listOf("Buono"), api.days(env.credentials, choice, week).done().map { it.label })
        assertEquals(1, api.timeSlots(env.credentials, choice, today).done().size)
    }

    @Test
    fun a_calendar_with_only_non_string_values_is_Malformed() = runTest {
        val env = env("""{"Settimane":{"a":20261214,"b":{"x":"20261214-20261220"}}}""", "GetSettimanePerDonazione")

        val e = assertFailsWith<ProtocolException> {
            BookingApi(env.client).weeks(env.credentials, choice, today, BookingId.of("1"))
        }

        assertMalformed(e)
    }

    @Test
    fun empty_null_and_absent_maps_give_empty_lists() = runTest { // [RF1]
        val reads: List<Triple<String, String, suspend (BookingApi, ApiTestEnv) -> BookingOutcome<List<Any>>>> = listOf(
            Triple("GetElencoTipiPrelievo", "TipiPrelievo") { api, env -> api.donationTypes(env.credentials) },
            Triple("GetElencoSediPrelievo", "SediPrelievo") { api, env -> api.places(env.credentials) },
            Triple("GetMesiPerDonazione", "Mesi") { api, env -> api.months(env.credentials, choice, today) },
            Triple("GetSettimanePerDonazione", "Settimane") { api, env ->
                api.weeks(env.credentials, choice, today, BookingId.of("1"))
            },
            Triple("GetGiorniPerDonazione", "Giorni") { api, env -> api.days(env.credentials, choice, week) },
            Triple("GetFasceOrariePerDonazione", "FasceOrarie") { api, env -> api.timeSlots(env.credentials, choice, today) },
        )
        for ((method, key, read) in reads) {
            // M2: a string that is not valued (the server's "no value") is an empty map too.
            for (body in listOf("""{"$key":{}}""", """{"$key":null}""", "{}", """{"$key":""}""", """{"$key":"  "}""", """{"$key":"Nessun valore"}""", """{"$key":"null"}""")) {
                val env = env(body, method)
                val outcome = read(BookingApi(env.client), env)
                assertEquals(emptyList(), outcome.done(), "$method $body")
            }
        }
    }

    @Test
    fun non_object_map_is_Malformed_without_content() = runTest {
        val keys = mapOf(
            "GetElencoTipiPrelievo" to "TipiPrelievo",
            "GetElencoSediPrelievo" to "SediPrelievo",
            "GetMesiPerDonazione" to "Mesi",
            "GetSettimanePerDonazione" to "Settimane",
            "GetGiorniPerDonazione" to "Giorni",
            "GetFasceOrariePerDonazione" to "FasceOrarie",
        )
        for ((method, key) in keys) {
            for (value in listOf("\"SECRET-TEXT\"", "[\"SECRET-TEXT\"]", "7", "true")) {
                val env = env("""{"$key":$value}""", method)
                val api = BookingApi(env.client)

                val e = assertFailsWith<ProtocolException>("$method $value") {
                    when (method) {
                        "GetElencoTipiPrelievo" -> api.donationTypes(env.credentials)
                        "GetElencoSediPrelievo" -> api.places(env.credentials)
                        "GetMesiPerDonazione" -> api.months(env.credentials, choice, today)
                        "GetSettimanePerDonazione" -> api.weeks(env.credentials, choice, today, BookingId.of("1"))
                        "GetGiorniPerDonazione" -> api.days(env.credentials, choice, week)
                        else -> api.timeSlots(env.credentials, choice, today)
                    }
                }

                assertMalformed(e)
                assertNoLeak(e, listOf("SECRET-TEXT", env.credentials.saltedPassword))
            }
        }
    }

    // ---- existing booking as a state (RF5) ----

    @Test
    fun pipe_error_on_a_read_is_AlreadyExists_not_an_exception() = runTest { // [RF5]
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, "GetElencoSediPrelievo", existingError)
        env.enqueueCustomMethodError(service, "GetMesiPerDonazione", existingError)
        env.enqueueCustomMethodError(service, "GetElencoTipiPrelievo", existingError)
        env.enqueueCustomMethodError(service, "GetSettimanePerDonazione", existingError)
        env.enqueueCustomMethodError(service, "GetGiorniPerDonazione", existingError)
        env.enqueueCustomMethodError(service, "GetFasceOrariePerDonazione", existingError)
        val api = BookingApi(env.client)

        val outcomes = listOf(
            api.places(env.credentials),
            api.months(env.credentials, choice, today),
            api.donationTypes(env.credentials),
            api.weeks(env.credentials, choice, today, BookingId.of("1")),
            api.days(env.credentials, choice, week),
            api.timeSlots(env.credentials, choice, today),
        )

        for (outcome in outcomes) {
            val booking = assertIs<BookingOutcome.AlreadyExists>(outcome).booking
            assertEquals(ExistingBookingCode.MOBILE, booking.code)
            assertEquals("Hai già una prenotazione", booking.message)
            assertEquals(LocalDate.of(2027, 1, 15), booking.date)
            assertEquals(BookingKey("12", "77"), booking.key)
            assertEquals(3, booking.cancellationLimitDays)
        }
        // One request each: no retry for a state.
        assertEquals(6, env.http.calls.size)
    }

    @Test
    fun any_pipe_is_a_state_even_with_an_unknown_code() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, "GetElencoSediPrelievo", "NUOVOCODICE|Messaggio")
        env.enqueueCustomMethodError(service, "GetElencoSediPrelievo", "a|b")

        val api = BookingApi(env.client)
        val first = assertIs<BookingOutcome.AlreadyExists>(api.places(env.credentials)).booking
        val second = assertIs<BookingOutcome.AlreadyExists>(api.places(env.credentials)).booking

        assertEquals(ExistingBookingCode.OTHER, first.code)
        assertEquals("NUOVOCODICE", first.rawCode)
        assertEquals(ExistingBookingCode.OTHER, second.code)
        assertEquals("b", second.message)
    }

    @Test
    fun error_without_pipe_is_thrown_as_Application() = runTest {
        for (error in listOf("Nessun tipo di prelievo disponibile", null, "")) {
            val env = ApiTestEnv()
            env.enqueueCustomMethodError(service, "GetElencoSediPrelievo", error)

            val e = assertFailsWith<ProtocolException> { BookingApi(env.client).places(env.credentials) }

            assertEquals(ProtocolError.Application(error?.ifBlank { null }), e.error)
            assertNull(e.cause)
            assertEquals(1, env.http.calls.size)
        }
    }

    @Test
    fun base_error_with_pipe_is_not_a_state() = runTest {
        val base = ApiTestEnv()
        base.http.enqueue(
            base.server.serviceUrl(service, "GetElencoSediPrelievo"),
            buildJsonObject {
                put(
                    "d",
                    buildJsonObject {
                        put("BaseOR", buildJsonObject { put("OperationOK", false); put("Error", existingError) })
                    }.toString(),
                )
            }.toString(),
        )
        val e = assertFailsWith<ProtocolException> { BookingApi(base.client).places(base.credentials) }
        assertEquals(ProtocolError.Server(existingError), e.error)
    }

    @Test
    fun login_error_with_pipe_is_CredentialsRejected_not_a_state() = runTest { // M4
        val env = ApiTestEnv()
        val url = env.server.serviceUrl(service, "GetElencoSediPrelievo")
        val rejected = buildJsonObject {
            put(
                "d",
                buildJsonObject {
                    put("BaseOR", buildJsonObject { put("OperationOK", true); put("Error", JsonNull) })
                    put("LoginOR", buildJsonObject { put("OperationOK", false); put("Error", existingError) })
                }.toString(),
            )
        }.toString()
        env.http.enqueue(url, rejected)
        env.enqueueTimestamp()
        env.http.enqueue(url, rejected)

        val e = assertFailsWith<ProtocolException> { BookingApi(env.client).places(env.credentials) }

        // Not AlreadyExists: only `MethodOR` carries the state. (`CredentialsRejected` keeps the server's
        // `Error` text, like `Server`: that is the existing behaviour of `Replies`, not touched here.)
        assertIs<ProtocolError.CredentialsRejected>(e.error)
        assertEquals(3, env.http.calls.size)
    }

    @Test
    fun credentials_rejected_is_not_converted_to_a_state() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomLoginRejected(service, "GetElencoSediPrelievo")
        env.enqueueTimestamp()
        env.enqueueCustomLoginRejected(service, "GetElencoSediPrelievo")

        val e = assertFailsWith<ProtocolException> { BookingApi(env.client).places(env.credentials) }

        assertIs<ProtocolError.CredentialsRejected>(e.error)
        assertEquals(3, env.http.calls.size)
    }

    @Test
    fun transport_failures_propagate_unchanged() = runTest {
        val env = ApiTestEnv()
        val failure = TransportException(500, "HTTP 500")
        env.http.enqueueFailure(env.server.serviceUrl(service, "GetElencoSediPrelievo"), failure)

        val e = assertFailsWith<TransportException> { BookingApi(env.client).places(env.credentials) }

        assertTrue(e === failure)
    }

    @Test
    fun malformed_reply_is_Malformed_without_content() = runTest {
        val env = ApiTestEnv()
        env.http.enqueue(env.server.serviceUrl(service, "GetElencoSediPrelievo"), """{"d":"${env.credentials.saltedPassword}"}""")

        val e = assertFailsWith<ProtocolException> { BookingApi(env.client).places(env.credentials) }

        assertMalformed(e)
        assertNoLeak(e, listOf(env.credentials.saltedPassword, "3456"))
    }

    // ---- existingBooking ----

    @Test
    fun existingBooking_sends_GetPrenotazioneInfo_fields() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustom(service, "GetPrenotazioneInfo", """{"Messaggio":"ESISTEPROPOSTA|testo"}""")
        env.enqueueCustom(service, "GetPrenotazioneInfo", """{"Messaggio":"ESISTEPROPOSTA|testo"}""")
        val api = BookingApi(env.client)

        api.existingBooking(env.credentials, BookingTarget(BookingKey("12", "77"), isProposal = true))
        api.existingBooking(env.credentials, BookingTarget(BookingKey("12", "77"), isProposal = false))

        assertEquals(
            "https://example.test/avis/Server/WebServices/CalendarioDonatoreWS.asmx/GetPrenotazioneInfo",
            env.http.calls.first().url,
        )
        val proposal = env.sentCustom(service, "GetPrenotazioneInfo", 0)
        assertEquals(JsonPrimitive(true), proposal["MobilePrenotazione"])
        assertEquals(JsonPrimitive("12"), proposal["IDSezione"])
        assertEquals(JsonPrimitive("77"), proposal["Numero"])
        assertEquals(JsonPrimitive(true), proposal["IsAferesi"])
        assertTrue(primitive(proposal, "IDSezione").isString)
        assertTrue(primitive(proposal, "Numero").isString)
        assertFalse(primitive(proposal, "MobilePrenotazione").isString)
        assertEquals(JsonPrimitive(false), env.sentCustom(service, "GetPrenotazioneInfo", 1)["MobilePrenotazione"])
        assertEquals(
            setOf("IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale", "MobilePrenotazione", "IDSezione", "Numero", "IsAferesi"),
            proposal.keys,
        )
    }

    @Test
    fun existingBooking_reads_Messaggio_or_pipe_error() = runTest {
        val target = BookingTarget(BookingKey("12", "77"), isProposal = false)
        val message = env(
            """{"Messaggio":"ESISTEPRENOTAZIONEAVISNET(1)|Hai una prenotazione|20270115|12|77|5"}""",
            "GetPrenotazioneInfo",
        )
        val fromMessage = BookingApi(message.client).existingBooking(message.credentials, target)
        assertEquals(ExistingBookingCode.AVISNET_DIRECT_MODE, fromMessage?.code)
        assertEquals(LocalDate.of(2027, 1, 15), fromMessage?.date)
        assertEquals(5, fromMessage?.cancellationLimitDays)

        val error = ApiTestEnv()
        error.enqueueCustomMethodError(service, "GetPrenotazioneInfo", existingError)
        val fromError = BookingApi(error.client).existingBooking(error.credentials, target)
        assertEquals(ExistingBookingCode.MOBILE, fromError?.code)
        assertEquals(BookingKey("12", "77"), fromError?.key)

        // A text without `|` in `Messaggio` is not lost: it reads as OTHER.
        val plain = env("""{"Messaggio":"qualcosa"}""", "GetPrenotazioneInfo")
        assertEquals(ExistingBookingCode.OTHER, BookingApi(plain.client).existingBooking(plain.credentials, target)?.code)
    }

    @Test
    fun existingBooking_is_null_for_blank_or_absent_Messaggio() = runTest { // [RF1]
        val target = BookingTarget(BookingKey("12", "77"), isProposal = false)
        for (body in listOf("{}", """{"Messaggio":null}""", """{"Messaggio":""}""", """{"Messaggio":"  "}""", """{"Messaggio":"Nessun valore"}""", """{"Messaggio":{"x":1}}""")) {
            val env = env(body, "GetPrenotazioneInfo")

            assertNull(BookingApi(env.client).existingBooking(env.credentials, target), body)
        }
    }

    @Test
    fun existingBooking_keeps_the_state_when_the_text_part_is_the_placeholder() = runTest { // I-2
        val target = BookingTarget(BookingKey("12", "77"), isProposal = false)
        val env = env("""{"Messaggio":"ESISTEPRENOTAZIONEMOBILE|Nessun valore|20270115|12|77|3"}""", "GetPrenotazioneInfo")

        val booking = BookingApi(env.client).existingBooking(env.credentials, target)

        assertEquals(ExistingBookingCode.MOBILE, booking?.code)
        assertEquals(LocalDate.of(2027, 1, 15), booking?.date)
        assertEquals(BookingKey("12", "77"), booking?.key)
        assertNull(booking?.message)
        assertEquals(3, booking?.cancellationLimitDays)
    }

    @Test
    fun existingBooking_is_null_when_the_code_part_is_the_placeholder_or_blank() = runTest { // I-2
        val target = BookingTarget(BookingKey("12", "77"), isProposal = false)
        for (message in listOf("Nessun valore|x|20270115|12|77|3", "null|x|20270115|12|77|3", "  |x|20270115|12|77|3", "|x")) {
            val env = env("""{"Messaggio":"$message"}""", "GetPrenotazioneInfo")

            assertNull(BookingApi(env.client).existingBooking(env.credentials, target), message)
        }
    }

    @Test
    fun existingBooking_error_without_pipe_is_thrown() = runTest {
        val env = ApiTestEnv()
        env.enqueueCustomMethodError(service, "GetPrenotazioneInfo", "Prenotazione non trovata")

        val e = assertFailsWith<ProtocolException> {
            BookingApi(env.client).existingBooking(env.credentials, BookingTarget(BookingKey("12", "77"), false))
        }

        assertEquals(ProtocolError.Application("Prenotazione non trovata"), e.error)
    }

    // ---- toBookingTarget ----

    @Test
    fun toBookingTarget_maps_appointment_types() {
        fun appointment(type: AppointmentType, key: RecordKey? = RecordKey(12, 77)) = Appointment(
            key = key, type = type, isPast = false, date = null, time = null, place = null, activity = null,
            isMobile = false, hasExam = false, hasDonation = false, examKey = null, donationKey = null,
        )

        val plain = BookingTarget(BookingKey("12", "77"), isProposal = false)
        for (type in listOf(
            AppointmentType.SCHEDULED,
            AppointmentType.APPROVED_FROM_PROPOSAL,
            AppointmentType.APPROVED_FROM_CONVOCATION,
            AppointmentType.APPROVED_FROM_WAITING_LIST,
        )) {
            assertEquals(plain, appointment(type).toBookingTarget(), type.name)
        }
        assertEquals(plain.copy(kind = BookingKind.EXAMS), appointment(AppointmentType.EXAMS).toBookingTarget())
        assertEquals(plain.copy(isProposal = true), appointment(AppointmentType.PROPOSAL).toBookingTarget())
        for (type in listOf(
            AppointmentType.NONE,
            AppointmentType.CONVOCATION_WITHOUT_APPOINTMENT,
            AppointmentType.WAITING_LIST,
        )) {
            assertNull(appointment(type).toBookingTarget(), type.name)
        }
        for (type in AppointmentType.entries) {
            assertNull(appointment(type, key = null).toBookingTarget(), "no key ${type.name}")
        }
        assertEquals(
            BookingTarget(BookingKey("3", "1005"), false),
            appointment(AppointmentType.SCHEDULED, RecordKey(3, 1005)).toBookingTarget(),
        )
    }

    // ---- privacy ----

    @Test
    fun errors_never_carry_request_or_reply_secrets() = runTest {
        val env = ApiTestEnv()
        env.http.enqueue(env.server.serviceUrl(service, "GetMesiPerDonazione"), """{"d":"{\"BaseOR\":5}"}""")

        val e = assertFailsWith<ProtocolException> { BookingApi(env.client).months(env.credentials, choice, today) }

        assertMalformed(e)
        assertNoLeak(e, listOf(env.credentials.saltedPassword, "3456", "20261218"))
    }
}
