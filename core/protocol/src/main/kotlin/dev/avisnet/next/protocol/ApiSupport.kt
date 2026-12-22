package dev.avisnet.next.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Section id plus donor number of a record. [toString] is redacted: both are personal data. */
data class RecordKey(val sectionId: Int, val number: Int) {
    override fun toString(): String = "RecordKey(***)"
}

/**
 * Identifier for a request: a JSON integer when [text] is numeric (as the legacy `parseInt`:
 * `"012"` becomes `12`), otherwise the original string, unchanged, instead of failing.
 *
 * The number is read with `String.toIntOrNull`: a sign (`"+5"`, `"-3"`) and non-ASCII digits make a
 * number too, while `"12.0"`, `"1e3"`, hexadecimal and out-of-range texts stay strings.
 *
 * Unverified: A9 (whether the server accepts a string or an integer). A section that is not
 * numeric must not break a screen, and when in doubt the original value is not altered.
 */
internal fun idJson(text: String): JsonPrimitive {
    val number = text.trim().toIntOrNull()
    return if (number != null) JsonPrimitive(number) else JsonPrimitive(text)
}

/** Adds the donor of [identity] as integer fields [sectionField] and [numberField]. */
internal fun JsonObjectBuilder.putDonorKey(
    identity: DonorIdentity,
    sectionField: String = "IDSezioneDonatore",
    numberField: String = "NumeroDonatore",
) {
    put(sectionField, idJson(identity.sectionId))
    put(numberField, idJson(identity.donorNumber))
}

/** `{"IDSezione":12,"Numero":3456}`: the key of the donor as an entity argument. */
internal fun DonorIdentity.keyObject(): JsonObject = buildJsonObject { putDonorKey(this@keyObject, "IDSezione", "Numero") }

/** Paging argument of a list operation (`StartRow` is sent as `null`), plus the members of [extra]. */
internal fun listArgument(maxRows: Int, orderBy: String, extra: JsonObjectBuilder.() -> Unit = {}): JsonObject {
    require(maxRows > 0) { "maxRows must be positive" }
    return buildJsonObject {
        put("MaxRows", maxRows)
        put("OrderByExpression", orderBy)
        put("StartPage", 0)
        put("StartRow", JsonNull)
        extra()
    }
}

/**
 * `true` for a JSON string that is not valued (`""`, blanks, `"null"`, `"undefined"`, the "no value"
 * placeholder): the server's way to say "nothing here". Objects, arrays, numbers, booleans and valued
 * strings are not.
 */
internal fun JsonElement.isNotValuedString(): Boolean = this is JsonPrimitive && isString && !isValued(content)

/**
 * The objects of a `Result` array. `null` (or an absent `Result`), `[]` and a string that is not
 * valued ([isNotValuedString]) are an empty list.
 *
 * @throws ProtocolException `Malformed` (fixed message) if it is not an array of objects.
 */
internal fun JsonElement.resultObjects(): List<JsonObject> {
    if (this is JsonNull || isNotValuedString()) return emptyList()
    val array = this as? JsonArray ?: throw malformedReply("result is not an array")
    return array.map { it as? JsonObject ?: throw malformedReply("result item is not an object") }
}

/**
 * A `Result` holding a count: a number or a numeric string. `null`, a string that is not valued
 * ([isNotValuedString]) and negative values are 0.
 *
 * @throws ProtocolException `Malformed` (fixed message) for anything else.
 */
internal fun JsonElement.resultCount(): Int {
    if (this is JsonNull || isNotValuedString()) return 0
    val count = (this as? JsonPrimitive)?.content?.trim()?.toIntOrNull() ?: throw malformedReply("result is not a count")
    return count.coerceAtLeast(0)
}

/** The [RecordKey] of this object; `null` unless both parts are integers or numeric strings. */
internal fun JsonObject.recordKey(sectionField: String = "IDSezione", numberField: String = "Numero"): RecordKey? {
    val section = int(sectionField) ?: return null
    val number = int(numberField) ?: return null
    return RecordKey(section, number)
}
