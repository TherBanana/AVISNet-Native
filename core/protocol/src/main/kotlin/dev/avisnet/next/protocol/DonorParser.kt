package dev.avisnet.next.protocol

import java.time.DayOfWeek
import kotlinx.serialization.json.JsonObject

/**
 * Reads one `Donatore` object (docs/api/10-v1-endpoints.md, sec. 4.1) into a [DonorProfile].
 *
 * Tolerant by design: a missing, null, empty or placeholder field is `null` (or `false` for a
 * flag, `Sex.UNKNOWN`, no days), never an exception; unknown keys are ignored. The only failure of
 * the callers is a `Result` that is not an object, which they report as `Malformed`.
 *
 * Unverified: C4 (null vs `""` vs placeholder per field: all three are read as "no value"),
 * C6 (whether `Sezione` is always present).
 */
internal object DonorParser {
    private val WEEKDAY_KEYS = listOf(
        "DisponibileLunedi" to DayOfWeek.MONDAY,
        "DisponibileMartedi" to DayOfWeek.TUESDAY,
        "DisponibileMercoledi" to DayOfWeek.WEDNESDAY,
        "DisponibileGiovedi" to DayOfWeek.THURSDAY,
        "DisponibileVenerdi" to DayOfWeek.FRIDAY,
        "DisponibileSabato" to DayOfWeek.SATURDAY,
        "DisponibileDomenica" to DayOfWeek.SUNDAY,
    )

    fun parse(o: JsonObject): DonorProfile = DonorProfile(
        key = o.recordKey("IDSezione", "Numero"),
        card = card(o),
        person = person(o),
        residence = address(
            o,
            streetTypeKey = "IDTipoIndirizzoResidenza",
            streetKey = "ViaResidenza",
            numberKey = "NumeroResidenza",
            postalCodeKey = "CAPResidenza",
            hamletKey = "FrazioneResidenza",
            municipalityKey = "ComuneResidenza",
        ),
        // The hamlet of the domicile is the bare `Frazione`.
        domicile = address(
            o,
            streetTypeKey = "IDTipoIndirizzoDomicilio",
            streetKey = "ViaDomicilio",
            numberKey = "NumeroDomicilio",
            postalCodeKey = "CAPDomicilio",
            hamletKey = "Frazione",
            municipalityKey = "ComuneDomicilio",
        ),
        contacts = DonorContacts(
            homePhone = o.valued("TelefonoCasa"),
            mobilePhone = o.valued("TelefonoPortatile"),
            workPhone = o.valued("TelefonoLavoro"),
            email = o.valued("Email"),
        ),
        work = WorkDetails(
            occupation = o.valued("Occupazione"),
            education = o.valued("TitoloStudio"),
            employer = o.valued("AziendaLavoro"),
            employerMunicipality = o.valued("ComuneAziendaLavoro"),
            familyDoctor = o.valued("MedicoDiBase"),
        ),
        document = IdentityDocument(
            type = o.valued("DocumentoTipologia"),
            number = o.valued("DocumentoNumero"),
            issuedBy = o.valued("DocumentoRilasciatoDa"),
            expiresOn = LegacyDates.parseDate8(o.valued("DocumentoDataScadenzaXCG")),
        ),
        roles = DonorRoles(
            isVolunteer = o.bool("Collaboratore") ?: false,
            isCouncillor = o.bool("Consigliere") ?: false,
        ),
        blood = BloodProfile(
            group = o.valued("GruppoSanguigno"),
            subgroup = o.valued("SottogruppoSanguigno"),
            rhFactor = o.valued("FattoreRH"),
            phenotype = o.valued("Fenotipo"),
            kell = o.valued("Kell"),
            otherRareAntigens = o.valued("AltriAntigeniRari"),
            plasmaFractionation = o.valued("DescrizionePlasmaAlFrazionamento"),
        ),
        summary = DonationSummary(
            // A count is never negative: a negative value is garbage, not "zero donations".
            totalDonations = o.int("TotaleDonazioni")?.takeIf { it >= 0 },
            lastDonationOn = LegacyDates.parseDate8(o.valued("DataUltimaDonazioneXCG")),
            lastDonationType = o.valued("TipoUltimaDonazione"),
            lastEcgOn = LegacyDates.parseDate8(o.valued("DataUltimoECGXCG")),
            lastLabExamOn = LegacyDates.parseDate8(o.valued("DataUltimoEsameLaboratorioXCG")),
        ),
        choices = PersonalChoices(
            sendReport = o.bool("InvioReferto") ?: false,
            newsletterPrivacy = o.bool("PrivacyGiornalino") ?: false,
            meritsPrivacy = o.bool("PrivacyBenemerenze") ?: false,
            personalDataPrivacy = o.bool("PrivacyDatiSensibili") ?: false,
            newsletterMode = o.valued("ModalitaInvioGiornalino"),
            waivesMerits = o.bool("RinuncioAlleBenemerenze") ?: false,
            waivesReimbursement = o.bool("RinuncioRimborso") ?: false,
        ),
        availability = DonorAvailability(
            days = WEEKDAY_KEYS.filter { (key, _) -> o.bool(key) == true }.mapTo(LinkedHashSet()) { it.second },
            convocationType = convocationType(o.valued("TipoConvocazione")),
            convocationDescription = o.valued("DescrizioneTipoConvocazione"),
            preferredCollectionPoint = o.valued("DescrizionePuntoPrelievoPreferito"),
            collectionPoint = o.valued("DescrizionePuntoPrelievo"),
            organizedGroup = o.valued("DescrizioneGruppoOrganizzato"),
        ),
    )

    /**
     * Splits `"Descrizione (PR)"` at the last `(` when the text ends with `)` and both the
     * description and the province code are not empty (the code holds no parentheses). Anything
     * else is kept whole, without province. `null` for a missing value or a placeholder.
     */
    fun municipality(text: String?): Municipality? {
        val whole = text?.trim()?.takeIf { isValued(it) } ?: return null
        if (!whole.endsWith(')')) return Municipality(whole, null)
        val open = whole.lastIndexOf('(')
        if (open < 0) return Municipality(whole, null)
        val name = whole.substring(0, open).trim()
        val province = whole.substring(open + 1, whole.length - 1).trim()
        if (name.isEmpty() || province.isEmpty() || ')' in province) return Municipality(whole, null)
        return Municipality(name, province)
    }

    private fun card(o: JsonObject) = MembershipCard(
        cardSectionId = o.int("IDSezioneTessera"),
        cardSectionCode = o.valued("CodiceSezioneTessera"),
        cardNumber = o.valued("NumeroTessera"),
        status = o.valued("StatoAssociativo"),
        sectionName = o.valued("Sezione"),
        subsection = o.valued("SottoSezione"),
        healthAuthorityCardNumber = o.valued("NumeroTesseraASL"),
        alternativeCode = o.valued("CodiceAlternativo"),
    )

    private fun person(o: JsonObject) = PersonalDetails(
        firstName = o.valued("Nome"),
        lastName = o.valued("Cognome"),
        sex = sex(o.valued("Sesso")),
        birthDate = LegacyDates.parseDate8(o.valued("DataNascitaXCG")),
        birthPlace = municipality(o.valued("ComuneNascita")),
        nationality = o.valued("Nazionalita"),
        fiscalCode = o.valued("CodiceFiscale"),
    )

    /** The key names differ between residence and domicile, the shape does not. */
    private fun address(
        o: JsonObject,
        streetTypeKey: String,
        streetKey: String,
        numberKey: String,
        postalCodeKey: String,
        hamletKey: String,
        municipalityKey: String,
    ) = PostalAddress(
        streetTypeId = o.valued(streetTypeKey),
        street = o.valued(streetKey),
        number = o.valued(numberKey),
        postalCode = o.valued(postalCodeKey),
        hamlet = o.valued(hamletKey),
        municipality = municipality(o.valued(municipalityKey)),
    )

    /** `F` is female, `M` male (any case); the legacy's "not F is male" is a UI choice, not data. */
    private fun sex(text: String?): Sex = when (text?.uppercase()) {
        "F" -> Sex.FEMALE
        "M" -> Sex.MALE
        else -> Sex.UNKNOWN
    }

    /** Only the texts `"0".."5"`; the value in the legacy is a string. */
    private fun convocationType(text: String?): ConvocationType? =
        ConvocationType.entries.firstOrNull { it.code.toString() == text }
}
