package dev.avisnet.next.protocol

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The donor's language as the server stores it (`LanguageWS`, docs/api/10-v1-endpoints.md,
 * sec. 9, dialect C, signed).
 *
 * [get] is `GetLanguageDonatore`, [set] is `SetLanguageDonatore`. Both send `IDSezioneDonatore` and
 * `NumeroDonatore` as **integers** (as the legacy `parseInt` does): they replace the string
 * defaults of the dialect C request in the same position, so each key appears once. A donor key
 * that is not numeric is sent as it is (see [idJson]) instead of failing.
 *
 * The language tag is the server's: `"it-IT"`, `"de-DE"`, `"it-LA"`... returned and sent
 * unchanged, never normalized or validated. [set] does not change the `Locale` of the requests:
 * that stays decided by the provider given to [AvisClient].
 *
 * Failures are the [ProtocolException] of [AvisClient.custom] (`Application` with the server's own
 * text, `Server`, `CredentialsRejected`, `Malformed` with a fixed message and no cause), plus
 * [TransportException] and [MalformedResponseException]. Requests hold the donor key and the
 * signed `PIN`: this class does not log and no exception it throws carries a value from a request
 * or a reply, except the server's own `Error` text of an `Application` failure (see
 * [ProtocolError]).
 *
 * Unverified: B3 (languages the server accepts), A9 (integers accepted for the donor key).
 */
class LanguageApi(private val client: AvisClient) {
    /**
     * `GetLanguageDonatore`: the language saved for the donor, or `null` if the server sent none
     * (absent, null, blank or the "Nessun valore" placeholder).
     *
     * Every failure propagates unchanged. By contract (sec. 9.1) they are **not blocking**: on a
     * server that was not updated the method may be missing (HTTP 500), and the caller then falls
     * back to the device locale or `it-IT`. This class does not catch: that would also swallow
     * the cancellation of the coroutine.
     */
    suspend fun get(credentials: Credentials): String? {
        val reply = client.custom(credentials, SERVICE, "GetLanguageDonatore", donorArgs(credentials))
        return reply.valued("Language")
    }

    /**
     * `SetLanguageDonatore`: saves [language] for the donor. A write on the server: call it only
     * after an explicit user action (the legacy then repeats the localized handshake). Returns when
     * all three levels of the reply are ok. A [TransportException] after the request left is
     * ambiguous and is not retried.
     *
     * @throws IllegalArgumentException if [language] is blank (nothing is sent). No other check:
     * the tags the server accepts are not known (B3) and `it-LA` is on stand-by.
     * @throws ProtocolException `Application` when the server refuses (its `Error` text, or none).
     */
    @ServerStateChange
    suspend fun set(credentials: Credentials, language: String) {
        require(language.isNotBlank()) { "language must not be blank" }
        val args = buildJsonObject {
            putDonorKey(credentials.identity)
            put("Language", language)
        }
        client.custom(credentials, SERVICE, "SetLanguageDonatore", args)
    }

    private fun donorArgs(credentials: Credentials) = buildJsonObject { putDonorKey(credentials.identity) }

    private companion object {
        const val SERVICE = "LanguageWS"
    }
}
