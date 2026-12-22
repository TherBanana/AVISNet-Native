package dev.avisnet.next.protocol

import java.time.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The booking wizard (`CalendarioDonatoreWS`, docs/api/10-v1-endpoints.md, sec. 6, dialect C,
 * signed): the reads [donationTypes], [places], [months], [weeks], [days], [timeSlots] and
 * [existingBooking], and the two writes [book] and [cancel], which carry [ServerStateChange]. The
 * donor's future bookings are the appointments with [AppointmentDirection.UPCOMING]: there is no
 * separate list. Whether a booking may be cancelled or replaced is decided by [BookingChangePolicy].
 *
 * Every call, except [existingBooking] and [cancel], returns a [BookingOutcome]: when the server answers
 * `MethodOR.OperationOK = false` with a `|` in `Error`, that is the normal state "a booking already
 * exists" ([BookingOutcome.AlreadyExists], any `|` counts, even with an unknown code), not an
 * exception. An `Error` without `|`, a failed `BaseOR` or `LoginOR`, and transport errors stay the
 * exceptions of [AvisClient.custom] ([ProtocolException] `Application`/`Server`/`CredentialsRejected`/
 * `Malformed`, [TransportException], [MalformedResponseException]).
 *
 * **Exams** ([BookingKind.EXAMS], docs/api/20-v2-endpoints.md, sec. 6). The same steps go to the `...Esami` methods with the
 * fields of `PrenotazioniEsami.js`: the kind comes from the choice or the target, for the first two steps from a parameter. There
 * are no proposals. Never tried against a real server (the user's province does not offer them).
 *
 * **Order.** [donationTypes] and [places] come sorted by label with [String.CASE_INSENSITIVE_ORDER]
 * (the contract asks the client to sort), independent of the locale (no `Collator`: ICU on Android and
 * on the JVM differ); a UI may re-sort them with a `Collator`. Months, weeks, days and slots keep
 * the order of the server, which is chronological.
 *
 * **Tolerance.** The calendar maps drop the entries that cannot be read (a date that is not valid,
 * a value that is not a string, a slot with fewer than six fields or an empty time; for types,
 * places and months a `null` or non-primitive id), so one defective entry does not stop a booking.
 * A map that was not empty but has no readable entry is `Malformed` ("agenda unreadable"), so a
 * change of contract does not look like an empty agenda. An empty, `null` or absent map is an
 * empty list (agenda not defined); a map that is not an object is `Malformed`. Messages are fixed,
 * without cause and never quote the reply.
 *
 * **Privacy.** Requests hold the donor key and the signed `PIN`, replies the donor's bookings: this
 * class does not log, and no exception it throws carries a value from a request or a reply (the only
 * server text is the `Error` of an `Application`, see [ProtocolError]; `|` errors are parsed into
 * [ExistingBooking], never put in a message).
 *
 * @param sendDayRangeAsStrings `false` (default): [days] sends `StartDate`/`EndDate` as JSON
 * numbers, like the legacy (`[O]`); `true` sends them as strings, which D2 suggests trying first. Only
 * the first manual check against a real server needs `true`; no code changes.
 *
 * Unverified: D1 (format of the ids of `Mesi`: opaque), D2 (type of `StartDate`/`EndDate` in [days]),
 * D3 (key vs value of `FasceOrarie`: the value is read), D7 (the `P_` prefix of proposals is client
 * only: here the key plus `isProposal` is sent), D10 (format of the value of `Settimane`), type of the
 * ids of places and donation types (number vs string), position `[5]` = days of notice only for apheresis.
 */
class BookingApi(
    private val client: AvisClient,
    private val sendDayRangeAsStrings: Boolean = false,
) {
    /**
     * `GetElencoTipiPrelievo`: the donation types (`TipiPrelievo`), sorted by label. [place] is sent
     * as `PuntoPrelievo` only when the place was chosen first. [replacing] is the booking being replaced:
     * only the flag `SostituisciPrenotazioneEsistente` is sent.
     */
    suspend fun donationTypes(
        credentials: Credentials,
        place: BookingId? = null,
        replacing: BookingTarget? = null,
        kind: BookingKind = BookingKind.DONATION,
    ): BookingOutcome<List<BookingOption>> {
        if (kind == BookingKind.EXAMS) {
            val args = buildJsonObject {
                if (place != null) put("IDSezioneEsami", place.json)
                put("sostituisciPrenotazioneEsistente", replacing != null) // Small "s" only in these two methods.
            }
            return call(credentials, "GetElencoRepartiEsami", args, kind).map { reply -> reply.options("Reparti").sortedByLabel() }
        }
        val args = buildJsonObject {
            if (place != null) put("PuntoPrelievo", place.json)
            put("SostituisciPrenotazioneEsistente", replacing != null)
        }
        return call(credentials, "GetElencoTipiPrelievo", args).map { reply -> reply.options("TipiPrelievo").sortedByLabel() }
    }

    /**
     * `GetElencoSediPrelievo`: the places to book in (`SediPrelievo`), sorted by label. [type] is sent
     * as `IDTipoDonazione` only when the type was chosen first. [replacing]: as in [donationTypes].
     */
    suspend fun places(
        credentials: Credentials,
        type: BookingId? = null,
        replacing: BookingTarget? = null,
        kind: BookingKind = BookingKind.DONATION,
    ): BookingOutcome<List<BookingOption>> {
        if (kind == BookingKind.EXAMS) {
            val args = buildJsonObject {
                put("IDReparto", type?.text?.let(::JsonPrimitive) ?: JsonNull)
                put("sostituisciPrenotazioneEsistente", replacing != null)
            }
            return call(credentials, "GetElencoSezioniEsami", args, kind).map { reply -> reply.options("SezioniEsami").sortedByLabel() }
        }
        val args = buildJsonObject {
            if (type != null) put("IDTipoDonazione", type.json)
            put("SostituisciPrenotazioneEsistente", replacing != null)
        }
        return call(credentials, "GetElencoSediPrelievo", args).map { reply -> reply.options("SediPrelievo").sortedByLabel() }
    }

    /**
     * `GetMesiPerDonazione`: the months with availability (`Mesi`), in the order of the server; the id
     * is opaque (D1). [today] is the caller's day (the protocol never reads the clock) and goes out
     * as `StartDate`, a string.
     */
    suspend fun months(
        credentials: Credentials,
        choice: BookingChoice,
        today: LocalDate,
        replacing: BookingTarget? = null,
    ): BookingOutcome<List<BookingOption>> {
        val args = calendarArgs(choice, replacing) { put("StartDate", LegacyDates.formatDate8(today)) }
        return call(credentials, choice.kind.method("GetMesiPer"), args, choice.kind).map { reply -> reply.options("Mesi") }
    }

    /**
     * `GetSettimanePerDonazione`: the weeks of [month] (`Settimane`, value `yyyyMMdd-yyyyMMdd`), in the
     * order of the server. The fields of [months] plus `Month`, sent as a **string**.
     */
    suspend fun weeks(
        credentials: Credentials,
        choice: BookingChoice,
        today: LocalDate,
        month: BookingId,
        replacing: BookingTarget? = null,
    ): BookingOutcome<List<BookingWeek>> {
        val args = calendarArgs(choice, replacing) {
            put("StartDate", LegacyDates.formatDate8(today))
            put("Month", month.text)
        }
        return call(credentials, choice.kind.method("GetSettimanePer"), args, choice.kind).map { reply -> reply.weeks() }
    }

    /**
     * `GetGiorniPerDonazione`: the bookable days of [week] (`Giorni`, value `date8`), in the order of
     * the server. `StartDate`/`EndDate` are the ends of the week as `date8`, JSON numbers by default
     * (like the legacy) or strings with `sendDayRangeAsStrings` (D2).
     */
    suspend fun days(
        credentials: Credentials,
        choice: BookingChoice,
        week: BookingWeek,
        replacing: BookingTarget? = null,
    ): BookingOutcome<List<BookingDay>> {
        val args = calendarArgs(choice, replacing) {
            put("StartDate", rangeEnd(week.start))
            put("EndDate", rangeEnd(week.end))
        }
        return call(credentials, choice.kind.method("GetGiorniPer"), args, choice.kind).map { reply -> reply.days() }
    }

    /**
     * `GetFasceOrariePerDonazione`: the time slots of [day] (`FasceOrarie`), in the order of the server.
     * No replacement fields are sent. Each slot is read from the **value** of the map (D3).
     */
    suspend fun timeSlots(
        credentials: Credentials,
        choice: BookingChoice,
        day: LocalDate,
    ): BookingOutcome<List<TimeSlot>> {
        val args = buildJsonObject {
            putChoice(choice)
            put("GiornoDonazione", LegacyDates.formatDate8(day))
        }
        return call(credentials, choice.kind.method("GetFasceOrariePer"), args, choice.kind).map { reply -> reply.timeSlots() }
    }

    /**
     * `GetPrenotazioneInfo`: the state of the existing booking [target], read from `Messaggio`
     * (`CODICE|testo|...`) or from the `|` text of `MethodOR.Error`. `null` if `Messaggio` is absent,
     * blank or a placeholder. Any other failure is thrown, as in the other reads.
     */
    suspend fun existingBooking(credentials: Credentials, target: BookingTarget): ExistingBooking? {
        val args = buildJsonObject {
            if (target.kind == BookingKind.EXAMS) {
                put("IDSezione", target.key.sectionId.asNumber())
                put("Numero", target.key.number.asNumber())
                put("IsAferesi", false)
            } else {
                put("MobilePrenotazione", target.isProposal)
                put("IDSezione", target.key.sectionId)
                put("Numero", target.key.number)
                put("IsAferesi", true)
            }
        }
        return when (val outcome = call(credentials, "GetPrenotazioneInfo", args, target.kind)) {
            is BookingOutcome.AlreadyExists -> outcome.booking
            // "Valued" is decided on the code alone: the parser reads each other part (a placeholder in the
            // text must not lose the state, as it would not when the same text came as a `MethodOR.Error`).
            is BookingOutcome.Done -> outcome.value.text("Messaggio")?.trim()
                ?.takeIf { isValued(it.substringBefore('|')) }
                ?.let { ExistingBookingParser.parse(it, target.kind) }
        }
    }

    /**
     * `PrenotaOrario`: books [slot] of [day] for [choice]; with [replacing] the booking to replace is
     * sent too (and `SostituisciPrenotazioneEsistente = true`). **A write on the server**: call it only
     * after an explicit user action. The slot fields go back as the strings the server wrote
     * ([TimeSlot.timeText] included, not the parsed time).
     *
     * `MessaggioPrenotazione` decides the status: a truthy value is [BookingStatus.CONFIRMED], a
     * falsy or absent one [BookingStatus.PROPOSAL]. Falsy: absent, `null`, `false`, `0`, `""`, `"false"`,
     * `"0"` or the "Nessun valore" placeholder. Truthy: `true`, `1`, `"true"`, `"1"` (no message) or a
     * valued text that is not a boolean (the message). The legacy JS also takes the string `"false"` as
     * true; here it is not: a proposal shown as "confirmed" would make the user believe the donation is
     * booked, the worse mistake. For the same reason an object, an array or a number other than `0`/`1`
     * is a proposal. Note the asymmetry (D4): the JSON number `2` is a [BookingStatus.PROPOSAL], while
     * the string `"2"` is a valued text that is not a boolean, so [BookingStatus.CONFIRMED] with the
     * message `"2"`. A `|` in `Error` is the state "a booking already exists" ([BookingOutcome.AlreadyExists]).
     *
     * For exams (`PrenotaOrarioEsami`) an accepted request is always [BookingStatus.CONFIRMED]: the legacy reads only `MethodOR`
     * and always shows the message of a confirmed booking.
     *
     * Sent once, with no retry at all, not even when the credentials are rejected. A [TransportException] after the
     * request left, a `Malformed` (also a `BaseOR` error or a missing `MethodOR`, see [write]) and a `CredentialsRejected`
     * are **ambiguous** (the booking may exist): the caller rereads the appointments before proposing it again.
     *
     * @throws ProtocolException `Application` with the server's own `Error` text (documented exception
     * to the privacy rule, see [ProtocolError]: show it, never log it), `CredentialsRejected`,
     * `Malformed` (fixed message).
     *
     * Unverified: D4 (type of `MessaggioPrenotazione`), D5 (is `ESISTECONVOCAZIONE` cancellable?), D6
     * (codes of existing bookings not listed), D9 (error text when the slot was just taken).
     */
    @ServerStateChange
    suspend fun book(
        credentials: Credentials,
        choice: BookingChoice,
        day: LocalDate,
        slot: TimeSlot,
        replacing: BookingTarget? = null,
    ): BookingOutcome<BookingConfirmation> {
        val args = calendarArgs(choice, replacing) {
            put("GiornoDonazione", LegacyDates.formatDate8(day))
            put("IDPPFOD", slot.ppfodId)
            put("FasciaOraria", slot.timeText)
            put("TipoCalendario", slot.calendarType)
            put("IDSezioneCalendario", slot.calendarSectionId)
            put("NumeroCalendario", slot.calendarNumber)
            put("NumeroMacchina", slot.machineNumber)
            // For a donation they are among the shared fields.
            if (choice.kind == BookingKind.EXAMS) putReplaced(replacing)
        }
        if (choice.kind == BookingKind.EXAMS) return stateOr(choice.kind) { write(credentials, "PrenotaOrarioEsami", args) }.map { it.examsConfirmation() }
        return stateOr(choice.kind) { write(credentials, "PrenotaOrario", args) }.map { reply -> reply.confirmation() }
    }

    /**
     * `CancellaPrenotazione`: cancels [target]. **A write on the server**: call it only after an
     * explicit user action, and only when [BookingChangePolicy] allows it (the server checks again).
     * Returns when all three levels of the reply are ok.
     *
     * On failure the `Error` of `MethodOR` is the server's text and is thrown as
     * [ProtocolError.Application] (documented exception to the privacy rule: show it, never log it).
     * **Exception to the exception:** a text with a `|` is the machine format
     * `CODE|text|yyyyMMdd|section|number|days`, which carries the date and the keys of the booking:
     * it is not propagated and not parsed here; the call throws `ProtocolException(Application(null))`,
     * whose message is the fixed fallback, with no part of the text and no cause.
     *
     * Sent once, with no retry at all; the ambiguous outcomes are those of [book].
     *
     * @throws ProtocolException `Application`, `CredentialsRejected`, `Malformed`.
     *
     * Unverified: D5 (is `ESISTECONVOCAZIONE` cancellable?), D6, D9.
     */
    @ServerStateChange
    suspend fun cancel(credentials: Credentials, target: BookingTarget) {
        val args = buildJsonObject {
            put("IDSezione", target.key.sectionId)
            put("Numero", target.key.number)
            if (target.kind == BookingKind.DONATION) put("Proposta", target.isProposal)
        }
        try {
            write(credentials, if (target.kind == BookingKind.EXAMS) "CancellaPrenotazioneEsami" else "CancellaPrenotazione", args)
        } catch (e: ProtocolException) {
            val error = e.error
            val text = error.message
            if (error is ProtocolError.Application && text != null && '|' in text) {
                throw ProtocolException(ProtocolError.Application(null))
            }
            throw e
        }
    }

    // ---- requests ----

    /** Runs [method] and turns the `|` error of `MethodOR` into [BookingOutcome.AlreadyExists]. */
    private suspend fun call(credentials: Credentials, method: String, args: JsonObject, kind: BookingKind = BookingKind.DONATION): BookingOutcome<JsonObject> =
        stateOr(kind) { client.custom(credentials, SERVICE, method, args) }

    /**
     * One request that changes the server, sent ONCE (no second sending even when the credentials are rejected: that the
     * method did not run then is only inferred). Only `MethodOR` says what the method did: without it, or with a generic
     * server error (`BaseOR`), the outcome is unknown and the call throws `Malformed`, never a refusal nor a success.
     */
    private suspend fun write(credentials: Credentials, method: String, args: JsonObject): JsonObject {
        val reply = try {
            client.custom(credentials, SERVICE, method, args, resend = false)
        } catch (e: ProtocolException) {
            if (e.error is ProtocolError.Server) throw malformedReply("server error on a write, outcome unknown")
            throw e
        }
        if (reply["MethodOR"] !is JsonObject) throw malformedReply("reply to a write without MethodOR")
        return reply
    }

    private suspend fun stateOr(kind: BookingKind, request: suspend () -> JsonObject): BookingOutcome<JsonObject> =
        try {
            BookingOutcome.Done(request())
        } catch (e: ProtocolException) {
            val error = e.error
            val text = error.message
            if (error is ProtocolError.Application && text != null && '|' in text) {
                BookingOutcome.AlreadyExists(ExistingBookingParser.parse(text, kind))
            } else {
                throw e
            }
        }

    /** Fields shared by months, weeks and days: place, type, [dates] and the booking being replaced. */
    private fun calendarArgs(choice: BookingChoice, replacing: BookingTarget?, dates: JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject {
            require(replacing == null || replacing.kind == choice.kind) { "a booking is replaced by one of the same kind" }
            putChoice(choice)
            dates()
            if (choice.kind == BookingKind.DONATION) {
                putReplaced(replacing)
                put("Proposta", replacing?.isProposal ?: false)
            }
            put("SostituisciPrenotazioneEsistente", replacing != null)
        }

    /** The department goes out as a string, like the legacy. */
    private fun JsonObjectBuilder.putChoice(choice: BookingChoice) {
        if (choice.kind == BookingKind.EXAMS) {
            put("SezioneEsami", choice.place.json)
            put("Reparto", choice.type.text)
        } else {
            put("SedeDonatore", choice.place.json)
            put("TipoDonazione", choice.type.json)
        }
    }

    private fun JsonObjectBuilder.putReplaced(replacing: BookingTarget?) {
        put("IDSezione", replacing?.let { JsonPrimitive(it.key.sectionId) } ?: JsonNull)
        put("Numero", replacing?.let { JsonPrimitive(it.key.number) } ?: JsonNull)
    }

    private fun BookingKind.method(name: String): String = name + if (this == BookingKind.EXAMS) "Esami" else "Donazione"

    private fun String.asNumber(): JsonPrimitive = toIntOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(this)

    private fun rangeEnd(date: LocalDate): JsonPrimitive {
        val text = LegacyDates.formatDate8(date)
        return if (sendDayRangeAsStrings) JsonPrimitive(text) else JsonPrimitive(text.toInt())
    }

    // ---- replies ----

    private fun <T> BookingOutcome<JsonObject>.map(transform: (JsonObject) -> T): BookingOutcome<T> = when (this) {
        is BookingOutcome.AlreadyExists -> this
        is BookingOutcome.Done -> BookingOutcome.Done(transform(value))
    }

    /** `MessaggioPrenotazione` as the status and, for a text that is not a boolean, the message (see [book]). */
    private fun JsonObject.confirmation(): BookingConfirmation {
        val value = this["MessaggioPrenotazione"] as? JsonPrimitive
        val flag = bool("MessaggioPrenotazione")
        return when {
            value == null || value is JsonNull -> BookingConfirmation(BookingStatus.PROPOSAL, null)
            flag != null -> BookingConfirmation(if (flag) BookingStatus.CONFIRMED else BookingStatus.PROPOSAL, null)
            value.isString -> valued("MessaggioPrenotazione")
                ?.let { BookingConfirmation(BookingStatus.CONFIRMED, it) }
                ?: BookingConfirmation(BookingStatus.PROPOSAL, null)
            // A number other than 0/1: not a text to show, and not a safe "confirmed".
            else -> BookingConfirmation(BookingStatus.PROPOSAL, null)
        }
    }

    private fun JsonObject.examsConfirmation(): BookingConfirmation =
        BookingConfirmation(BookingStatus.CONFIRMED, valued("MessaggioPrenotazione")?.takeIf { bool("MessaggioPrenotazione") == null })

    private fun List<BookingOption>.sortedByLabel(): List<BookingOption> =
        sortedWith { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.label, b.label) }

    private fun JsonObject.options(key: String): List<BookingOption> = calendarEntries(key) { label, value ->
        val id = (value as? JsonPrimitive)?.takeIf { it !is JsonNull }
        id?.let { BookingOption(label, BookingId.fromJson(it)) }
    }

    private fun JsonObject.weeks(): List<BookingWeek> = calendarEntries("Settimane") { label, value ->
        val range = value.stringOrNull()?.split('-')
        val start = range?.takeIf { it.size == 2 }?.let { LegacyDates.parseDate8(it[0]) }
        val end = range?.takeIf { it.size == 2 }?.let { LegacyDates.parseDate8(it[1]) }
        if (start != null && end != null) BookingWeek(label, start, end) else null
    }

    private fun JsonObject.days(): List<BookingDay> = calendarEntries("Giorni") { label, value ->
        LegacyDates.parseDate8(value.stringOrNull())?.let { BookingDay(label, it) }
    }

    private fun JsonObject.timeSlots(): List<TimeSlot> = calendarEntries("FasceOrarie") { _, value ->
        val fields = value.stringOrNull()?.split('|')
        if (fields == null || fields.size < SLOT_FIELDS || fields[SLOT_TIME].isBlank()) {
            null
        } else {
            TimeSlot(
                time = LegacyDates.parseTime(fields[SLOT_TIME]),
                timeText = fields[SLOT_TIME],
                calendarType = fields[0],
                calendarSectionId = fields[1],
                calendarNumber = fields[2],
                ppfodId = fields[3],
                machineNumber = fields[5],
            )
        }
    }

    /** A JSON string (not a number, boolean, object or `null`); `null` otherwise. */
    private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * The entries of the map [key], each read by [read] (`null` drops it). An empty, `null` or absent
     * map, or a string that is not valued (`""`, blanks, `"null"`, the "no value" placeholder), is an
     * empty list; any other map that is not an object, or a non-empty one with no readable entry,
     * is `Malformed` (fixed message).
     */
    private fun <T> JsonObject.calendarEntries(key: String, read: (label: String, value: JsonElement) -> T?): List<T> {
        val element = this[key]
        if (element == null || element is JsonNull || element.isNotValuedString()) return emptyList()
        val map = element as? JsonObject ?: throw malformedReply("calendar map is not an object")
        if (map.isEmpty()) return emptyList()
        val entries = map.mapNotNull { (label, value) -> read(label.trim(), value) }
        if (entries.isEmpty()) throw malformedReply("calendar is unreadable")
        return entries
    }

    private companion object {
        const val SERVICE = "CalendarioDonatoreWS"
        const val SLOT_FIELDS = 6
        const val SLOT_TIME = 4
    }
}
