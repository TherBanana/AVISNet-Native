package dev.avisnet.next.data

import dev.avisnet.next.protocol.BookingApi
import dev.avisnet.next.protocol.BookingChangeDecision
import dev.avisnet.next.protocol.BookingChangePolicy
import dev.avisnet.next.protocol.BookingChoice
import dev.avisnet.next.protocol.BookingConfirmation
import dev.avisnet.next.protocol.BookingDay
import dev.avisnet.next.protocol.BookingId
import dev.avisnet.next.protocol.BookingKind
import dev.avisnet.next.protocol.BookingOption
import dev.avisnet.next.protocol.BookingOutcome
import dev.avisnet.next.protocol.BookingTarget
import dev.avisnet.next.protocol.BookingWeek
import dev.avisnet.next.protocol.ExistingBooking
import dev.avisnet.next.protocol.ServerStateChange
import dev.avisnet.next.protocol.TimeSlot
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.sync.Mutex

/**
 * The booking wizard (`CalendarioDonatoreWS`): the reads that fill its steps (donation types, places, months, weeks, days,
 * time slots), the booking that already exists and whether it may be changed, and the two WRITES, [book] and [cancel].
 * The state of the steps ("Passaggio n/6", what was chosen so far) is not here: it belongs to the ViewModel of `:app`.
 * The constructor is `internal` (see [DonorRepository]): only `DataLayer` builds it. Every failure is a [DataError]
 * (see [dataCall]); cancellation is never turned into a result.
 *
 * **"A booking already exists" is not an error.** When the server answers a read of the wizard (or [book]) with
 * `MethodOR.OperationOK = false` and a `|` in `Error`, the donor already has a booking, a proposal or a convocation: the
 * result is `Success(BookingOutcome.AlreadyExists(...))`, a normal state the screen shows (and from which it can offer
 * "Modifica"/"Cancella", see [changeDecision]). An `Error` WITHOUT a `|` is [DataError.ServerMessage].
 *
 * **Exams** go through the same methods: the kind is in the choice, in the target or in the parameter of the first two steps.
 * Same switch, same guard, same rules.
 *
 * **"Today" for the calendar.** [months] and [weeks] send `StartDate` = the date in [zone] (Europe/Rome by default) at the
 * instant of [clock]: the dates of the server are Italian wall-clock values (D8, unverified) and the app is used only in
 * Italy, so a device set to another zone does not move "today" by a day. Only the INSTANT of [clock] matters; its own zone
 * is ignored. The same "today" decides [changeDecision].
 *
 * **The writes** ([book], [cancel]) change the state of a real health organisation (a place in the calendar of a centre, a
 * person's appointment). Three layers keep them from happening by accident:
 * 1. the compile-time opt-in `@ServerStateChange`: the caller in `:app` writes `@OptIn(ServerStateChange::class)` and thereby
 *    declares that the call is tied to an explicit action of the user;
 * 2. the run-time switch [DataConfig.bookingWritesEnabled], OFF by default: with it off they return
 *    `Failure(`[DataError.WritesDisabled]`)` BEFORE reading the session, checking the province or sending any request;
 * 3. no repository of reading reaches them (guarded by tests and by a source guard), and nothing here calls them by itself.
 *
 * **One write at a time.** [book] and [cancel] share ONE guard (a `Mutex` taken with `tryLock` after the check of the
 * switch and released in a `finally`): while one of them runs (its province check included), the other, or the same one
 * again, does not wait, does not queue and sends nothing, not even a read of the session: it returns
 * [DataError.AlreadyInProgress] at once. A double tap on "Prenota" is one request. The UI ignores that error (the first
 * one is still running) and disables the buttons while a write runs. The guard belongs to the INSTANCE: there is one
 * `BookingRepository` per `DataLayer` and ONE `DataLayer` per process (a second one would have its own guards; this is
 * documented in `DataLayer`, not enforced).
 *
 * **A write is never repeated by us.** There is no retry in this class, and `BookingApi` sends a write once: not even a
 * rejection of the credentials ([DataError.SessionExpired]) sends it again, because that the method did NOT run then is
 * `[I]` INFERRED from the protocol, not verified; treat it as ambiguous too. A generic server error (`BaseOR`) or a reply
 * without `MethodOR` arrives as [DataError.ProtocolChanged]: only `MethodOR` is a refusal ([DataError.ServerMessage]). A failure AFTER the request left ([DataError.Timeout], [DataError.Offline],
 * [DataError.ServerUnavailable], a reply that cannot be read ([DataError.ProtocolChanged]), [DataError.Unknown]) is
 * AMBIGUOUS: the booking (or the cancellation) may or may not have been made. The UI must say so, must not offer an
 * automatic "Riprova" and must reread the appointments (`AppointmentRepository`) before proposing the same booking again,
 * or the donor may end up with two. ANY [DataError.NotLoggedIn] from a write, when a session existed, may be ambiguous
 * too: it means the session changed (logout, another donor) while the request ran, the answer was discarded (see
 * [SignedAccess]) and the server may have acted: reread the appointments after the next login.
 *
 * **Confirmation.** [book] and [cancel] must follow an EXPLICIT, dedicated tap of the user on a confirmation that shows a
 * summary of what will happen (donation type, place, day, time and, if any, the booking that is replaced). They are never
 * called automatically from a step of the wizard, nor when the user returns to a screen, nor to "resume" an operation.
 *
 * Privacy: slots and options hold no personal data; the results that hold the donor's bookings ([ExistingBooking],
 * [BookingConfirmation]) print a fixed marker. The text of the server stays out of every `toString()`.
 *
 * @param config the run-time switches ([DataConfig.bookingWritesEnabled]).
 * @param clock the source of "now", injectable for the tests; the app uses the system clock.
 * @param zone the zone of "today"; injectable for the tests.
 */
class BookingRepository internal constructor(
    private val access: SignedAccess,
    private val config: DataConfig,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = DataDefaults.SERVER_ZONE,
) {
    /** ONE lock for [book] and [cancel]: one change of the donor's booking at a time (Ruling T8-R13). */
    private val writeLock = Mutex()

    private fun today(): LocalDate = LocalDate.now(clock.withZone(zone))

    /**
     * Runs [block] only if no other write of this repository is running; otherwise `Failure(AlreadyInProgress)` at once,
     * with nothing read and nothing sent. `tryLock`, never `lock`: a second tap neither waits nor queues. Released in a
     * `finally`, so a failure or a cancellation does not leave the lock taken. It is called AFTER the check of the switch.
     */
    private suspend fun <T> singleWrite(block: suspend () -> DataResult<T>): DataResult<T> {
        if (!writeLock.tryLock()) return DataResult.Failure(DataError.AlreadyInProgress)
        try {
            return block()
        } finally {
            writeLock.unlock()
        }
    }

    /** The wizard calls, with the range of the days as JSON numbers (D2 of the real verification: the numbers work). */
    private fun api(signed: Signed): BookingApi = BookingApi(signed.client, sendDayRangeAsStrings = false)

    /**
     * `GetElencoTipiPrelievo`: the donation types, sorted by label. [place] is sent when the place was chosen first.
     * [replacing] is the booking being replaced (only the flag is sent). May be `Success(AlreadyExists(...))`.
     */
    suspend fun donationTypes(
        place: BookingId? = null,
        replacing: BookingTarget? = null,
        kind: BookingKind = BookingKind.DONATION,
    ): DataResult<BookingOutcome<List<BookingOption>>> = access.run { signed -> api(signed).donationTypes(signed.credentials, place, replacing, kind) }

    /** `GetElencoSediPrelievo`: the places, sorted by label. [type] is sent when the type was chosen first. */
    suspend fun places(
        type: BookingId? = null,
        replacing: BookingTarget? = null,
        kind: BookingKind = BookingKind.DONATION,
    ): DataResult<BookingOutcome<List<BookingOption>>> = access.run { signed -> api(signed).places(signed.credentials, type, replacing, kind) }

    /** `GetMesiPerDonazione`: the months with availability, in the order of the server. `StartDate` is "today" (see the class). */
    suspend fun months(choice: BookingChoice, replacing: BookingTarget? = null): DataResult<BookingOutcome<List<BookingOption>>> {
        val today = today()
        return access.run { signed -> api(signed).months(signed.credentials, choice, today, replacing) }
    }

    /** `GetSettimanePerDonazione`: the weeks of [month], in the order of the server. `StartDate` is "today" (see the class). */
    suspend fun weeks(choice: BookingChoice, month: BookingId, replacing: BookingTarget? = null): DataResult<BookingOutcome<List<BookingWeek>>> {
        val today = today()
        return access.run { signed -> api(signed).weeks(signed.credentials, choice, today, month, replacing) }
    }

    /** `GetGiorniPerDonazione`: the bookable days of [week], in the order of the server. */
    suspend fun days(choice: BookingChoice, week: BookingWeek, replacing: BookingTarget? = null): DataResult<BookingOutcome<List<BookingDay>>> =
        access.run { signed -> api(signed).days(signed.credentials, choice, week, replacing) }

    /** `GetFasceOrariePerDonazione`: the time slots of [day], in the order of the server. */
    suspend fun timeSlots(choice: BookingChoice, day: LocalDate): DataResult<BookingOutcome<List<TimeSlot>>> =
        access.run { signed -> api(signed).timeSlots(signed.credentials, choice, day) }

    /**
     * `GetPrenotazioneInfo`: the state of the existing booking [target] (usually from `Appointment.toBookingTarget()`),
     * or `Success(null)` when the server has nothing to say about it (a blank message).
     */
    suspend fun existingBooking(target: BookingTarget): DataResult<ExistingBooking?> =
        access.run { signed -> api(signed).existingBooking(signed.credentials, target) }

    /**
     * Whether the UI may offer "Cancella"/"Modifica" for [existing] ([BookingChangePolicy]): the flags of the province come
     * from the handshake in the cache (a new one only when it has expired) and "today" from the clock of this repository.
     * It sends nothing but that possible handshake, and it never cancels anything: the server checks again on [cancel].
     */
    suspend fun changeDecision(existing: ExistingBooking): DataResult<BookingChangeDecision> =
        access.run { signed -> BookingChangePolicy.evaluate(existing, signed.config, today()) }

    /**
     * `PrenotaOrario`: books [slot] of [day] for [choice]; with [replacing] the booking to replace goes too. **A write on the
     * server.** `Failure(WritesDisabled)` with [DataConfig.bookingWritesEnabled] off, with no request at all. It is never
     * retried (see the class: the outcome of a transport failure is AMBIGUOUS and the UI rereads the appointments first).
     *
     * `Success(Done(confirmation))` is a confirmed booking or a proposal ([BookingConfirmation.status]); `Success(AlreadyExists)`
     * means the donor already has a booking, nothing was booked. `Failure(AlreadyInProgress)`: another [book] or [cancel]
     * is running (see the class), nothing was sent.
     *
     * **The UI calls it only after an explicit confirmation tap**, on a screen that shows the summary (type, place, day,
     * time, replaced booking): never from a step of the wizard, never automatically on returning to the screen.
     */
    @ServerStateChange
    suspend fun book(
        choice: BookingChoice,
        day: LocalDate,
        slot: TimeSlot,
        replacing: BookingTarget? = null,
    ): DataResult<BookingOutcome<BookingConfirmation>> {
        if (!config.bookingWritesEnabled) return DataResult.Failure(DataError.WritesDisabled)
        return singleWrite { access.run { signed -> api(signed).book(signed.credentials, choice, day, slot, replacing) } }
    }

    /**
     * `CancellaPrenotazione`: cancels [target]. **A write on the server**: offer it only when [changeDecision] allows it (the
     * server checks again). `Failure(WritesDisabled)` with [DataConfig.bookingWritesEnabled] off, with no request at all.
     * Never retried (see the class); it shares the guard of [book] (`Failure(AlreadyInProgress)` while one of them runs); the
     * UI calls it only after an explicit confirmation tap that shows what is cancelled. An `Error` of the server with a `|` carries the date and the keys of the booking: it
     * comes out as `Failure(ServerMessage(null))`, with no text.
     */
    @ServerStateChange
    suspend fun cancel(target: BookingTarget): DataResult<Unit> {
        if (!config.bookingWritesEnabled) return DataResult.Failure(DataError.WritesDisabled)
        return singleWrite { access.run { signed -> api(signed).cancel(signed.credentials, target) } }
    }
}
