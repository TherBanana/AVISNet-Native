package dev.avisnet.next.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Province configuration returned by the handshake (`OperationReply.GenericPayload`): a flat map
 * of feature flags and texts (docs/api/10-v1-endpoints.md, sec. 2.2).
 *
 * The province is usable only when [isEnabled]. The legacy client continued after a non-1
 * `provinceStatus`; callers of the new client must block instead.
 *
 * @property status `provinceStatus` as an integer; `0` when absent or not numeric.
 * @property flags every non-null payload entry as text (non-string values as their JSON text).
 */
class ProvinceConfig(val status: Int, val flags: Map<String, String>) {
    /** `true` only for `provinceStatus == 1` (valid license). */
    val isEnabled: Boolean get() = status == 1

    /** Value of the payload entry [name], or `null` if absent. */
    fun flag(name: String): String? = flags[name]

    override fun equals(other: Any?): Boolean =
        this === other || (other is ProvinceConfig && status == other.status && flags == other.flags)

    override fun hashCode(): Int = 31 * status + flags.hashCode()

    // Values are not dumped: the payload holds the province's contacts and texts.
    override fun toString() = "ProvinceConfig(status=$status, flags=${flags.size})"
}

/** Interprets the already unwrapped ([Asmx.unwrap]) reply of `Handshake` / `HandshakeLocalized`. */
object HandshakeParser {
    /**
     * @throws ProtocolException `Server` if `BaseOperationReply.OperationOK` is not `true`;
     * `Malformed` if the reply, `BaseOperationReply` or `GenericPayload` have the wrong shape.
     */
    fun parse(d: JsonElement): ProvinceConfig {
        val root = d as? JsonObject ?: throw malformedReply("reply is not an object")
        val base = root["BaseOperationReply"] as? JsonObject ?: throw malformedReply("reply has no BaseOperationReply")
        if (!base.isOperationOk()) throw ProtocolException(ProtocolError.Server(base.errorText()))

        val outer = root["OperationReply"]
        val payload = when (val element = (outer as? JsonObject)?.get("GenericPayload")) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> element
            else -> throw malformedReply("payload is not an object")
        }
        val flags = payload.entries
            .filter { it.value !is JsonNull }
            .associate { (key, value) -> key to if (value is JsonPrimitive) value.content else value.toString() }
        return ProvinceConfig(status = flags["provinceStatus"]?.trim()?.toIntOrNull() ?: 0, flags = flags)
    }
}
