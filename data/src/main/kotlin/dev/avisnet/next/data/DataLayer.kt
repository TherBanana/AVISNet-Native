package dev.avisnet.next.data

import dev.avisnet.next.protocol.FilePort
import dev.avisnet.next.protocol.HttpPort
import java.time.Clock

/**
 * The root of composition of `:data`, WITHOUT dependency injection (choosing Hilt, Koin or none is up to `:app`). It builds
 * ONE set of collaborators and hands the repositories out:
 *
 * - one [ProvinceClients] (one `AvisClient` and one clock calibration per province), one [SessionManager] over
 *   [sessionStore], one [ProvinceRepository] (one handshake cache) and one `SignedAccess`, shared by EVERY repository: the
 *   login and the reads see the same session and the same handshake, and a province's clock is calibrated once;
 * - one [AuthRepository], hence ONE guard of the access operations (a double tap on "Accedi" or "Invia PIN" is one request).
 *   Its constructor is `internal`: `:app` cannot build a second one, and so cannot have two guards.
 *
 * **One instance per process.** Two layers over the same store would have two session managers that do not know about
 * each other (a login in one would be invisible to the other), two handshake caches and, above all, two sets of write
 * guards (two taps on "Prenota" through two layers would both go out). `:app` creates it once (the application class) and
 * keeps it. This is DOCUMENTED, NOT ENFORCED: nothing here stops a second `DataLayer`.
 *
 * **What `:app` can reach.** Only the repositories, and what they return. The session manager, the clients registry and the
 * signed access are `internal` classes; the constructors of the repositories are `internal`; `AuthRepository.currentSession`
 * returns a [SessionInfo] (the province, no credentials). So the PUBLIC SURFACE of the layer (this class, the repositories and
 * everything they return) never hands out the `saltedPassword` nor an `AvisClient`, and offers no way to sign a request: the
 * path "`currentSession()`, then `BookingApi(...)` by hand" does not compile. That is what the layer guarantees, and a
 * reflection guard (`PublicSurfaceTest`) and a source guard (`TestHygieneTest`) check it. It is protection against ACCIDENTS,
 * not a barrier against code written on purpose:
 * - the [SessionStore] that `:app` implements DOES hold the credentials (it is the one that serializes and encrypts them:
 *   [Session] and `Credentials` are public only for that), so code of `:app` that reads them there can use them;
 * - `:core:protocol` is an `api` dependency: code that builds an `AvisClient` and a `BookingApi` by itself, from those credentials,
 *   can sign a write with every switch off (it needs `@OptIn(ServerStateChange::class)` on purpose, but nothing else);
 * - `internal` is a rule of the compiler: `@file:Suppress("INVISIBLE_REFERENCE")` gets past it.
 * So the review of `:app` (and a guard over its sources) must forbid, outside its store: reading `Session.credentials`,
 * building `AvisClient`, `BookingApi`, `NotificationsApi` or `LanguageApi`, and suppressing `INVISIBLE_MEMBER` /
 * `INVISIBLE_REFERENCE`. The writes of [booking] and [devices] are off unless [config] switches them on
 * (`bookingWritesEnabled`, `deviceRegistrationEnabled`, both off by default), and need `@OptIn(ServerStateChange::class)`.
 *
 * @param config what `:app` injects: tracker URL, installed version, the two write switches, the handshake lifetime.
 * @param http the transport; `:app` passes the `OkHttpHttpPort` (the tests a fake).
 * @param sessionStore where the session is saved (the encrypted one of `:app`; `InMemorySessionStore` for a first version).
 * @param clock the source of "now" for the whole layer (the clock of the servers, the lifetime of the caches, "today"); the
 * app uses the system clock. Only its INSTANT matters for "today", which is the date in Rome.
 * @param files the transport of the forms; the `OkHttpHttpPort` is both.
 */
class DataLayer(
    config: DataConfig,
    http: HttpPort,
    sessionStore: SessionStore,
    clock: Clock = Clock.systemDefaultZone(),
    files: FilePort? = http as? FilePort,
) {
    private val clients = ProvinceClients(http, clock = clock, files = files)
    private val sessions = SessionManager(sessionStore)

    /** The tracker, the handshake of a province and its blocking rules. */
    val provinces: ProvinceRepository = ProvinceRepository(http, clients, config, clock)

    private val access = SignedAccess(sessions, provinces, clients)

    /** Request of a PIN, login, logout and the current session. */
    val auth: AuthRepository = AuthRepository(provinces, clients, sessions)

    /** The Tesserino. */
    val donor: DonorRepository = DonorRepository(access)

    /** The appointments. */
    val appointments: AppointmentRepository = AppointmentRepository(access, clock)

    /** The donations. */
    val donations: DonationRepository = DonationRepository(access)

    /** The exams with a result. */
    val exams: ExamRepository = ExamRepository(access)

    /** Suspensions, merits, section, and which pages the province shows. */
    val membership: MembershipRepository = MembershipRepository(access, clock)

    /** The forms of the province. */
    val forms: FormRepository = FormRepository(access)

    /** The recent notifications. */
    val notifications: NotificationRepository = NotificationRepository(access, clock)

    /** The booking wizard and its writes (`book`, `cancel`, behind `bookingWritesEnabled`). */
    val booking: BookingRepository = BookingRepository(access, config, clock)

    /** The changes to the personal choices and to the availability (behind `choiceWritesEnabled`). */
    val choices: ChoiceRepository = ChoiceRepository(access, config)

    /** The registration of the push token (behind `deviceRegistrationEnabled`). */
    val devices: DeviceRepository = DeviceRepository(access, config)
}
