package dev.avisnet.next.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Raised when a server response does not have the expected shape (non-JSON body, missing `d`,
 * truncated JSON, ...). The message is a fixed string: it never embeds any part of the body
 * (login replies carry the salted password), and no cause is ever attached because parser
 * exceptions quote the input.
 */
class MalformedResponseException(message: String) : Exception(message)

/**
 * Decodes the ASMX `{"d": ...}` response envelope without `eval` (docs/api/00-overview.md, sec. 3).
 *
 * The legacy client does `typeof d == 'string' ? eval('(' + d + ')') : d`; here a string `d` is
 * re-parsed only when its text is a JSON object or array, so a bare numeric string such as a
 * GetTimestamp value stays a string.
 */
object Asmx {
    /**
     * Returns the payload of `d`: an object or array as is, a string holding a JSON object or
     * array as the parsed element, any other string or a number/boolean as a [JsonPrimitive].
     * A string that starts like JSON but does not parse stays a string.
     *
     * @throws MalformedResponseException if [body] is not a JSON object, or `d` is absent or null.
     */
    fun unwrap(body: String): JsonElement {
        // SerializationException extends IllegalArgumentException.
        val root = try {
            Json.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            throw malformed("not valid JSON")
        }
        if (root !is JsonObject) throw malformed("body is not a JSON object")

        val d = root["d"]
        if (d == null || d is JsonNull) throw malformed("missing or null 'd'")

        if (d is JsonPrimitive && d.isString) {
            val text = d.content.trimStart()
            if (text.startsWith('{') || text.startsWith('[')) {
                val nested = try {
                    Json.parseToJsonElement(text)
                } catch (_: IllegalArgumentException) {
                    null
                }
                if (nested is JsonObject || nested is JsonArray) return nested
            }
        }
        return d
    }

    /**
     * Like [unwrap] but returns the text of a primitive `d`: a string as is, a number as written,
     * a boolean as `"true"` / `"false"` (e.g. GetTimestamp). No quote stripping happens here.
     *
     * @throws MalformedResponseException if `d` is an object or array, or as for [unwrap].
     */
    fun unwrapString(body: String): String {
        val d = unwrap(body)
        if (d !is JsonPrimitive) throw malformed("'d' is not a primitive value")
        return d.content
    }

    // Fixed strings only, no body and no cause: parser exceptions quote the input (may hold secrets).
    private fun malformed(reason: String) = MalformedResponseException("Malformed ASMX response ($reason)")
}
