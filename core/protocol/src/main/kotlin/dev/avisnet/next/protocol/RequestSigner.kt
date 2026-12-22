package dev.avisnet.next.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Builds the HTTP bodies of the legacy dialects B, C and D. The inner JSON is serialized to a
 * string and wrapped in `jsonString` (B, C) or `requestStr` (D).
 *
 * Signed requests read [ServerClock.timestamp] exactly once, so the `Timestamp` field and the
 * signature always carry the same value. Bodies hold personal data: callers must not log them.
 */
class RequestSigner(private val clock: ServerClock) {
    /**
     * Dialect C. Inner object: `IDSezioneDonatore`, `NumeroDonatore` (both strings), `PIN`
     * (signature), `Timestamp`, `Locale`, then [args]. A key of [args] equal to a base key
     * replaces its value in the base position.
     */
    fun custom(credentials: Credentials, locale: String, args: JsonObject = JsonObject(emptyMap())): String {
        val timestamp = clock.timestamp()
        val fields = LinkedHashMap<String, JsonElement>()
        fields["IDSezioneDonatore"] = JsonPrimitive(credentials.identity.sectionId)
        fields["NumeroDonatore"] = JsonPrimitive(credentials.identity.donorNumber)
        fields["PIN"] = JsonPrimitive(PinSigner.sign(credentials.saltedPassword, timestamp))
        fields["Timestamp"] = JsonPrimitive(timestamp)
        fields["Locale"] = JsonPrimitive(locale)
        fields.putAll(args)
        return wrap("jsonString", JsonObject(fields))
    }

    /**
     * Dialect D. Inner object: `LoginRequest` (`UserName` = `"<sez>|<num>"`, signed `Password`,
     * `Timestamp`), `Argument` and the top-level `Locale`. `Argument` is omitted when [argument] is
     * `null` or [JsonNull]; an empty-string `Argument` IS sent, unlike the legacy client. Nulls inside
     * the argument itself are kept as they are.
     */
    fun entity(credentials: Credentials, locale: String, argument: JsonElement? = null): String {
        val timestamp = clock.timestamp()
        val inner = buildJsonObject {
            put(
                "LoginRequest",
                buildJsonObject {
                    put("UserName", credentials.identity.userName)
                    put("Password", PinSigner.sign(credentials.saltedPassword, timestamp))
                    put("Timestamp", timestamp)
                },
            )
            if (argument != null && argument !is JsonNull) put("Argument", argument)
            put("Locale", locale)
        }
        return wrap("requestStr", inner)
    }

    /** Dialect B (unsigned). Inner object: [args] plus `Locale`; a `Locale` in [args] wins. */
    fun anonymous(locale: String, args: JsonObject): String {
        val fields = LinkedHashMap<String, JsonElement>(args)
        if ("Locale" !in fields) fields["Locale"] = JsonPrimitive(locale)
        return wrap("jsonString", JsonObject(fields))
    }

    private fun wrap(field: String, inner: JsonObject): String =
        buildJsonObject { put(field, inner.toString()) }.toString()
}
