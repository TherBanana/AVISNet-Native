package dev.avisnet.next.protocol

import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Typed model, parser and API of the push notifications (`MobileNotificaWS`,
// docs/api/10-v1-endpoints.md, sec. 8, dialects D and B). "Wire" model like the others: no
// dependency, no `JsonElement`, text as the server wrote it (only trimmed, no recasing).

/**
 * What a notification is about (`Tipo`): `1` suspensions, `2` merits (the legacy opens the matching
 * page), anything else, absent or not a number is [GENERIC] (a "code" of `null`).
 */
enum class NotificationType(val code: Int?) {
    SUSPENSION(1),
    MERIT(2),
    GENERIC(null),
    ;

    internal companion object {
        fun fromCode(code: Int?): NotificationType = entries.firstOrNull { it.code != null && it.code == code } ?: GENERIC
    }
}

/**
 * One notification sent to the donor. [sentOn] and [sentTime] come from `DataOraInvioXCG`: 14
 * digits (`yyyyMMddHHmmss`) give date and time, 8 digits (`yyyyMMdd`) the date only and [sentTime]
 * is `null`; no other length is accepted. Both are wall-clock values of the province server,
 * without a zone, and `null` when the server sent no real value (`00000000`, `00010101`, any year
 * before 1900, other shapes, placeholders). [title] (`Titolo`, not shown by the legacy) and
 * [message] (`Messaggio`) are `null` for a missing value or the "Nessun valore" placeholder and
 * are otherwise the server's text, in the language of the request, unchanged.
 *
 * The text of a notification can mention the donor's health (a suspension, a merit): [toString]
 * is redacted.
 *
 * Unverified: A10 (`MobileNotifica` is only known from the legacy client), the format of
 * `DataOraInvioXCG` (both lengths are read).
 */
data class MobileNotification(
    val title: String?,
    val message: String?,
    val sentOn: LocalDate?,
    val sentTime: LocalTime?,
    val type: NotificationType,
) {
    override fun toString(): String = "MobileNotification(***)"
}

/** Operating system of the device, as `SetDeviceID` wants it (`DeviceType`). */
enum class DevicePlatform(internal val wire: Int) {
    IOS(1),
    ANDROID(2),
}

/**
 * What `SetDeviceID` registers: the push token of the device and a few facts about the app.
 * `Locale` is not here: it is the one of the client, as for [LoginApi]. [installationId]
 * (`UUID`) is the legacy's `device.uuid` (on Android `ANDROID_ID`): `null` when unknown.
 * [ignoresBatteryOptimization] is `null` when not determined (the new client does not ask for the
 * exclusion, so `null` is the expected value).
 *
 * Token and installation id identify the device: [toString] is redacted.
 *
 * Unverified: A10 (effect of `UUID`, type accepted for `IgnoreBatteryOptimization`).
 */
data class DeviceRegistration(
    val pushToken: String,
    val installationId: String?,
    val platform: DevicePlatform,
    val appVersion: String,
    val hasNotificationPermission: Boolean,
    val ignoresBatteryOptimization: Boolean?,
) {
    override fun toString(): String = "DeviceRegistration(***)"
}

/**
 * Reads one `MobileNotifica` object into a [MobileNotification].
 *
 * Tolerant by design: a missing, null, empty or placeholder field is `null` (`GENERIC` for the
 * type), never an exception; unknown keys are ignored. The only failure of the callers is a
 * `Result` or an item of the wrong shape, reported as `Malformed`.
 */
internal object NotificationParser {
    fun parse(o: JsonObject): MobileNotification {
        val moment = LegacyDates.parseMoment(o.valued("DataOraInvioXCG"))
        return MobileNotification(
            title = o.valued("Titolo"),
            message = o.valued("Messaggio"),
            sentOn = moment?.date,
            sentTime = moment?.time,
            type = NotificationType.fromCode(o.int("Tipo")),
        )
    }
}

/**
 * The donor's notifications and the registration of the device for push (`MobileNotificaWS`,
 * docs/api/10-v1-endpoints.md, sec. 8).
 *
 * [list] is `GetEntities` (dialect D, signed). [registerDevice] is `SetDeviceID` (dialect B,
 * unsigned): it sends the `saltedPassword` as is in the body, without `Timestamp`, and does not
 * calibrate the clock (docs/api/00-overview.md, sec. 4.7). Neither is retried on a transport
 * failure; a [TransportException] after the request left is ambiguous for the registration.
 *
 * Failures are the [ProtocolException] of [AvisClient.entity] (`Application` with the server's own
 * text, `Server`, `CredentialsRejected`), `Malformed` (fixed message, no cause, never quoting the
 * reply) for a reply of the wrong shape, plus [TransportException] and
 * [MalformedResponseException]. Requests and replies hold personal data and the `saltedPassword`:
 * this class does not log and no exception it throws carries a value from a request or a reply,
 * except the server's own `Error` text of an `Application` failure (see [ProtocolError]).
 *
 * Unverified: A10 (full reply of `SetDeviceID`, effect of `UUID`, type of
 * `IgnoreBatteryOptimization`, de-registration at logout: no endpoint is known), format of
 * `DataOraInvioXCG`.
 */
class NotificationsApi(private val client: AvisClient) {
    /**
     * `GetEntities`: up to [maxRows] notifications sent on or after [since], in the server's order
     * (`DataOraInvio DESC`). The legacy asks for the last [DEFAULT_LOOKBACK_DAYS] days: the caller
     * passes `since` (today minus those days; this class never reads the clock). The donor key goes
     * as `IDSezione`/`Numero`, and no `StartPage`/`StartRow` are sent. An empty, `null` or absent
     * `Result` is an empty list.
     *
     * @throws IllegalArgumentException if [maxRows] is not positive (nothing is sent).
     * @throws ProtocolException `Malformed` if `Result` is not an array of objects.
     */
    suspend fun list(credentials: Credentials, since: LocalDate, maxRows: Int = DEFAULT_MAX_ROWS): List<MobileNotification> {
        require(maxRows > 0) { "maxRows must be positive" }
        val argument = buildJsonObject {
            put("OrderByExpression", "DataOraInvio DESC")
            put("MaxRows", maxRows)
            putDonorKey(credentials.identity, "IDSezione", "Numero")
            put("DaData", LegacyDates.formatDate8(since))
        }
        return client.entity(credentials, "MobileNotifica", "GetEntities", argument)
            .resultObjects()
            .map(NotificationParser::parse)
    }

    /**
     * `SetDeviceID`: registers [device] for push notifications of the donor of [credentials]. A
     * write on the server: call it only after an explicit user action. `ok = false` is a
     * [ProtocolException] `Application` (the legacy never blocks on it: the caller may ignore it).
     *
     * @throws ProtocolException `Application` when the server refuses (its `Error` text, or none).
     */
    @ServerStateChange
    suspend fun registerDevice(credentials: Credentials, device: DeviceRegistration) {
        val args = buildJsonObject {
            put("IDSezione", credentials.identity.sectionId)
            put("Numero", credentials.identity.donorNumber)
            // The saltedPassword as is, not signed, and no Timestamp (docs/api/00-overview.md, 4.7).
            put("PIN", credentials.saltedPassword)
            put("IDDevice", device.pushToken)
            put("UUID", device.installationId)
            put("DeviceType", device.platform.wire)
            put("AppVersion", device.appVersion)
            put("HasNotificationsPermission", device.hasNotificationPermission)
            // The legacy plugin yields the text "true"/"false"; `null` when not determined.
            put("IgnoreBatteryOptimization", device.ignoresBatteryOptimization?.toString())
        }
        val reply = client.anonymous("MobileNotificaWS", "SetDeviceID", args)
        if (!reply.ok) throw ProtocolException(ProtocolError.Application(reply.error))
    }

    companion object {
        /** `MaxRows` the legacy sends. */
        const val DEFAULT_MAX_ROWS = 20

        /** Days the legacy looks back: the caller passes `since = today - DEFAULT_LOOKBACK_DAYS`. */
        const val DEFAULT_LOOKBACK_DAYS = 15
    }
}
