package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Where the PIN is sent and how the donor is identified at login. [toString] is redacted
 * because both values are personal data.
 */
sealed interface Contact {
    /** A mobile phone number, sent to the server as `Cellulare`. */
    data class Phone(val number: String) : Contact {
        override fun toString(): String = "Contact.Phone(***)"
    }

    /** An e-mail address, sent to the server as `Mail`. */
    data class Email(val address: String) : Contact {
        override fun toString(): String = "Contact.Email(***)"
    }
}

/** Name and birth date typed by the user. [toString] is redacted: all three are personal data. */
data class PersonalData(val firstName: String, val lastName: String, val birthDate: LocalDate) {
    override fun toString(): String = "PersonalData(***)"
}

/**
 * Outcome of a successful login: the stored [credentials] plus, for `AvisNetMobileShortLogin`
 * only, the profile the server knows (`null` when absent or not valid). [toString] is redacted:
 * the saltedPassword and the profile are secrets / personal data.
 */
class LoginResult(
    val credentials: Credentials,
    val firstName: String?,
    val lastName: String?,
    val birthDate: LocalDate?,
) {
    override fun toString(): String = "LoginResult(***)"
}

/**
 * PIN request and login against `LoginWS.asmx` (dialect B, docs/api/10-v1-endpoints.md sec. 3).
 * All calls are unsigned and do not calibrate the clock: the PIN travels in clear text with
 * `Timestamp = "00000000"` and the server answers with the saltedPassword to store.
 *
 * Failures are [ProtocolException] (`Application` for `OperationOK = false`, `Malformed` for a
 * login reply without the expected `Warning` fields), [MalformedResponseException] and
 * [TransportException]. Replies and requests hold secrets and personal data, so no exception
 * thrown here carries the PIN, the `Warning`, a body excerpt or a personal value: messages are
 * fixed strings or the server's own `Error` text. This class does not log.
 */
class LoginApi(private val client: AvisClient) {
    /**
     * `CreaUtente`: asks the server to send a PIN to [contact] (SMS or e-mail), also for donors
     * that already exist. The `Warning` of a successful reply (`"IDSezione|Numero"`) is ignored.
     *
     * @throws ProtocolException `Application` when the server refuses; its text is `Error`, or
     * `Warning` when `Error` is blank (on a refused request the legacy client shows it as an alert).
     */
    suspend fun requestPin(person: PersonalData, contact: Contact) {
        val reply = send("CreaUtente") {
            put("Nome", person.firstName)
            put("Cognome", person.lastName)
            put("DataNascita", LegacyDates.formatDate8(person.birthDate))
            // The server wants "" (not null) for the contact that is not used.
            putContact(contact, unused = JsonPrimitive(""))
        }
        if (!reply.ok) throw applicationError(reply.error, reply.warning)
    }

    /**
     * `AvisNetMobileShortLogin`: logs in with [contact] and the [pin] received. The result carries
     * the profile (`firstName`, `lastName`, `birthDate`) when the server returns it.
     */
    suspend fun shortLogin(contact: Contact, pin: String): LoginResult {
        val reply = send("AvisNetMobileShortLogin") {
            putContact(contact, unused = JsonNull)
            putLoginSecrets(pin)
        }
        return parseLogin(reply, withProfile = true)
    }

    /**
     * `AvisNetMobileLogin`: logs in with [person], [contact] and the [pin] received. The result
     * has no profile: the caller already has it.
     */
    suspend fun login(person: PersonalData, contact: Contact, pin: String): LoginResult {
        val reply = send("AvisNetMobileLogin") {
            put("Nome", person.firstName)
            put("Cognome", person.lastName)
            putContact(contact, unused = JsonNull)
            put("DataNascita", LegacyDates.formatDate8(person.birthDate))
            putLoginSecrets(pin)
        }
        return parseLogin(reply, withProfile = false)
    }

    private suspend fun send(method: String, build: JsonObjectBuilder.() -> Unit): SimpleReply =
        client.anonymous(SERVICE, method, buildJsonObject(build))

    private fun JsonObjectBuilder.putContact(contact: Contact, unused: JsonElement) {
        when (contact) {
            is Contact.Phone -> {
                put("Cellulare", contact.number)
                put("Mail", unused)
            }
            is Contact.Email -> {
                put("Cellulare", unused)
                put("Mail", contact.address)
            }
        }
    }

    private fun JsonObjectBuilder.putLoginSecrets(pin: String) {
        put("ReturnSalted", true)
        put("ParamSalted", false)
        put("PIN", pin)
        put("Timestamp", UNSIGNED_TIMESTAMP)
    }

    /**
     * Reads `Warning` = `IDSezione|Numero|saltedPassword` plus, when [withProfile],
     * `|nome|cognome|dataNascita`. Profile fields that are absent or blank are `null`. Never echoes
     * the `Warning` in an exception.
     */
    private fun parseLogin(reply: SimpleReply, withProfile: Boolean): LoginResult {
        if (!reply.ok) throw applicationError(reply.error)
        val fields = reply.warning?.split('|').orEmpty()
        if (fields.size < REQUIRED_FIELDS || fields.take(REQUIRED_FIELDS).any { it.isBlank() }) {
            throw ProtocolException(ProtocolError.Malformed("Malformed reply: login data is incomplete"))
        }
        val credentials = Credentials(DonorIdentity(sectionId = fields[0], donorNumber = fields[1]), fields[2])
        if (!withProfile) return LoginResult(credentials, null, null, null)
        fun field(index: Int): String? = fields.getOrNull(index)?.takeIf { it.isNotBlank() }
        return LoginResult(
            credentials = credentials,
            firstName = field(3),
            lastName = field(4),
            birthDate = field(5)?.let(LegacyDates::parseDate8),
        )
    }

    /** The first non-blank of [texts] is the message; none is fine (fixed fallback in the exception). */
    private fun applicationError(vararg texts: String?) =
        ProtocolException(ProtocolError.Application(texts.firstOrNull { !it.isNullOrBlank() }))

    private companion object {
        const val SERVICE = "LoginWS"
        const val UNSIGNED_TIMESTAMP = "00000000"
        const val REQUIRED_FIELDS = 3
    }
}
