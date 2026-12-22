package dev.avisnet.next.protocol

import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RequestSignerTest {
    private val salted =
        "ApenuLwaz67Lh7iC4U6XMZ8QrSvMNtG4z6Jy2BcdIO1n92fpeNFB3tz52QJmxNdxyWlXN/vwvYVn3hrxLxqv+A=="
    private val signature =
        "9aOXmTVr83X3A+elvNKmgZnT+C2CGjs2eudABoj+7cjPr8Qrcj5hf1Aq87Oo0Qkm7eBMSrOTwrYc7J1/2i0LRA=="
    private val timestamp = "20261218101530123"
    private val credentials = Credentials(DonorIdentity("12", "3456"), salted)
    private val signer = RequestSigner(
        ServerClock(now = { Instant.parse("2026-12-18T10:15:30.123Z") }, zone = ZoneOffset.UTC),
    )

    private fun outer(body: String, field: String): JsonObject {
        val root = Json.parseToJsonElement(body).jsonObject
        assertEquals(setOf(field), root.keys)
        return root
    }

    private fun inner(body: String, field: String): JsonObject {
        val value = outer(body, field).getValue(field)
        assertTrue(value is JsonPrimitive && value.isString, "$field must be a JSON string")
        return Json.parseToJsonElement(value.content).jsonObject
    }

    @Test
    fun custom_signs_with_salted_password_and_timestamp() {
        val json = inner(signer.custom(credentials, "it"), "jsonString")

        assertEquals(signature, json.getValue("PIN").jsonPrimitive.content)
        assertEquals(timestamp, json.getValue("Timestamp").jsonPrimitive.content)
    }

    @Test
    fun custom_body_wraps_inner_json_as_string() {
        val body = signer.custom(credentials, "it")
        val value = outer(body, "jsonString").getValue("jsonString")

        assertTrue(value is JsonPrimitive && value.isString)
        assertTrue(Json.parseToJsonElement(value.content) is JsonObject)
    }

    @Test
    fun custom_ids_are_strings() {
        val json = inner(signer.custom(credentials, "it"), "jsonString")

        assertEquals(JsonPrimitive("12"), json.getValue("IDSezioneDonatore"))
        assertEquals(JsonPrimitive("3456"), json.getValue("NumeroDonatore"))
    }

    @Test
    fun custom_args_override_base_fields() {
        val args = buildJsonObject { put("IDSezioneDonatore", 12) }
        val raw = (outer(signer.custom(credentials, "it", args), "jsonString")
            .getValue("jsonString") as JsonPrimitive).content
        val json = Json.parseToJsonElement(raw).jsonObject

        assertEquals(JsonPrimitive(12), json.getValue("IDSezioneDonatore"))
        assertEquals(1, Regex("\"IDSezioneDonatore\"").findAll(raw).count())
        assertEquals(
            listOf("IDSezioneDonatore", "NumeroDonatore", "PIN", "Timestamp", "Locale"),
            json.keys.toList(),
        )
    }

    @Test
    fun custom_includes_locale_and_args() {
        val args = buildJsonObject { put("Anno", 2026) }
        val json = inner(signer.custom(credentials, "en", args), "jsonString")

        assertEquals("en", json.getValue("Locale").jsonPrimitive.content)
        assertEquals(JsonPrimitive(2026), json.getValue("Anno"))
        assertEquals("Anno", json.keys.last())
    }

    @Test
    fun entity_login_request_uses_pipe_username_and_signed_password() {
        val json = inner(signer.entity(credentials, "it"), "requestStr")
        val login = json.getValue("LoginRequest").jsonObject

        assertEquals("12|3456", login.getValue("UserName").jsonPrimitive.content)
        assertEquals(signature, login.getValue("Password").jsonPrimitive.content)
        assertEquals(timestamp, login.getValue("Timestamp").jsonPrimitive.content)
    }

    @Test
    fun entity_locale_is_top_level() {
        val json = inner(signer.entity(credentials, "en"), "requestStr")

        assertEquals("en", json.getValue("Locale").jsonPrimitive.content)
        assertFalse(json.getValue("LoginRequest").jsonObject.containsKey("Locale"))
    }

    @Test
    fun entity_omits_Argument_when_null() {
        val json = inner(signer.entity(credentials, "it"), "requestStr")

        assertFalse(json.containsKey("Argument"))
    }

    @Test
    fun entity_omits_Argument_when_JsonNull() {
        val json = inner(signer.entity(credentials, "it", JsonNull), "requestStr")

        assertFalse(json.containsKey("Argument"))
        assertEquals(listOf("LoginRequest", "Locale"), json.keys.toList())
    }

    @Test
    fun entity_sends_empty_string_Argument() {
        // Unlike the legacy client, an empty-string Argument is sent (only null / JsonNull are omitted).
        val json = inner(signer.entity(credentials, "it", JsonPrimitive("")), "requestStr")

        assertEquals(JsonPrimitive(""), json.getValue("Argument"))
    }

    @Test
    fun custom_keeps_JsonNull_args_as_they_are() {
        val args = buildJsonObject {
            put("Filtro", JsonNull)
            put("Anno", 2026)
        }
        val json = inner(signer.custom(credentials, "it", args), "jsonString")

        assertEquals(JsonNull, json.getValue("Filtro"))
        assertEquals(JsonPrimitive(2026), json.getValue("Anno"))
    }

    @Test
    fun entity_keeps_Argument_when_present() {
        val argument: JsonElement = buildJsonObject { put("Id", 7) }
        val withObject = inner(signer.entity(credentials, "it", argument), "requestStr")
        val withNumber = inner(signer.entity(credentials, "it", JsonPrimitive(42)), "requestStr")

        assertEquals(argument, withObject.getValue("Argument"))
        assertEquals(JsonPrimitive(42), withNumber.getValue("Argument"))
    }

    @Test
    fun anonymous_adds_locale_and_keeps_args() {
        val args = buildJsonObject { put("Provincia", "MI") }
        val json = inner(signer.anonymous("it", args), "jsonString")

        assertEquals(JsonPrimitive("MI"), json.getValue("Provincia"))
        assertEquals(JsonPrimitive("it"), json.getValue("Locale"))
        assertFalse(json.containsKey("PIN"))
    }

    @Test
    fun anonymous_args_locale_wins() {
        val args = buildJsonObject { put("Locale", "fr") }
        val json = inner(signer.anonymous("it", args), "jsonString")

        assertEquals(JsonPrimitive("fr"), json.getValue("Locale"))
    }

    @Test
    fun timestamp_is_read_once_per_request() {
        var calls = 0
        val base = Instant.parse("2026-12-18T10:15:30.000Z")
        val ticking = RequestSigner(
            ServerClock(now = { base.plusMillis(calls++.toLong()) }, zone = ZoneOffset.UTC),
        )

        val custom = inner(ticking.custom(credentials, "it"), "jsonString")
        val ts = custom.getValue("Timestamp").jsonPrimitive.content
        assertEquals(PinSigner.sign(salted, ts), custom.getValue("PIN").jsonPrimitive.content)

        val entity = inner(ticking.entity(credentials, "it"), "requestStr")
        val login = entity.getValue("LoginRequest").jsonObject
        val ets = login.getValue("Timestamp").jsonPrimitive.content
        assertEquals(PinSigner.sign(salted, ets), login.getValue("Password").jsonPrimitive.content)
        assertEquals(2, calls)
    }
}
