package dev.avisnet.next.protocol

import java.lang.reflect.Modifier
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class DonorApiTest {
    // ---- fixtures: synthetic data only ----

    private fun text(value: String): JsonPrimitive = JsonPrimitive(value)

    /** A donor with every key the contract lists (docs/api/10-v1-endpoints.md, 4.1), synthetic values. */
    private val fullDonor: JsonObject = JsonObject(
        linkedMapOf<String, JsonElement>(
            "IDSezione" to JsonPrimitive(12),
            "Numero" to JsonPrimitive(3456),
            "IDSezioneTessera" to JsonPrimitive(12),
            "CodiceSezioneTessera" to text("AB"),
            "NumeroTessera" to text("000123"),
            "StatoAssociativo" to text("Socio donatore"),
            "Sezione" to text("Sezione di Prova"),
            "SottoSezione" to text("Gruppo Alfa"),
            "NumeroTesseraASL" to text("ASL-0042"),
            "CodiceAlternativo" to text("ALT-77"),
            "Nome" to text("Mario"),
            "Cognome" to text("Rossi"),
            "Sesso" to text("M"),
            "DataNascitaXCG" to text("19800131"),
            "ComuneNascita" to text("Roma (RM)"),
            "Nazionalita" to text("Italiana"),
            "CodiceFiscale" to text("RSSMRA80A31H501Z"),
            "IDTipoIndirizzoResidenza" to text("1"),
            "ViaResidenza" to text("Via Verdi"),
            "NumeroResidenza" to text("10/A"),
            "CAPResidenza" to text("20100"),
            "FrazioneResidenza" to text("Borgo Nuovo"),
            "ComuneResidenza" to text("Milano (MI)"),
            "IDTipoIndirizzoDomicilio" to text("2"),
            "ViaDomicilio" to text("Piazza Bianchi"),
            "NumeroDomicilio" to text("5"),
            "CAPDomicilio" to text("37100"),
            "Frazione" to text("Case Sparse"),
            "ComuneDomicilio" to text("Verona (VR)"),
            "TelefonoCasa" to text("0456789012"),
            "TelefonoPortatile" to text("3331234567"),
            "TelefonoLavoro" to text("0451234567"),
            "Email" to text("m@x.it"),
            "Occupazione" to text("Impiegato"),
            "TitoloStudio" to text("Diploma"),
            "AziendaLavoro" to text("Azienda Esempio Srl"),
            "ComuneAziendaLavoro" to text("Padova"),
            "MedicoDiBase" to text("Dott. Neri"),
            "DocumentoTipologia" to text("Carta d'identita"),
            "DocumentoNumero" to text("AX0000000"),
            "DocumentoRilasciatoDa" to text("Comune di Prova"),
            "DocumentoDataScadenzaXCG" to text("20310228"),
            "Collaboratore" to JsonPrimitive(true),
            "Consigliere" to JsonPrimitive(false),
            "GruppoSanguigno" to text("A"),
            "SottogruppoSanguigno" to text("A1"),
            "FattoreRH" to text("Positivo"),
            "Fenotipo" to text("CcDee"),
            "Kell" to text("Negativo"),
            "AltriAntigeniRari" to text("Antigene Esempio"),
            "DescrizionePlasmaAlFrazionamento" to text("Plasma Esempio"),
            "TotaleDonazioni" to JsonPrimitive(25),
            "DataUltimaDonazioneXCG" to text("20261105"),
            "TipoUltimaDonazione" to text("Sangue intero"),
            "DataUltimoECGXCG" to text("20260301"),
            "DataUltimoEsameLaboratorioXCG" to text("20260915"),
            "InvioReferto" to JsonPrimitive(true),
            "PrivacyGiornalino" to JsonPrimitive(true),
            "PrivacyBenemerenze" to JsonPrimitive(false),
            "PrivacyDatiSensibili" to JsonPrimitive(true),
            "ModalitaInvioGiornalino" to text("Posta"),
            "RinuncioAlleBenemerenze" to JsonPrimitive(false),
            "RinuncioRimborso" to JsonPrimitive(true),
            "DisponibileLunedi" to JsonPrimitive(true),
            "DisponibileMartedi" to JsonPrimitive(false),
            "DisponibileMercoledi" to JsonPrimitive(true),
            "DisponibileGiovedi" to JsonPrimitive(false),
            "DisponibileVenerdi" to JsonPrimitive(true),
            "DisponibileSabato" to JsonPrimitive(false),
            "DisponibileDomenica" to JsonPrimitive(true),
            "TipoConvocazione" to text("5"),
            "DescrizioneTipoConvocazione" to text("Mobile"),
            "DescrizionePuntoPrelievoPreferito" to text("Punto Preferito Esempio"),
            "DescrizionePuntoPrelievo" to text("Punto Prelievo Esempio"),
            "DescrizioneGruppoOrganizzato" to text("Gruppo Esempio"),
        ),
    )

    private fun donor(vararg changes: Pair<String, JsonElement>): JsonObject = JsonObject(fullDonor + changes)

    private fun donorWithout(vararg keys: String): JsonObject = JsonObject(fullDonor - keys.toSet())

    /** Every key of the full donor set to [value]. */
    private fun donorOf(value: JsonElement): JsonObject = JsonObject(fullDonor.mapValues { value })

    private fun parse(donor: JsonObject): DonorProfile = DonorParser.parse(donor)

    private fun resultOf(vararg donors: JsonObject): String = JsonArray(donors.toList()).toString()

    /** Fetches [donor] through the API, to exercise the wire path. */
    private suspend fun fetched(donor: JsonObject): DonorProfile {
        val env = ApiTestEnv()
        env.enqueueEntity("Donatore", "GetEntities", resultOf(donor))
        return assertNotNull(DonorApi(env.client).fetchProfile(env.credentials))
    }

    private fun assertMalformed(error: Throwable) {
        val e = assertIs<ProtocolException>(error)
        assertIs<ProtocolError.Malformed>(e.error)
        assertNull(e.cause)
        assertTrue(e.message.orEmpty().startsWith("Malformed reply:"), "unexpected message: ${e.message}")
    }

    private fun card(code: String?, number: String?) = MembershipCard(
        cardSectionId = null,
        cardSectionCode = code,
        cardNumber = number,
        status = null,
        sectionName = null,
        subsection = null,
        healthAuthorityCardNumber = null,
        alternativeCode = null,
    )

    private fun person(fiscalCode: String?) = PersonalDetails(
        firstName = null,
        lastName = null,
        sex = Sex.UNKNOWN,
        birthDate = null,
        birthPlace = null,
        nationality = null,
        fiscalCode = fiscalCode,
    )

    /** The profile of a donor whose every field is a placeholder or absent. */
    private val emptyProfile = DonorProfile(
        key = null,
        card = card(null, null),
        person = person(null),
        residence = PostalAddress(null, null, null, null, null, null),
        domicile = PostalAddress(null, null, null, null, null, null),
        contacts = DonorContacts(null, null, null, null),
        work = WorkDetails(null, null, null, null, null),
        document = IdentityDocument(null, null, null, null),
        roles = DonorRoles(isVolunteer = false, isCouncillor = false),
        blood = BloodProfile(null, null, null, null, null, null, null),
        summary = DonationSummary(null, null, null, null, null),
        choices = PersonalChoices(
            sendReport = false,
            newsletterPrivacy = false,
            meritsPrivacy = false,
            personalDataPrivacy = false,
            newsletterMode = null,
            waivesMerits = false,
            waivesReimbursement = false,
        ),
        availability = DonorAvailability(
            days = emptySet(),
            convocationType = null,
            convocationDescription = null,
            preferredCollectionPoint = null,
            collectionPoint = null,
            organizedGroup = null,
        ),
    )

    // ---- request ----

    @Test
    fun fetchProfile_sends_the_documented_argument() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Donatore", "GetEntities", "[]")
        env.enqueueEntity("Donatore", "GetEntities", "[]")
        val api = DonorApi(env.client)

        api.fetchProfile(env.credentials)
        api.fetchProfile(env.credentials, includeCancelledDonations = true)

        assertEquals(
            "https://example.test/avis/Server/WebServices/DonatoreWS.asmx/GetEntities",
            env.http.calls.first().url,
        )
        val expected = """
            {"MaxRows":1,"OrderByExpression":"IDSezione ASC","StartPage":0,"StartRow":null,
             "DonatoreKey":{"IDSezione":12,"Numero":3456},"ConsideraDonazioniAnnullate":false}
        """.trimIndent()
        val first = env.sentEntity("Donatore", "GetEntities", 0)
        assertEquals(Json.parseToJsonElement(expected), first["Argument"])
        assertEquals(JsonNull, first.getValue("Argument").jsonObject["StartRow"])
        assertEquals(JsonPrimitive("it-IT"), first["Locale"])

        val second = env.sentEntity("Donatore", "GetEntities", 1)
        assertEquals(
            Json.parseToJsonElement(expected.replace("\"ConsideraDonazioniAnnullate\":false", "\"ConsideraDonazioniAnnullate\":true")),
            second["Argument"],
        )
        // The key parts are JSON numbers, not strings.
        val key = first.getValue("Argument").jsonObject.getValue("DonatoreKey").jsonObject
        assertFalse((key.getValue("IDSezione") as JsonPrimitive).isString)
        assertFalse((key.getValue("Numero") as JsonPrimitive).isString)
    }

    @Test
    fun fetchProfile_uses_only_the_first_result() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Donatore", "GetEntities", resultOf(donor("Nome" to text("Primo")), donor("Nome" to text("Secondo"))))

        val profile = assertNotNull(DonorApi(env.client).fetchProfile(env.credentials))

        assertEquals("Primo", profile.person.firstName)
        assertEquals(1, env.http.calls.size)
    }

    @Test
    fun application_error_is_thrown_as_ProtocolException() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntityError("Donatore", "GetEntities", "Errore di prova")

        val e = assertFailsWith<ProtocolException> { DonorApi(env.client).fetchProfile(env.credentials) }

        assertEquals(ProtocolError.Application("Errore di prova"), e.error)
        assertEquals("Errore di prova", e.message)
    }

    // ---- parsing ----

    @Test
    fun parses_card_summary_and_blood_of_a_full_donor() = runTest {
        val profile = fetched(fullDonor)

        assertEquals(RecordKey(12, 3456), profile.key)
        assertEquals(
            MembershipCard(
                cardSectionId = 12,
                cardSectionCode = "AB",
                cardNumber = "000123",
                status = "Socio donatore",
                sectionName = "Sezione di Prova",
                subsection = "Gruppo Alfa",
                healthAuthorityCardNumber = "ASL-0042",
                alternativeCode = "ALT-77",
            ),
            profile.card,
        )
        assertEquals(
            DonationSummary(
                totalDonations = 25,
                lastDonationOn = LocalDate.of(2026, 11, 5),
                lastDonationType = "Sangue intero",
                lastEcgOn = LocalDate.of(2026, 3, 1),
                lastLabExamOn = LocalDate.of(2026, 9, 15),
            ),
            profile.summary,
        )
        assertEquals(
            BloodProfile(
                group = "A",
                subgroup = "A1",
                rhFactor = "Positivo",
                phenotype = "CcDee",
                kell = "Negativo",
                otherRareAntigens = "Antigene Esempio",
                plasmaFractionation = "Plasma Esempio",
            ),
            profile.blood,
        )
    }

    @Test
    fun parses_person_address_contacts_work_and_document() = runTest {
        val profile = fetched(fullDonor)

        assertEquals(
            PersonalDetails(
                firstName = "Mario",
                lastName = "Rossi",
                sex = Sex.MALE,
                birthDate = LocalDate.of(1980, 1, 31),
                birthPlace = Municipality("Roma", "RM"),
                nationality = "Italiana",
                fiscalCode = "RSSMRA80A31H501Z",
            ),
            profile.person,
        )
        assertEquals(
            PostalAddress(
                streetTypeId = "1",
                street = "Via Verdi",
                number = "10/A",
                postalCode = "20100",
                hamlet = "Borgo Nuovo",
                municipality = Municipality("Milano", "MI"),
            ),
            profile.residence,
        )
        assertEquals(
            PostalAddress(
                streetTypeId = "2",
                street = "Piazza Bianchi",
                number = "5",
                postalCode = "37100",
                hamlet = "Case Sparse",
                municipality = Municipality("Verona", "VR"),
            ),
            profile.domicile,
        )
        assertEquals(DonorContacts("0456789012", "3331234567", "0451234567", "m@x.it"), profile.contacts)
        assertEquals(
            WorkDetails(
                occupation = "Impiegato",
                education = "Diploma",
                employer = "Azienda Esempio Srl",
                employerMunicipality = "Padova",
                familyDoctor = "Dott. Neri",
            ),
            profile.work,
        )
        assertEquals(
            IdentityDocument(
                type = "Carta d'identita",
                number = "AX0000000",
                issuedBy = "Comune di Prova",
                expiresOn = LocalDate.of(2031, 2, 28),
            ),
            profile.document,
        )
    }

    @Test
    fun parses_choices_roles_and_availability() = runTest {
        val profile = fetched(fullDonor)

        assertEquals(DonorRoles(isVolunteer = true, isCouncillor = false), profile.roles)
        assertEquals(
            PersonalChoices(
                sendReport = true,
                newsletterPrivacy = true,
                meritsPrivacy = false,
                personalDataPrivacy = true,
                newsletterMode = "Posta",
                waivesMerits = false,
                waivesReimbursement = true,
            ),
            profile.choices,
        )
        assertEquals(
            DonorAvailability(
                days = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY, DayOfWeek.SUNDAY),
                convocationType = ConvocationType.MOBILE,
                convocationDescription = "Mobile",
                preferredCollectionPoint = "Punto Preferito Esempio",
                collectionPoint = "Punto Prelievo Esempio",
                organizedGroup = "Gruppo Esempio",
            ),
            profile.availability,
        )

        // Every weekday maps to its own key; "9" and "" are not a convocation type.
        val allDays = parse(
            donor(
                "DisponibileMartedi" to JsonPrimitive(true),
                "DisponibileGiovedi" to JsonPrimitive(true),
                "DisponibileSabato" to JsonPrimitive(true),
            ),
        )
        assertEquals(DayOfWeek.entries.toSet(), allDays.availability.days)
        for (code in listOf("0", "1", "2", "3", "4", "5")) {
            val type = parse(donor("TipoConvocazione" to text(code))).availability.convocationType
            assertEquals(code.toInt(), type?.code)
        }
        assertEquals(ConvocationType.PHONE_BOOK, parse(donor("TipoConvocazione" to JsonPrimitive(0))).availability.convocationType)
        for (other in listOf("9", "", "6", "-1", "x")) {
            assertNull(parse(donor("TipoConvocazione" to text(other))).availability.convocationType, "'$other'")
        }
    }

    @Test
    fun both_collection_point_descriptions_are_exposed() {
        val both = parse(fullDonor).availability
        assertEquals("Punto Preferito Esempio", both.preferredCollectionPoint)
        assertEquals("Punto Prelievo Esempio", both.collectionPoint)

        // No fallback from one to the other (the legacy reads one field for several rows).
        val onlyPlain = parse(donorWithout("DescrizionePuntoPrelievoPreferito")).availability
        assertNull(onlyPlain.preferredCollectionPoint)
        assertEquals("Punto Prelievo Esempio", onlyPlain.collectionPoint)

        val onlyPreferred = parse(donorWithout("DescrizionePuntoPrelievo")).availability
        assertEquals("Punto Preferito Esempio", onlyPreferred.preferredCollectionPoint)
        assertNull(onlyPreferred.collectionPoint)
    }

    @Test
    fun numbers_and_flags_accept_numeric_strings() {
        val profile = parse(
            donor(
                "TotaleDonazioni" to text("25"),
                "Collaboratore" to text("1"),
                "Consigliere" to text("TRUE"),
                "IDSezioneTessera" to text("12"),
                "InvioReferto" to JsonPrimitive(1),
                "RinuncioRimborso" to text("0"),
                "DisponibileMartedi" to text("true"),
                "IDSezione" to text("12"),
                "Numero" to text(" 3456 "),
            ),
        )

        assertEquals(25, profile.summary.totalDonations)
        assertTrue(profile.roles.isVolunteer)
        assertTrue(profile.roles.isCouncillor)
        assertEquals(12, profile.card.cardSectionId)
        assertTrue(profile.choices.sendReport)
        assertFalse(profile.choices.waivesReimbursement)
        assertTrue(DayOfWeek.TUESDAY in profile.availability.days)
        assertEquals(RecordKey(12, 3456), profile.key)

        // A number that is not one is absent; a flag that is not a flag is false.
        val broken = parse(donor("TotaleDonazioni" to text("molte"), "IDSezioneTessera" to text("1.5"), "Collaboratore" to text("forse")))
        assertNull(broken.summary.totalDonations)
        assertNull(broken.card.cardSectionId)
        assertFalse(broken.roles.isVolunteer)
        // Half a key is no key, but the donor stays.
        assertNull(parse(donor("Numero" to text("abc"))).key)
        assertEquals("Mario", parse(donor("Numero" to text("abc"))).person.firstName)
        // A negative count is not a count.
        assertNull(parse(donor("TotaleDonazioni" to JsonPrimitive(-3))).summary.totalDonations)
    }

    @Test
    fun unknown_fields_are_ignored() {
        val withExtras = JsonObject(
            fullDonor + mapOf(
                "CampoNuovo" to text("valore"),
                "Annidato" to Json.parseToJsonElement("""{"Nome":"Altro","Lista":[1,2]}"""),
                "ListaNuova" to Json.parseToJsonElement("[1,2,3]"),
                "Nullo" to JsonNull,
            ),
        )

        assertEquals(parse(fullDonor), parse(withExtras))
    }

    // ---- edge cases ----

    @Test
    fun placeholders_become_null_in_every_text_field() {
        // [RF2]
        val placeholders = listOf<JsonElement>(JsonNull, text(""), text("   "), text("Nessun valore"), text(" NESSUN VALORE "), text("null"), text("undefined"))
        for (placeholder in placeholders) {
            assertEquals(emptyProfile, parse(donorOf(placeholder)), "placeholder $placeholder")
        }
        // Absent keys behave the same.
        assertEquals(emptyProfile, parse(JsonObject(emptyMap())))
        // Objects and arrays are not text.
        assertEquals(emptyProfile, parse(donorOf(JsonObject(emptyMap()))))
        assertEquals(emptyProfile, parse(donorOf(JsonArray(emptyList()))))
    }

    @Test
    fun donor_without_donations_has_null_or_zero_summary() {
        // [RF1][RF2]
        val none = parse(
            donor(
                "TotaleDonazioni" to JsonPrimitive(0),
                "DataUltimaDonazioneXCG" to text("00000000"),
                "TipoUltimaDonazione" to text("Nessun valore"),
                "DataUltimoECGXCG" to JsonNull,
                "DataUltimoEsameLaboratorioXCG" to text(""),
            ),
        )
        assertEquals(DonationSummary(0, null, null, null, null), none.summary)

        val absent = parse(
            donorWithout(
                "TotaleDonazioni",
                "DataUltimaDonazioneXCG",
                "TipoUltimaDonazione",
                "DataUltimoECGXCG",
                "DataUltimoEsameLaboratorioXCG",
            ),
        )
        assertEquals(DonationSummary(null, null, null, null, null), absent.summary)
        assertEquals("Mario", absent.person.firstName)

        assertEquals(0, parse(donor("TotaleDonazioni" to text("0"))).summary.totalDonations)
    }

    @Test
    fun empty_null_or_absent_result_gives_null_profile() = runTest {
        // [RF1]
        for (resultJson in listOf("[]", "null", null)) {
            val env = ApiTestEnv()
            env.enqueueEntity("Donatore", "GetEntities", resultJson)

            assertNull(DonorApi(env.client).fetchProfile(env.credentials), "Result $resultJson")
        }
    }

    @Test
    fun dates_in_unexpected_format_become_null() = runTest {
        // [RF3]
        val profile = fetched(
            donor(
                "DataNascitaXCG" to text("1980-01-31"),
                "DocumentoDataScadenzaXCG" to text("00000000"),
                "DataUltimoECGXCG" to text("00010101"),
            ),
        )

        assertNull(profile.person.birthDate)
        assertNull(profile.document.expiresOn)
        assertNull(profile.summary.lastEcgOn)
        // The other fields are still read.
        assertEquals("Mario", profile.person.firstName)
        assertEquals(LocalDate.of(2026, 11, 5), profile.summary.lastDonationOn)
        assertEquals(LocalDate.of(2026, 9, 15), profile.summary.lastLabExamOn)
        assertEquals(25, profile.summary.totalDonations)

        // Other shapes that are not date8: 14 digits, impossible day, short, with time.
        for (bad in listOf("19800131101500", "19800231", "198001", "31/01/1980", "abcdefgh", "1980013 ")) {
            assertNull(parse(donor("DataNascitaXCG" to text(bad))).person.birthDate, bad)
        }
        assertEquals(LocalDate.of(1980, 1, 31), parse(donor("DataNascitaXCG" to text(" 19800131 "))).person.birthDate)
    }

    @Test
    fun localized_texts_pass_through_unchanged() = runTest {
        // [RF4]
        val env = ApiTestEnv(locale = "de-DE")
        val localized = donor(
            "Nome" to text("ANNA-Maria"),
            "Cognome" to text("Müller"),
            "ViaResidenza" to text("Hauptstraße"),
            "ComuneResidenza" to text("Bolzano/Bozen (BZ)"),
            "ComuneNascita" to text("Mühlbach/Rio di Pusteria (BZ)"),
            "ComuneAziendaLavoro" to text("Bolzano/Bozen (BZ)"),
            "Occupazione" to text("d'Angelo"),
        )
        env.enqueueEntity("Donatore", "GetEntities", resultOf(localized))

        val profile = assertNotNull(DonorApi(env.client).fetchProfile(env.credentials))

        assertEquals(JsonPrimitive("de-DE"), env.sentEntity("Donatore", "GetEntities")["Locale"])
        assertEquals("ANNA-Maria", profile.person.firstName)
        assertEquals("Müller", profile.person.lastName)
        assertEquals("Hauptstraße", profile.residence.street)
        assertEquals(Municipality("Bolzano/Bozen", "BZ"), profile.residence.municipality)
        assertEquals(Municipality("Mühlbach/Rio di Pusteria", "BZ"), profile.person.birthPlace)
        // Not a documented "Descrizione (PR)" field: raw text.
        assertEquals("Bolzano/Bozen (BZ)", profile.work.employerMunicipality)
        assertEquals("d'Angelo", profile.work.occupation)
    }

    @Test
    fun non_array_or_non_object_result_is_Malformed_without_content() = runTest {
        val secrets = listOf("Mario", "Rossi", "RSSMRA80A31H501Z", "SECRET-TEXT")
        val results = listOf(
            "\"SECRET-TEXT\"",
            "42",
            "true",
            """{"Nome":"Mario","Cognome":"Rossi"}""",
            "[1]",
            """["Mario"]""",
            "[null]",
            """[[{"Nome":"Mario"}]]""",
        )
        for (resultJson in results) {
            val env = ApiTestEnv()
            env.enqueueEntity("Donatore", "GetEntities", resultJson)

            val e = assertFailsWith<ProtocolException>("Result $resultJson") { DonorApi(env.client).fetchProfile(env.credentials) }

            assertMalformed(e)
            assertNoLeak(e, secrets)
        }
    }

    // ---- derived values ----

    @Test
    fun municipality_splits_on_the_last_parenthesis() {
        assertEquals(Municipality("Roma", "RM"), DonorParser.municipality("Roma (RM)"))
        assertEquals(Municipality("San Pietro (in Cariano)", "VR"), DonorParser.municipality("San Pietro (in Cariano) (VR)"))
        assertEquals(Municipality("Trieste", null), DonorParser.municipality("Trieste"))
        // The description would be empty.
        assertEquals(Municipality("(RM)", null), DonorParser.municipality("(RM)"))
        // Not closed.
        assertEquals(Municipality("Roma (RM", null), DonorParser.municipality("Roma (RM"))
        // Empty province, or one that is not a code.
        assertEquals(Municipality("Roma ()", null), DonorParser.municipality("Roma ()"))
        assertEquals(Municipality("Roma (RM))", null), DonorParser.municipality("Roma (RM))"))
        // Surrounding blanks are trimmed; the casing is the server's.
        assertEquals(Municipality("roma", "rm"), DonorParser.municipality("  roma ( rm )  "))
        // Placeholders and absence.
        assertNull(DonorParser.municipality(null))
        assertNull(DonorParser.municipality(""))
        assertNull(DonorParser.municipality("Nessun valore"))
        // The same rule applies to the three documented fields.
        val profile = parse(
            donor(
                "ComuneNascita" to text("Trieste"),
                "ComuneResidenza" to text("San Pietro (in Cariano) (VR)"),
                "ComuneDomicilio" to text("Roma (RM)"),
            ),
        )
        assertEquals(Municipality("Trieste", null), profile.person.birthPlace)
        assertEquals(Municipality("San Pietro (in Cariano)", "VR"), profile.residence.municipality)
        assertEquals(Municipality("Roma", "RM"), profile.domicile.municipality)
    }

    @Test
    fun displayNumber_combines_code_and_number() {
        assertEquals("AB/000123", card("AB", "000123").displayNumber)
        assertEquals("000123", card(null, "000123").displayNumber)
        assertNull(card("AB", null).displayNumber)
        assertNull(card(null, null).displayNumber)
        assertEquals("AB/000123", parse(fullDonor).card.displayNumber)
        // Placeholders behave as absent: no "undefined/..." text.
        assertEquals("000123", parse(donor("CodiceSezioneTessera" to text("Nessun valore"))).card.displayNumber)
        assertNull(parse(donor("NumeroTessera" to JsonNull)).card.displayNumber)
    }

    @Test
    fun barcodeText_follows_code39_rules() {
        assertEquals("*RSSMRA80A31H501Z*", person("RSSMRA80A31H501Z").barcodeText)
        assertEquals("*RSSMRA80A31H501Z*", person("rssmra80a31h501z").barcodeText)
        assertEquals("*RSSMRA80A31H501Z*", person("  RSSMRA80A31H501Z ").barcodeText)
        // The Code 39 punctuation and the space are encodable.
        assertEquals("*AB-C.D \$E/F+G%1*", person("ab-c.d \$e/f+g%1").barcodeText)
        // Anything else is not.
        assertNull(person("RSS é").barcodeText)
        assertNull(person("RSS_Z").barcodeText)
        assertNull(person("RSS*Z").barcodeText)
        assertNull(person("RSSMRAß").barcodeText)
        assertNull(person("RSSMRAı").barcodeText)
        assertNull(person("").barcodeText)
        assertNull(person("   ").barcodeText)
        assertNull(person(null).barcodeText)
        // Through the parser: placeholder or absent code gives no barcode.
        assertEquals("*RSSMRA80A31H501Z*", parse(fullDonor).person.barcodeText)
        assertNull(parse(donor("CodiceFiscale" to text("Nessun valore"))).person.barcodeText)
        assertNull(parse(donorWithout("CodiceFiscale")).person.barcodeText)
        assertNull(parse(donor("CodiceFiscale" to text("RSS é"))).person.barcodeText)
    }

    @Test
    fun sex_maps_F_M_and_unknown() {
        fun sexOf(value: JsonElement?): Sex =
            parse(if (value == null) donorWithout("Sesso") else donor("Sesso" to value)).person.sex

        assertEquals(Sex.FEMALE, sexOf(text("F")))
        assertEquals(Sex.FEMALE, sexOf(text("f")))
        assertEquals(Sex.FEMALE, sexOf(text(" F ")))
        assertEquals(Sex.MALE, sexOf(text("M")))
        assertEquals(Sex.MALE, sexOf(text("m")))
        assertEquals(Sex.MALE, sexOf(text(" M")))
        for (other in listOf("X", "Femmina", "MF", "")) {
            assertEquals(Sex.UNKNOWN, sexOf(text(other)), "'$other'")
        }
        assertEquals(Sex.UNKNOWN, sexOf(text("Nessun valore")))
        assertEquals(Sex.UNKNOWN, sexOf(JsonNull))
        assertEquals(Sex.UNKNOWN, sexOf(null))
        assertEquals(Sex.UNKNOWN, sexOf(JsonPrimitive(1)))
    }

    // ---- section fallback ----

    @Test
    fun fetchSectionName_sends_the_section_id_as_a_bare_number() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Sezione", "ReadByKey", """{"Descrizione":"Sezione di Prova"}""")

        DonorApi(env.client).fetchSectionName(env.credentials, 12)

        assertEquals(
            "https://example.test/avis/Server/WebServices/SezioneWS.asmx/ReadByKey",
            env.http.calls.single().url,
        )
        val sent = env.sentEntity("Sezione", "ReadByKey")
        val argument = sent.getValue("Argument")
        assertIs<JsonPrimitive>(argument)
        assertFalse(argument.isString)
        assertEquals(JsonPrimitive(12), argument)
        assertEquals(JsonPrimitive("it-IT"), sent["Locale"])
    }

    @Test
    fun fetchSectionName_returns_the_description() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntity("Sezione", "ReadByKey", """{"IDSezione":12,"Descrizione":"  Sezione di Prova ","Altro":"x"}""")

        assertEquals("Sezione di Prova", DonorApi(env.client).fetchSectionName(env.credentials, 12))
    }

    @Test
    fun fetchSectionName_is_null_for_null_result_or_placeholder() = runTest {
        // Null result, absent Result, missing/placeholder Descrizione: "sezione non trovata".
        // M2: a string Result that is not valued (`""`, blanks, "null", the placeholder) is "not found" too.
        val results = listOf(
            "null", null, "{}", """{"Descrizione":null}""", """{"Descrizione":""}""", """{"Descrizione":"Nessun valore"}""",
            """{"Descrizione":{"a":1}}""", "\"\"", "\"  \"", "\"Nessun valore\"", "\"null\"",
        )
        for (resultJson in results) {
            val env = ApiTestEnv()
            env.enqueueEntity("Sezione", "ReadByKey", resultJson)

            assertNull(DonorApi(env.client).fetchSectionName(env.credentials, 12), "Result $resultJson")
        }
    }

    @Test
    fun fetchSectionName_non_object_result_is_Malformed() = runTest {
        for (resultJson in listOf("[]", """["Sezione di Prova"]""", "\"SECRET-TEXT\"", "7", "true")) {
            val env = ApiTestEnv()
            env.enqueueEntity("Sezione", "ReadByKey", resultJson)

            val e = assertFailsWith<ProtocolException>("Result $resultJson") { DonorApi(env.client).fetchSectionName(env.credentials, 12) }

            assertMalformed(e)
            assertNoLeak(e, listOf("SECRET-TEXT", "Sezione di Prova"))
        }
    }

    @Test
    fun fetchSectionName_application_error_is_thrown_as_ProtocolException() = runTest {
        val env = ApiTestEnv()
        env.enqueueEntityError("Sezione", "ReadByKey", "Sezione non raggiungibile")

        val e = assertFailsWith<ProtocolException> { DonorApi(env.client).fetchSectionName(env.credentials, 12) }

        assertEquals(ProtocolError.Application("Sezione non raggiungibile"), e.error)
    }

    // ---- privacy ----

    @Test
    fun toString_of_every_model_is_redacted() {
        val profile = parse(fullDonor)
        val secrets = listOf("Mario", "Rossi", "RSSMRA80A31H501Z", "3331234567", "m@x.it", "1980", "Roma", "12|3456", "3456", "Via Verdi", "Sangue")

        val models: List<Pair<String, Any>> = listOf(
            "DonorProfile" to profile,
            "MembershipCard" to profile.card,
            "PersonalDetails" to profile.person,
            "PostalAddress" to profile.residence,
            "PostalAddress" to profile.domicile,
            "DonorContacts" to profile.contacts,
            "WorkDetails" to profile.work,
            "IdentityDocument" to profile.document,
            "DonorRoles" to profile.roles,
            "BloodProfile" to profile.blood,
            "DonationSummary" to profile.summary,
            "PersonalChoices" to profile.choices,
            "DonorAvailability" to profile.availability,
            "Municipality" to assertNotNull(profile.person.birthPlace),
        )
        for ((name, model) in models) {
            val rendered = model.toString()
            assertEquals("$name(***)", rendered)
            for (secret in secrets) assertFalse(secret in rendered, "'$secret' in $name")
        }

        // A model added to DonorProfile later must redact too: each of its properties renders redacted.
        val fields = DonorProfile::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        assertTrue(fields.size >= 13, "expected the profile properties")
        for (field in fields) {
            field.isAccessible = true
            val value = field.get(profile) ?: continue
            assertTrue(value.toString().endsWith("(***)"), "${value.javaClass.simpleName} is not redacted")
        }
    }
}
