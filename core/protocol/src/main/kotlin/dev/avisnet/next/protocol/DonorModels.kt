package dev.avisnet.next.protocol

import java.time.DayOfWeek
import java.time.LocalDate

// Typed models of the `Donatore` entity (docs/api/10-v1-endpoints.md, sec. 4.1). They are "wire"
// models: no dependency, no `JsonElement`, text exactly as the server wrote it (only trimmed, no
// recasing). Everything here is personal or health data, so every class overrides `toString()`
// with a fixed marker: never the `toString()` of a plain data class.
//
// Text is `null` when the server sent no value (absent, `null`, `""` or "Nessun valore"); dates are
// `null` when they are not a real `yyyyMMdd` date (`00000000`, pre-1900, other shapes). Dates are
// wall-clock values of the province server, without a time zone.

/** Sex as written by the server; anything that is not `F` or `M` is [UNKNOWN]. The protocol does not invent the datum. */
enum class Sex { MALE, FEMALE, UNKNOWN }

/** How the donor wants to be called to donate (`TipoConvocazione`, `"0".."5"`). */
enum class ConvocationType(val code: Int) {
    PHONE_BOOK(0),
    EMAIL(1),
    LETTER(2),
    LABELS(3),
    SMS(4),
    MOBILE(5),
}

/**
 * A municipality written by the server as `"Descrizione (PR)"`: [name] is the description and
 * [provinceCode] the text between the last parentheses; text in another shape is kept whole in
 * [name] with a `null` [provinceCode]. [toString] is redacted: places of birth and residence are personal data.
 */
data class Municipality(val name: String, val provinceCode: String?) {
    override fun toString(): String = "Municipality(***)"
}

/**
 * The membership card (tesserino). [cardSectionId] is the section that issued it; [sectionName] is
 * its description, which the server joins into the donor and may leave out (then the caller may
 * ask [DonorApi.fetchSectionName]). [toString] is redacted.
 */
data class MembershipCard(
    val cardSectionId: Int?,
    val cardSectionCode: String?,
    val cardNumber: String?,
    val status: String?,
    val sectionName: String?,
    val subsection: String?,
    val healthAuthorityCardNumber: String?,
    val alternativeCode: String?,
) {
    /**
     * The number as the card shows it: `"<code>/<number>"`, only the number when the code is
     * missing, `null` when the number is missing (the legacy client would show `"undefined/..."`).
     */
    val displayNumber: String?
        get() {
            val number = cardNumber ?: return null
            return if (cardSectionCode != null) "$cardSectionCode/$number" else number
        }

    override fun toString(): String = "MembershipCard(***)"
}

/** Identity data. [toString] is redacted. */
data class PersonalDetails(
    val firstName: String?,
    val lastName: String?,
    val sex: Sex,
    val birthDate: LocalDate?,
    val birthPlace: Municipality?,
    val nationality: String?,
    val fiscalCode: String?,
) {
    /**
     * The text for a Code 39 barcode of the fiscal code: `"*" + fiscalCode in upper case + "*"`, or
     * `null` when there is no code or it holds a character Code 39 cannot encode (`A-Z`, `0-9`,
     * space and `-.$/+%`). Only ASCII letters count, so `ß` or a dotless `ı` (which upper-case to
     * `SS` and `I`) do not slip through. The upper-casing does not depend on the locale.
     */
    val barcodeText: String?
        get() {
            val code = fiscalCode?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val encoded = StringBuilder(code.length + 2).append('*')
            for (c in code) {
                encoded.append(
                    when (c) {
                        in 'a'..'z' -> c - ('a' - 'A')
                        in 'A'..'Z', in '0'..'9' -> c
                        in CODE39_SYMBOLS -> c
                        else -> return null
                    },
                )
            }
            return encoded.append('*').toString()
        }

    override fun toString(): String = "PersonalDetails(***)"

    private companion object {
        const val CODE39_SYMBOLS = " -.\$/+%"
    }
}

/** A postal address (residence or domicile). [toString] is redacted. */
data class PostalAddress(
    val streetTypeId: String?,
    val street: String?,
    val number: String?,
    val postalCode: String?,
    val hamlet: String?,
    val municipality: Municipality?,
) {
    override fun toString(): String = "PostalAddress(***)"
}

/** Phone numbers and e-mail. [toString] is redacted. */
data class DonorContacts(
    val homePhone: String?,
    val mobilePhone: String?,
    val workPhone: String?,
    val email: String?,
) {
    override fun toString(): String = "DonorContacts(***)"
}

/** Occupation and related details; [employerMunicipality] is raw text (it has no documented format). [toString] is redacted. */
data class WorkDetails(
    val occupation: String?,
    val education: String?,
    val employer: String?,
    val employerMunicipality: String?,
    val familyDoctor: String?,
) {
    override fun toString(): String = "WorkDetails(***)"
}

/** The identity document on file. [toString] is redacted. */
data class IdentityDocument(
    val type: String?,
    val number: String?,
    val issuedBy: String?,
    val expiresOn: LocalDate?,
) {
    override fun toString(): String = "IdentityDocument(***)"
}

/** Roles of the donor in the association; a flag that is missing or unreadable is `false`. [toString] is redacted. */
data class DonorRoles(val isVolunteer: Boolean, val isCouncillor: Boolean) {
    override fun toString(): String = "DonorRoles(***)"
}

/** Blood group and related typing. Health data: [toString] is redacted. */
data class BloodProfile(
    val group: String?,
    val subgroup: String?,
    val rhFactor: String?,
    val phenotype: String?,
    val kell: String?,
    val otherRareAntigens: String?,
    val plasmaFractionation: String?,
) {
    override fun toString(): String = "BloodProfile(***)"
}

/**
 * Donation summary. [totalDonations] is `null` when the server did not send a count or sent a
 * negative one (a donor without donations has `0` or no value: do not tell them apart). Health data:
 * [toString] is redacted.
 */
data class DonationSummary(
    val totalDonations: Int?,
    val lastDonationOn: LocalDate?,
    val lastDonationType: String?,
    val lastEcgOn: LocalDate?,
    val lastLabExamOn: LocalDate?,
) {
    override fun toString(): String = "DonationSummary(***)"
}

/** Privacy and communication choices; a flag that is missing or unreadable is `false`. [toString] is redacted. */
data class PersonalChoices(
    val sendReport: Boolean,
    val newsletterPrivacy: Boolean,
    val meritsPrivacy: Boolean,
    val personalDataPrivacy: Boolean,
    val newsletterMode: String?,
    val waivesMerits: Boolean,
    val waivesReimbursement: Boolean,
) {
    override fun toString(): String = "PersonalChoices(***)"
}

/**
 * When and how the donor can be called. [days] are the weekdays flagged available.
 * [preferredCollectionPoint] and [collectionPoint] are both exposed, with no fallback from one to
 * the other: the legacy client reads `DescrizionePuntoPrelievo` for both rows (probably a bug).
 * [toString] is redacted.
 *
 * Unverified: C-contratto 4.1 (last point of the section, docs/api/10-v1-endpoints.md).
 */
data class DonorAvailability(
    val days: Set<DayOfWeek>,
    val convocationType: ConvocationType?,
    val convocationDescription: String?,
    val preferredCollectionPoint: String?,
    val collectionPoint: String?,
    val organizedGroup: String?,
) {
    override fun toString(): String = "DonorAvailability(***)"
}

/**
 * The `Donatore` entity as read by [DonorApi.fetchProfile]: the tesserino and the "dati utente"
 * screens use the same record. [key] is `null` unless both `IDSezione` and `Numero` are numbers.
 * [toString] is redacted.
 */
data class DonorProfile(
    val key: RecordKey?,
    val card: MembershipCard,
    val person: PersonalDetails,
    val residence: PostalAddress,
    val domicile: PostalAddress,
    val contacts: DonorContacts,
    val work: WorkDetails,
    val document: IdentityDocument,
    val roles: DonorRoles,
    val blood: BloodProfile,
    val summary: DonationSummary,
    val choices: PersonalChoices,
    val availability: DonorAvailability,
) {
    override fun toString(): String = "DonorProfile(***)"
}
