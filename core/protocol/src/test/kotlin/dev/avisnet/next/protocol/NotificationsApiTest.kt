package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

@OptIn(ServerStateChange::class)
class NotificationsApiTest {
    // ---- fixtures: synthetic data only ----

    private fun text(value: String): JsonPrimitive = JsonPrimitive(value)

    /** A notification with every key the contract lists (docs/api/10-v1-endpoints.md, 8.1), synthetic values. */
    private val fullNotification: JsonObject = JsonObject(
        linkedMapOf<String, JsonElement>(
            "Titolo" to text("Titolo di prova"),
            "Messaggio" to text("Messaggio di prova"),
            "DataOraInvioXCG" to text("20261218101530"),
            "Tipo" to JsonPrimitive(1),
        ),
    )

    private fun notification(vararg changes: Pair<String, JsonElement>): JsonObject = JsonObject(fullNotification + changes)

    private fun notificationWithout(vararg keys: String): JsonObject = JsonObject(fullNotification - keys.toSet())

    private fun resultOf(vararg items: JsonObject): String = JsonArray(items.toList()).toString()

    /** Parses [item] through the wire path: one list call whose `Result` holds only it. */
    private suspend fun parsed(item: JsonObject): MobileNotification {
        val env = ApiTestEnv()
        env.enqueueEntity("MobileNotifica", "GetEntities", resultOf(item))
        return NotificationsApi(env.client).list(env.credentials, SINCE).single()
    }

    private fun assertMalformed(error: Throwable) {
        val e = assertIs<ProtocolException>(error)
        assertIs<ProtocolError.Malformed>(e.error)
        assertNull(e.cause)
        assertTrue(e.message.orEmpty().startsWith("Malformed reply:"), "unexpected message: ${e.message}")
    }

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text.trimIndent())

    private val listUrl = "https://example.test/avis/Server/WebServices/MobileNotificaWS.asmx/GetEntities"
    private val setDeviceUrl = "https://example.test/avis/Server/WebServices/MobileNotificaWS.asmx/SetDeviceID"
    private val timestampUrl = "https://example.test/avis/Server/WebServices/LoginWS.asmx/GetTimestamp"

    private val device = DeviceRegistration(
        pushToken = "FAKE-FCM-TOKEN",
        installationId = "FAKE-ANDROID-ID",
        platform = DevicePlatform.ANDROID,
        appVersion = "1046",
        hasNotificationPermission = true,
        ignoresBatteryOptimization = false,
    )

    private fun deviceSecrets(env: ApiTestEnv) = listOf(env.credentials.saltedPassword, "FAKE-FCM-TOKEN", "FAKE-ANDROID-ID", "12|3456")

    // ---- list: request ----

    @Test
    fun list_sends_the_documented_argument() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("MobileNotifica", "GetEntities", "[]")
        env.enqueueEntity("MobileNotifica", "GetEntities", "[]")
        val api = NotificationsApi(env.client)

        api.list(env.credentials, since = LocalDate.of(2026, 12, 3))
        api.list(env.credentials, since = LocalDate.of(2026, 1, 5), maxRows = 5)

        assertEquals(listOf(listUrl, listUrl), env.http.calls.map { it.url })
        val first = env.sentEntity("MobileNotifica", "GetEntities", 0)
        // The whole Argument, donor key (IDSezione/Numero, not the ...Donatore names) included.
        assertEquals(
            json(
                """
                {"OrderByExpression":"DataOraInvio DESC","MaxRows":20,"IDSezione":12,"Numero":3456,"DaData":"20261203"}
                """,
            ),
            first["Argument"],
        )
        assertEquals(
            json("""{"OrderByExpression":"DataOraInvio DESC","MaxRows":5,"IDSezione":12,"Numero":3456,"DaData":"20260105"}"""),
            env.sentEntity("MobileNotifica", "GetEntities", 1)["Argument"],
        )
        assertEquals(JsonPrimitive("it-IT"), first["Locale"])
        assertEquals(15, NotificationsApi.DEFAULT_LOOKBACK_DAYS)
        val argument = first.getValue("Argument").jsonObject
        assertFalse("StartPage" in argument)
        assertFalse("StartRow" in argument)
        assertFalse("IDSezioneDonatore" in argument)
        assertFalse("NumeroDonatore" in argument)
        for (key in listOf("MaxRows", "IDSezione", "Numero")) {
            val value = argument.getValue(key)
            assertIs<JsonPrimitive>(value)
            assertFalse(value.isString, "$key must be a JSON number")
            assertTrue(value.content.toIntOrNull() != null, "$key must be an integer")
        }
        assertTrue(argument.getValue("DaData").let { it is JsonPrimitive && it.isString })
    }

    @Test
    fun list_rejects_non_positive_max_rows() = runTest {
        val env = ApiTestEnv()
        val api = NotificationsApi(env.client)

        for (bad in listOf(0, -1, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("maxRows $bad") { api.list(env.credentials, SINCE, maxRows = bad) }
        }
        // Nothing was sent.
        assertTrue(env.http.calls.isEmpty())
    }

    @Test
    fun application_error_is_thrown_as_ProtocolException() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntityError("MobileNotifica", "GetEntities", "Errore di prova")

        val e = assertFailsWith<ProtocolException> { NotificationsApi(env.client).list(env.credentials, SINCE) }

        assertEquals(ProtocolError.Application("Errore di prova"), e.error)
    }

    // ---- list: parsing ----

    @Test
    fun list_parses_title_message_date_and_type() = runTest {
        val item = parsed(fullNotification)

        assertEquals(
            MobileNotification(
                title = "Titolo di prova",
                message = "Messaggio di prova",
                sentOn = LocalDate.of(2026, 12, 18),
                sentTime = LocalTime.of(10, 15, 30),
                type = NotificationType.SUSPENSION,
            ),
            item,
        )
        // Tipo: 1, 2, another number and an absent key.
        assertEquals(NotificationType.SUSPENSION, parsed(notification("Tipo" to JsonPrimitive(1))).type)
        assertEquals(NotificationType.MERIT, parsed(notification("Tipo" to JsonPrimitive(2))).type)
        assertEquals(NotificationType.GENERIC, parsed(notification("Tipo" to JsonPrimitive(3))).type)
        assertEquals(NotificationType.GENERIC, parsed(notificationWithout("Tipo")).type)
        assertEquals(1, NotificationType.SUSPENSION.code)
        assertEquals(2, NotificationType.MERIT.code)
        assertNull(NotificationType.GENERIC.code)
    }

    @Test
    fun type_reads_numeric_strings_and_defaults_to_generic_for_anything_else() = runTest {
        assertEquals(NotificationType.SUSPENSION, parsed(notification("Tipo" to text("1"))).type)
        assertEquals(NotificationType.MERIT, parsed(notification("Tipo" to text(" 2 "))).type)
        val generic = listOf<JsonElement>(
            JsonPrimitive(0),
            JsonPrimitive(-1),
            JsonPrimitive(99),
            JsonPrimitive(1.5),
            text("abc"),
            text(""),
            text("Nessun valore"),
            JsonNull,
            JsonObject(emptyMap()),
            JsonArray(emptyList()),
        )
        for (value in generic) {
            val item = parsed(notification("Tipo" to value))

            assertEquals(NotificationType.GENERIC, item.type, "Tipo $value")
            // The rest of the item is read.
            assertEquals("Messaggio di prova", item.message, "Tipo $value")
        }
    }

    @Test
    fun date_with_time_part_and_date_only_both_parse() = runTest {
        // [RF3]
        val withTime = parsed(notification("DataOraInvioXCG" to text("20261218101530")))
        assertEquals(LocalDate.of(2026, 12, 18), withTime.sentOn)
        assertEquals(LocalTime.of(10, 15, 30), withTime.sentTime)

        // 24-hour clock (`HH`, not the legacy's 12-hour `hh`).
        val afternoon = parsed(notification("DataOraInvioXCG" to text("20260305154500")))
        assertEquals(LocalDate.of(2026, 3, 5), afternoon.sentOn)
        assertEquals(LocalTime.of(15, 45), afternoon.sentTime)

        val dateOnly = parsed(notification("DataOraInvioXCG" to text("20261218")))
        assertEquals(LocalDate.of(2026, 12, 18), dateOnly.sentOn)
        assertNull(dateOnly.sentTime)

        // Blanks are trimmed; a time that does not exist on a valid date keeps the date.
        assertEquals(LocalTime.of(10, 15, 30), parsed(notification("DataOraInvioXCG" to text(" 20261218101530 "))).sentTime)
        val badTime = parsed(notification("DataOraInvioXCG" to text("20261218250000")))
        assertEquals(LocalDate.of(2026, 12, 18), badTime.sentOn)
        assertNull(badTime.sentTime)

        val noDate = listOf<JsonElement?>(
            text("00000000"),
            text("00000000000000"),
            text("00010101"),
            text("00010101000000"),
            text("18991231235959"),
            text("18991231"),
            text("x"),
            text(""),
            text("   "),
            text("2026-12-18"),
            text("202612181015"),
            text("20261340"),
            text("Nessun valore"),
            JsonNull,
            JsonObject(emptyMap()),
            null,
        )
        for (bad in noDate) {
            val item = parsed(if (bad == null) notificationWithout("DataOraInvioXCG") else notification("DataOraInvioXCG" to bad))

            assertNull(item.sentOn, "DataOraInvioXCG $bad")
            assertNull(item.sentTime, "DataOraInvioXCG $bad")
            // The other fields are not affected.
            assertEquals("Messaggio di prova", item.message, "DataOraInvioXCG $bad")
            assertEquals(NotificationType.SUSPENSION, item.type, "DataOraInvioXCG $bad")
        }
    }

    @Test
    fun empty_null_and_absent_result_give_empty_list() = runTest {
        // [RF1]
        for (resultJson in listOf("[]", "null", null)) {
            val env = ApiTestEnv()
            env.enqueueEntity("MobileNotifica", "GetEntities", resultJson)

            assertEquals(emptyList(), NotificationsApi(env.client).list(env.credentials, SINCE), "Result $resultJson")
        }
    }

    @Test
    fun an_item_with_only_unknown_or_empty_fields_is_kept_as_an_empty_notification() = runTest {
        // [RF1][RF2] A sparse row is shown, not dropped.
        val env = ApiTestEnv()
        env.enqueueEntity(
            "MobileNotifica",
            "GetEntities",
            """[{},{"Titolo":null,"Messaggio":"Nessun valore","DataOraInvioXCG":"","Tipo":null,"Altro":1}]""",
        )

        val items = NotificationsApi(env.client).list(env.credentials, SINCE)

        val empty = MobileNotification(title = null, message = null, sentOn = null, sentTime = null, type = NotificationType.GENERIC)
        assertEquals(listOf(empty, empty), items)
    }

    @Test
    fun placeholder_title_and_message_become_null() = runTest {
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
                    notificationWithout("Titolo", "Messaggio")
                } else {
                    notification("Titolo" to placeholder, "Messaggio" to placeholder)
                },
            )
            assertNull(item.title, "Titolo $placeholder")
            assertNull(item.message, "Messaggio $placeholder")
            // The rest of the item is read.
            assertEquals(LocalDate.of(2026, 12, 18), item.sentOn)
            assertEquals(NotificationType.SUSPENSION, item.type)
        }

        // The two fields are independent, and real values are trimmed.
        val onlyMessage = parsed(notification("Titolo" to text("Nessun valore"), "Messaggio" to text("  Testo prova ")))
        assertNull(onlyMessage.title)
        assertEquals("Testo prova", onlyMessage.message)
    }

    @Test
    fun localized_message_passes_through_unchanged() = runTest {
        // [RF4] No recasing, no translation, only the trim; the request carries the client's locale.
        val env = ApiTestEnv(locale = "de-DE")
        val messages = listOf(
            "Ihre Sperre endet am 01.01.2027 - danke!",
            "Mühlbach/Rio di Pusteria: Hauptstraße 5",
            "La tua sospensione finisce l'1/1/2027, grazie",
            "ACHTUNG: Termin",
        )
        val items = messages.map { notification("Messaggio" to text(it), "Titolo" to text("Bolzano/Bozen")) }
        env.enqueueEntity("MobileNotifica", "GetEntities", resultOf(*items.toTypedArray()))

        val result = NotificationsApi(env.client).list(env.credentials, SINCE)

        assertEquals(JsonPrimitive("de-DE"), env.sentEntity("MobileNotifica", "GetEntities")["Locale"])
        assertEquals(messages, result.map { it.message })
        assertEquals(List(messages.size) { "Bolzano/Bozen" }, result.map { it.title })
    }

    @Test
    fun unknown_fields_are_ignored() = runTest {
        val withExtras = JsonObject(
            fullNotification + mapOf(
                "CampoNuovo" to text("valore"),
                "Annidato" to json("""{"Messaggio":"Altro","Lista":[1,2]}"""),
                "Nullo" to JsonNull,
            ),
        )

        assertEquals(parsed(fullNotification), parsed(withExtras))
    }

    @Test
    fun server_order_is_preserved() = runTest {
        val env = ApiTestEnv()
        // Neither ascending nor descending: the list keeps the server's order.
        val items = listOf(
            notification("Messaggio" to text("c"), "DataOraInvioXCG" to text("20261220101530")),
            notification("Messaggio" to text("a"), "DataOraInvioXCG" to text("20261218")),
            notification("Messaggio" to text("d"), "DataOraInvioXCG" to text("00000000")),
            notification("Messaggio" to text("b"), "DataOraInvioXCG" to text("20270105090000")),
        )
        env.enqueueEntity("MobileNotifica", "GetEntities", resultOf(*items.toTypedArray()))

        val result = NotificationsApi(env.client).list(env.credentials, SINCE)

        assertEquals(listOf("c", "a", "d", "b"), result.map { it.message })
        assertEquals(listOf<LocalDate?>(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 18), null, LocalDate.of(2027, 1, 5)), result.map { it.sentOn })
    }

    @Test
    fun non_array_result_and_non_object_items_are_Malformed_without_content() = runTest {
        val secrets = listOf("SECRET-TEXT", "Messaggio di prova", "20261218")
        val results = listOf(
            "\"SECRET-TEXT\"",
            "42",
            "true",
            """{"Messaggio":"Messaggio di prova","DataOraInvioXCG":"20261218101530"}""",
            "[1]",
            """["SECRET-TEXT"]""",
            "[null]",
            """[[{"Messaggio":"Messaggio di prova"}]]""",
            // One good item does not hide a bad one: the contract changed, say so.
            """[{"Messaggio":"Messaggio di prova","Tipo":1},"SECRET-TEXT"]""",
        )
        for (resultJson in results) {
            val env = ApiTestEnv()
            env.enqueueEntity("MobileNotifica", "GetEntities", resultJson)

            val e = assertFailsWith<ProtocolException>("Result $resultJson") { NotificationsApi(env.client).list(env.credentials, SINCE) }

            assertMalformed(e)
            assertNoLeak(e, secrets)
        }
    }

    // ---- registerDevice ----

    @Test
    fun registerDevice_sends_the_documented_dialect_B_body() = runTest {
        val env = ApiTestEnv()
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")

        val result: Unit = NotificationsApi(env.client).registerDevice(env.credentials, device)

        assertEquals(Unit, result)
        assertEquals(listOf(setDeviceUrl), env.http.calls.map { it.url })
        val sent = env.sentAnonymous("MobileNotificaWS", "SetDeviceID")
        // The whole inner object. PIN is the saltedPassword itself (not a signature).
        assertEquals(
            json(
                """
                {"IDSezione":"12","Numero":"3456","PIN":"${env.credentials.saltedPassword}","IDDevice":"FAKE-FCM-TOKEN",
                 "UUID":"FAKE-ANDROID-ID","DeviceType":2,"AppVersion":"1046","HasNotificationsPermission":true,
                 "IgnoreBatteryOptimization":"false","Locale":"it-IT"}
                """,
            ),
            sent,
        )
        assertEquals(JsonPrimitive(env.credentials.saltedPassword), sent["PIN"])
        assertFalse("Timestamp" in sent)
        // Types: the donor key as strings (unlike the list), DeviceType a number, the flag a boolean.
        for (key in listOf("IDSezione", "Numero", "IDDevice", "UUID", "AppVersion", "PIN", "IgnoreBatteryOptimization")) {
            val value = sent.getValue(key)
            assertTrue(value is JsonPrimitive && value.isString, "$key must be a JSON string")
        }
        val deviceType = sent.getValue("DeviceType") as JsonPrimitive
        assertFalse(deviceType.isString)
        val permission = sent.getValue("HasNotificationsPermission") as JsonPrimitive
        assertFalse(permission.isString)
        assertEquals("true", permission.content)
    }

    @Test
    fun registerDevice_sends_null_for_unknown_installation_id_and_battery_state() = runTest {
        val env = ApiTestEnv()
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")

        NotificationsApi(env.client).registerDevice(
            env.credentials,
            device.copy(installationId = null, ignoresBatteryOptimization = null),
        )

        val sent = env.sentAnonymous("MobileNotificaWS", "SetDeviceID")
        assertTrue("UUID" in sent, "UUID must be present")
        assertTrue("IgnoreBatteryOptimization" in sent, "IgnoreBatteryOptimization must be present")
        assertEquals(JsonNull, sent["UUID"])
        assertEquals(JsonNull, sent["IgnoreBatteryOptimization"])
        assertEquals(JsonPrimitive("FAKE-FCM-TOKEN"), sent["IDDevice"])
    }

    @Test
    fun registerDevice_sends_battery_state_as_text() = runTest {
        val env = ApiTestEnv()
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")
        val api = NotificationsApi(env.client)

        api.registerDevice(env.credentials, device.copy(ignoresBatteryOptimization = true))
        api.registerDevice(env.credentials, device.copy(ignoresBatteryOptimization = false))

        assertEquals(JsonPrimitive("true"), env.sentAnonymous("MobileNotificaWS", "SetDeviceID", 0)["IgnoreBatteryOptimization"])
        assertEquals(JsonPrimitive("false"), env.sentAnonymous("MobileNotificaWS", "SetDeviceID", 1)["IgnoreBatteryOptimization"])
    }

    @Test
    fun registerDevice_uses_device_type_1_for_ios() = runTest {
        val env = ApiTestEnv()
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")

        NotificationsApi(env.client).registerDevice(
            env.credentials,
            device.copy(platform = DevicePlatform.IOS, hasNotificationPermission = false),
        )

        val sent = env.sentAnonymous("MobileNotificaWS", "SetDeviceID")
        assertEquals(JsonPrimitive(1), sent["DeviceType"])
        assertEquals(JsonPrimitive(false), sent["HasNotificationsPermission"])
    }

    @Test
    fun registerDevice_locale_follows_the_client() = runTest {
        val env = ApiTestEnv(locale = "de-DE")
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")

        NotificationsApi(env.client).registerDevice(env.credentials, device)

        assertEquals(JsonPrimitive("de-DE"), env.sentAnonymous("MobileNotificaWS", "SetDeviceID")["Locale"])
    }

    @Test
    fun registerDevice_does_not_sign_or_calibrate() = runTest {
        val env = ApiTestEnv(calibrated = false)
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")

        NotificationsApi(env.client).registerDevice(env.credentials, device)

        assertFalse(env.clock.isCalibrated)
        // One request only: no GetTimestamp.
        assertEquals(1, env.http.calls.size)
        assertEquals(listOf(setDeviceUrl), env.http.calls.map { it.url })
        assertTrue(env.http.calls.none { it.url == timestampUrl })
        assertFalse("Timestamp" in env.sentAnonymous("MobileNotificaWS", "SetDeviceID"))
    }

    @Test
    fun registerDevice_failure_throws_Application_without_leaking_secrets() = runTest {
        val env = ApiTestEnv()
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID", ok = false, error = "Dispositivo non valido")

        val e = assertFailsWith<ProtocolException> { NotificationsApi(env.client).registerDevice(env.credentials, device) }

        // The server's own text is the message (documented exception); nothing from the request is.
        assertEquals(ProtocolError.Application("Dispositivo non valido"), e.error)
        assertEquals("Dispositivo non valido", e.message)
        assertNull(e.cause)
        assertNoLeak(e, deviceSecrets(env))
        // A refusal is not retried.
        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun registerDevice_failure_without_text_still_throws_Application() = runTest {
        val env = ApiTestEnv()
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID", ok = false, error = null, warning = "FAKE-WARNING")
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID", ok = false, error = "  ")

        val api = NotificationsApi(env.client)
        val failures = listOf(
            assertFailsWith<ProtocolException> { api.registerDevice(env.credentials, device) },
            assertFailsWith<ProtocolException> { api.registerDevice(env.credentials, device) },
        )

        for (e in failures) {
            assertIs<ProtocolError.Application>(e.error)
            assertNull(e.error.message)
            assertNotNull(e.message) // fixed fallback, never empty
            assertNoLeak(e, deviceSecrets(env) + "FAKE-WARNING")
        }
    }

    @Test
    fun registerDevice_malformed_reply_is_Malformed_without_content() = runTest {
        val env = ApiTestEnv()
        env.http.enqueue(
            setDeviceUrl,
            """{"d":"${env.credentials.saltedPassword}"}""",
        )

        val e = assertFailsWith<ProtocolException> { NotificationsApi(env.client).registerDevice(env.credentials, device) }

        assertMalformed(e)
        assertNoLeak(e, deviceSecrets(env))
    }

    @Test
    fun registerDevice_transport_failure_propagates_unchanged_and_is_not_retried() = runTest {
        val env = ApiTestEnv()
        val failure = TransportException(null, "timeout")
        env.http.enqueueFailure(setDeviceUrl, failure)
        // A second reply is available: it must stay unused.
        env.enqueueAnonymous("MobileNotificaWS", "SetDeviceID")

        val e = assertFailsWith<TransportException> { NotificationsApi(env.client).registerDevice(env.credentials, device) }

        assertSame(failure, e)
        assertEquals(1, env.http.calls.size)
        assertNoLeak(e, deviceSecrets(env))
    }

    @Test
    fun registerDevice_is_marked_as_a_server_state_change_and_list_is_not() {
        val methods = NotificationsApi::class.java.declaredMethods
        val register = methods.filter { it.name == "registerDevice" }
        val list = methods.filter { it.name == "list" }

        assertTrue(register.isNotEmpty())
        assertTrue(register.all { it.isAnnotationPresent(ServerStateChange::class.java) })
        assertTrue(list.isNotEmpty())
        assertTrue(list.none { it.isAnnotationPresent(ServerStateChange::class.java) })
    }

    // ---- privacy ----

    @Test
    fun toString_of_notification_is_redacted() = runTest {
        val item = parsed(fullNotification)
        val secrets = listOf("Titolo di prova", "Messaggio di prova", "2026", "1218", "10:15", "SUSPENSION")

        val rendered = item.toString()

        assertEquals("MobileNotification(***)", rendered)
        for (secret in secrets) assertFalse(secret in rendered, "'$secret' in $rendered")
        // Derived text does not leak either: copy keeps the override, and the empty item is redacted too.
        assertEquals("MobileNotification(***)", item.copy(message = "Altro").toString())
        assertEquals("MobileNotification(***)", parsed(JsonObject(emptyMap())).toString())
    }

    @Test
    fun toString_of_device_registration_is_redacted() {
        val rendered = device.toString()

        assertEquals("DeviceRegistration(***)", rendered)
        for (secret in listOf("FAKE-FCM-TOKEN", "FAKE-ANDROID-ID", "1046", "ANDROID", "pushToken")) {
            assertFalse(secret in rendered, "'$secret' in $rendered")
        }
        assertEquals("DeviceRegistration(***)", device.copy(installationId = null).toString())
        // Still usable as a value.
        assertEquals(device, device.copy())
    }

    @Test
    fun errors_never_quote_the_reply() = runTest {
        // A malformed reply carries a fixed message even when the body holds personal data.
        val env = ApiTestEnv()
        env.enqueueEntity("MobileNotifica", "GetEntities", """[{"Messaggio":"Messaggio di prova","Titolo":"Titolo di prova"}, 5]""")

        val e = assertFailsWith<ProtocolException> { NotificationsApi(env.client).list(env.credentials, SINCE) }

        assertMalformed(e)
        assertNoLeak(e, listOf("Messaggio di prova", "Titolo di prova", "Messaggio"))
    }

    private companion object {
        val SINCE: LocalDate = LocalDate.of(2026, 12, 3)
    }
}
