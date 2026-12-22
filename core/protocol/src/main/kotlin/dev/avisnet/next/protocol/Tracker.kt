package dev.avisnet.next.protocol

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * A selectable province of the tracker (docs/api/00-overview.md, sec. 1.1).
 *
 * @property localizedNames `provinceName_<locale>` entries keyed by locale (e.g. `de-DE`).
 * @property webServiceRoot `provinceWebServiceRoot`, as served (see [ProvinceServer] for normalization).
 * @property licenseStatus `provinceLicenseStatus`: 1 ok, 2 not enrolled in AVISNet Mobile, 3 not
 *   enrolled in the AVISNet software; 0 = absent. The legacy client blocks only 2 and 3; the real
 *   gate is [ProvinceConfig.isEnabled] (province handshake), not this tracker value.
 */
data class Province(
    val id: String,
    val name: String,
    val localizedNames: Map<String, String>,
    val webServiceRoot: String,
    val licenseStatus: Int,
)

/** Decoded tracker document: global routing status, app status and the province list. */
data class TrackerInfo(
    val trackerStatus: Int,
    val trackerMessage: String?,
    val appStatus: Int,
    val appMessage: String?,
    val appMinimumVersion: Int?,
    val appSuggestedVersion: Int?,
    val provinces: List<Province>,
) {
    /** `false` means a global routing outage: show [trackerMessage] and retry later. */
    val isRoutingAvailable: Boolean get() = trackerStatus == 1

    /** `false` means the app is disabled: show [appMessage] and retry later. */
    val isAppEnabled: Boolean get() = appStatus == 1
}

/** Parses the tracker JSON (`GET <trackerLocation>`, docs/api/10-v1-endpoints.md, sec. 1.1). */
object TrackerParser {
    private const val LOCALIZED_NAME_PREFIX = "provinceName_"

    /**
     * Integers are accepted as numbers or numeric strings; a missing or non-numeric optional field
     * gives its default (status `0`, versions `null`, `provinceName` falls back to the id).
     *
     * @throws MalformedResponseException if [body] is not a JSON object, a container has the wrong
     * type, or a province lacks `provinceId` or `provinceWebServiceRoot`. The message is fixed and
     * never embeds [body].
     */
    fun parse(body: String): TrackerInfo {
        val root = try {
            Json.parseToJsonElement(body)
        } catch (_: SerializationException) {
            throw malformed("not valid JSON")
        } catch (_: IllegalArgumentException) {
            throw malformed("not valid JSON")
        }
        if (root !is JsonObject) throw malformed("not a JSON object")

        val app = when (val element = root["avisNetMobile"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> element
            else -> throw malformed("'avisNetMobile' is not an object")
        }
        val provinces = when (val element = app["provinces"]) {
            null, JsonNull -> emptyList()
            is JsonArray -> element.map { province(it) }
            else -> throw malformed("'provinces' is not an array")
        }
        return TrackerInfo(
            trackerStatus = root.int("trackerStatus") ?: 0,
            trackerMessage = root.text("trackerMessage"),
            appStatus = app.int("appStatus") ?: 0,
            appMessage = app.text("appMessage"),
            appMinimumVersion = app.int("appMinimumVersion"),
            appSuggestedVersion = app.int("appSuggestedVersion"),
            provinces = provinces,
        )
    }

    private fun province(element: JsonElement): Province {
        val o = element as? JsonObject ?: throw malformed("province is not an object")
        val id = o.text("provinceId")?.takeIf { it.isNotBlank() } ?: throw malformed("province without 'provinceId'")
        val root = o.text("provinceWebServiceRoot")?.takeIf { it.isNotBlank() }
            ?: throw malformed("province without 'provinceWebServiceRoot'")
        val localized = o.entries
            .filter { it.key.startsWith(LOCALIZED_NAME_PREFIX) && it.key.length > LOCALIZED_NAME_PREFIX.length }
            .mapNotNull { (key, value) -> value.primitiveText()?.let { key.removePrefix(LOCALIZED_NAME_PREFIX) to it } }
            .toMap()
        return Province(
            id = id,
            name = o.text("provinceName")?.takeIf { it.isNotBlank() } ?: id,
            localizedNames = localized,
            webServiceRoot = root,
            licenseStatus = o.int("provinceLicenseStatus") ?: 0,
        )
    }

    // Fixed strings only, no cause: parser exceptions quote the input.
    private fun malformed(reason: String) = MalformedResponseException("Malformed tracker response ($reason)")
}
