package dev.avisnet.next.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Placeholder text the legacy backend writes for "no value" (docs/api/00-overview.md, sec. 6.3). */
internal const val NO_VALUE_PLACEHOLDER = "Nessun valore"

/**
 * `true` if [text] holds a real value: after `trim` it is not empty, not `null`/`undefined` and
 * does not contain [NO_VALUE_PLACEHOLDER] (all comparisons ignore case).
 */
internal fun isValued(text: String?): Boolean {
    val t = text?.trim() ?: return false
    return t.isNotEmpty() &&
        !t.equals("null", ignoreCase = true) &&
        !t.equals("undefined", ignoreCase = true) &&
        !t.contains(NO_VALUE_PLACEHOLDER, ignoreCase = true)
}

/** Text of a JSON primitive (string, number, boolean); `null` for [JsonNull], objects, arrays or `null`. */
internal fun JsonElement?.primitiveText(): String? =
    (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

/** Raw text of [key] (not trimmed, placeholders kept); `null` if absent, null or not a primitive. */
internal fun JsonObject.text(key: String): String? = this[key].primitiveText()

/** Trimmed text of [key]; `null` if not [isValued] (absent, null, blank, "null", "Nessun valore"...). */
internal fun JsonObject.valued(key: String): String? = text(key)?.trim()?.takeIf { isValued(it) }

/**
 * [key] as an integer: JSON number or numeric string (trimmed); anything else is `null`. It is
 * `String.toIntOrNull`, so a sign (`"+5"`, `"-3"`) and non-ASCII digits are accepted, while `"12.0"`,
 * `"1e3"`, hexadecimal and out-of-range values are `null` (unlike `LegacyDates.parseDate8`, ASCII
 * only). Harmless for values read from the server.
 */
internal fun JsonObject.int(key: String): Int? = text(key)?.trim()?.toIntOrNull()

/** [key] as a boolean: JSON `true`/`false`, `"true"`/`"false"` (any case), `1`/`0` or `"1"`/`"0"`; else `null`. */
internal fun JsonObject.bool(key: String): Boolean? =
    when (text(key)?.trim()?.lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> null
    }

/** `OperationOK` is a JSON boolean `true` (not the string `"true"`, not `1`). */
internal fun JsonObject.isOperationOk(): Boolean {
    val ok = this["OperationOK"] as? JsonPrimitive ?: return false
    return !ok.isString && ok.booleanOrNull == true
}

/** `Error` text; absent, null or blank is `null`, so exception messages use the fixed fallback. */
internal fun JsonObject.errorText(): String? = text("Error")?.takeIf { it.isNotBlank() }

/** Fixed-message malformed-reply failure: never include response content, never a cause. */
internal fun malformedReply(reason: String): ProtocolException =
    ProtocolException(ProtocolError.Malformed("Malformed reply: $reason"))
