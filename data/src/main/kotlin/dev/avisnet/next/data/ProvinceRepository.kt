package dev.avisnet.next.data

import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceConfig
import dev.avisnet.next.protocol.TrackerInfo
import dev.avisnet.next.protocol.TrackerParser
import dev.avisnet.next.protocol.intFlag
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The tracker that passed the global rules (the service is up, the app is not blocked, the installed
 * version is not below the minimum). Nothing in it is personal data, but the messages of the server stay
 * out of [toString]: only the number of provinces is printed.
 *
 * @property updateSuggested the tracker suggests a version newer than the installed one (it does not block).
 */
data class TrackerSnapshot(val info: TrackerInfo, val updateSuggested: Boolean) {
    override fun toString(): String = "TrackerSnapshot(provinces=${info.provinces.size})"
}

/**
 * The tracker (which provinces exist, whether the service and the app are usable) and the handshake of a
 * province (its configuration and whether it is enabled), with the blocking rules and a cache IN MEMORY only.
 *
 * - Cache: the tracker and each province's handshake live in memory for [DataConfig.handshakeMaxAge] (1 hour by
 *   default), measured with the injected [clock]; `forceRefresh` bypasses it. Nothing is written to disk. A
 *   device clock that goes back makes the entry invalid (a negative age is never fresh).
 * - Single flight: callers that arrive while a request is running do not start another one. They wait for it
 *   and take its result, a failure included (a failure is not cached, but the callers that were already waiting
 *   do not each repeat a request that has just failed: on an outage the last of them would wait minutes).
 *   A call made after the request has finished is a new attempt. A request cancelled with its caller is not a
 *   result: the next waiter makes its own.
 * - What is cached: only what is stable. A tracker with an outage or a blocked app, a handshake that is not
 *   enabled, and every failure are NOT cached, so that a recovery or a restored license is seen on the next
 *   call. An update requirement does not change by asking again: it is cached like any valid answer.
 * - Nothing here needs a session or the PIN; nothing is logged.
 *
 * The constructor is `internal` (see [DonorRepository]): it takes the registry of clients, which `:app` must never hold, so
 * only `DataLayer` builds it. The class itself is public because `DataLayer.provinces` hands it out.
 *
 * Every failure is a [DataError] (see [dataCall]); cancellation is never turned into a result.
 */
class ProvinceRepository internal constructor(
    private val http: HttpPort,
    private val clients: ProvinceClients,
    private val config: DataConfig,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val trackerCache = SingleFlightCache<TrackerInfo>(clock, config.handshakeMaxAge)
    private val configCaches = ConcurrentHashMap<String, SingleFlightCache<ProvinceConfig>>()

    /**
     * The tracker. `GET <trackerLocation>?ts=<clock.millis()>` (the cache-buster; `&ts=` when the location has a
     * query already; the debt of part 2), parsed by `TrackerParser`. Rules applied after the parsing, in this
     * order: `trackerStatus != 1` is [DataError.ServiceOutage]; `appStatus != 1` is [DataError.AppBlocked]; a
     * minimum version above the installed one is [DataError.UpdateRequired]; otherwise a success, with
     * [TrackerSnapshot.updateSuggested] when a newer version is suggested. The rules run on every call, cached
     * document included.
     *
     * A document that is not valid is [DataError.ProtocolChanged]; transport failures are the usual ones.
     *
     * The texts of [DataError.ServiceOutage] and [DataError.AppBlocked] are trimmed, `null` when blank and capped at
     * 500 characters; they stay PLAIN text from an untrusted file: `:app` must show them as text (never `Html.fromHtml`,
     * never a `WebView`) and must not log them.
     *
     * Only an outcome that is cached (service up, app enabled; an update requirement included) is remembered. A
     * "Retry" on a blocking screen should pass `forceRefresh = true`: without it a cached update requirement keeps
     * answering for up to `handshakeMaxAge`.
     */
    suspend fun tracker(forceRefresh: Boolean = false): DataResult<TrackerSnapshot> =
        trackerCache.get(forceRefresh, cacheable = { it.isRoutingAvailable && it.isAppEnabled }) {
            dataCall { TrackerParser.parse(http.get(trackerUrl())) }
        }.flatMap { trackerVerdict(it) }

    /**
     * The donor picked [province] from the tracker list: checks it and does a FRESH handshake (it bypasses the
     * cache, which it then refreshes).
     *
     * - License 2 is [DataError.ProvinceDisabled] `NOT_ENROLLED_MOBILE` and license 3 `NOT_ENROLLED_SOFTWARE`,
     *   with no request (as the legacy does). 0 (absent) and 1 go on: the real gate is the handshake. The license
     *   is the one of the CHOSEN province (the legacy read `provinces[0]`).
     * - The entry comes from a remote file: if it cannot become a [SelectedProvince] (a root that is not `https`,
     *   a blank id, user information in the URL) the result is [DataError.ProtocolChanged] and no request is
     *   made: the tracker is not what the protocol promises. The raw exception never leaves.
     */
    suspend fun select(province: Province): DataResult<ProvinceConfig> {
        when (province.licenseStatus) {
            LICENSE_NOT_ENROLLED_MOBILE ->
                return DataResult.Failure(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.NOT_ENROLLED_MOBILE))
            LICENSE_NOT_ENROLLED_SOFTWARE ->
                return DataResult.Failure(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.NOT_ENROLLED_SOFTWARE))
        }
        val selected = try {
            province.toSelected()
        } catch (_: IllegalArgumentException) {
            // Fixed outcome, nothing of the message: the entry is the server's data.
            return DataResult.Failure(DataError.ProtocolChanged)
        }
        return config(selected, forceRefresh = true)
    }

    /**
     * The configuration of [province] (the NOT localized handshake: the v1 app is `it-IT` only and
     * `AllowUserLanguageSelection` is ignored). Cached per normalized root for `handshakeMaxAge`.
     *
     * - `provinceStatus != 1` is [DataError.ProvinceDisabled] `SERVICE_DISABLED` and is not cached.
     * - The minimum version is the MAX between the `AppMinimumVersion` flag (absent, `-1` or not numeric: none)
     *   and the minimum of the tracker copy in the cache, but only while that copy is FRESH (an expired copy, or one
     *   that showed an outage or a blocked app, counts for nothing: a provider that corrects a wrong minimum must not
     *   leave the user blocked); above the installed version it is [DataError.UpdateRequired] with that maximum.
     *   `config()` never loads the tracker by itself. The verdict is recomputed on every call.
     *   The suggested version of the handshake is not read here (it is a flag of the returned [ProvinceConfig]).
     * - `BaseOperationReply` failed: [DataError.ServerMessage].
     */
    suspend fun config(province: SelectedProvince, forceRefresh: Boolean = false): DataResult<ProvinceConfig> {
        val cache = configCaches.computeIfAbsent(provinceKey(province.webServiceRoot)) {
            SingleFlightCache(clock, config.handshakeMaxAge)
        }
        return cache.get(forceRefresh, cacheable = { it.isEnabled }) {
            dataCall { clients.clientFor(province.webServiceRoot).handshake() }
        }.flatMap { configVerdict(it) }
    }

    /**
     * Empties the caches (tracker, every handshake, the remembered minimum version) and makes a load that is in flight at
     * this moment drop its answer. It is an explicit RESET, not part of any flow: the logout does NOT need it (the caches hold
     * nothing personal; see [AuthRepository.logout]), nor does a change of province (the handshake is cached per province),
     * and a "Riprova" after a block uses `forceRefresh = true` on [config] / [tracker]. Nothing in the layer calls it.
     */
    fun invalidate() {
        trackerCache.invalidate()
        configCaches.values.forEach { it.invalidate() }
    }

    private fun trackerUrl(): String = withCacheBuster(config.trackerLocation.trim(), clock.millis())

    private fun trackerVerdict(info: TrackerInfo): DataResult<TrackerSnapshot> {
        if (!info.isRoutingAvailable) return DataResult.Failure(DataError.ServiceOutage(info.trackerMessage.toDisplayText()))
        if (!info.isAppEnabled) return DataResult.Failure(DataError.AppBlocked(info.appMessage.toDisplayText()))
        val minimum = info.appMinimumVersion
        if (minimum != null && minimum > config.installedAppVersion) {
            return DataResult.Failure(DataError.UpdateRequired(minimum))
        }
        val suggested = info.appSuggestedVersion
        return DataResult.Success(TrackerSnapshot(info, updateSuggested = suggested != null && suggested > config.installedAppVersion))
    }

    private fun configVerdict(province: ProvinceConfig): DataResult<ProvinceConfig> {
        if (!province.isEnabled) {
            return DataResult.Failure(DataError.ProvinceDisabled(DataError.ProvinceDisabled.Reason.SERVICE_DISABLED))
        }
        val minimum = maxOf(province.intFlag("AppMinimumVersion") ?: NO_VERSION, trackerCache.freshValue()?.appMinimumVersion ?: NO_VERSION)
        if (minimum > config.installedAppVersion) return DataResult.Failure(DataError.UpdateRequired(minimum))
        return DataResult.Success(province)
    }

    private companion object {
        const val LICENSE_NOT_ENROLLED_MOBILE = 2
        const val LICENSE_NOT_ENROLLED_SOFTWARE = 3
        const val NO_VERSION = -1

        /**
         * Adds `ts=<millis>` to [location]: `?ts=` or, if there is a query already, `&ts=`. It goes BEFORE a
         * fragment (the server never sees a fragment, the buster would be lost).
         */
        fun withCacheBuster(location: String, millis: Long): String {
            val hash = location.indexOf('#')
            val base = if (hash < 0) location else location.substring(0, hash)
            val fragment = if (hash < 0) "" else location.substring(hash)
            val separator = when {
                '?' !in base -> "?"
                base.endsWith('?') || base.endsWith('&') -> ""
                else -> "&"
            }
            return "$base${separator}ts=$millis$fragment"
        }
    }
}

/**
 * A value that is loaded by one caller at a time and kept in memory for [maxAge]: the building block of the
 * tracker and of each province's handshake.
 *
 * - One [Mutex] serializes the loads and the freshness check is made INSIDE it, so ten concurrent callers
 *   cause one request (and the mutation "no lock" is caught by the concurrency tests).
 * - A caller that waited for the lock while another one was loading takes the result of that attempt (see
 *   [attempts]), success or failure; it does not repeat it. It does so only if the attempt belongs to the
 *   current [epoch]: a caller that arrives after [invalidate] never takes an answer that started before it.
 * - Only a success the caller says is [get]'s `cacheable` is stored. A success that is not cacheable (an
 *   outage, a disabled province) drops the entry: the new truth replaces the old one. A failure leaves the
 *   entry as it is. A load cancelled with its caller changes nothing and is not an attempt.
 * - [invalidate] bumps the [epoch], drops the entry and forgets the last attempt. A load that was already
 *   running still returns its answer to its caller, but the answer is not cached and is not shared.
 *
 * The state (entry, epoch, last attempt) is guarded by [state], in sections that never suspend: the check of
 * the epoch and the write into the cache are one step, so an [invalidate] cannot land between them.
 */
internal class SingleFlightCache<T : Any>(private val clock: Clock, private val maxAge: Duration) {
    private class Entry<T>(val value: T, val storedAt: Instant)

    private class Attempt<T>(val epoch: Long, val result: DataResult<T>)

    private val lock = Mutex()
    private val state = Any()

    // Guarded by [state].
    private var entry: Entry<T>? = null
    private var epoch = 0L
    private var lastAttempt: Attempt<T>? = null

    // Completed attempts (success or failure, never a cancelled one). Written under [state], read without it.
    @Volatile
    private var attempts = 0L

    /**
     * The value of the cache entry if it is FRESH (same rule as [get]); `null` if there is none, it has
     * expired or it was dropped. An expired copy is not "the last known": it is nothing.
     */
    fun freshValue(): T? = synchronized(state) { entry?.takeIf { isFresh(it) }?.value }

    fun invalidate() {
        synchronized(state) {
            epoch += 1
            entry = null
            lastAttempt = null
        }
    }

    suspend fun get(forceRefresh: Boolean, cacheable: (T) -> Boolean, load: suspend () -> DataResult<T>): DataResult<T> {
        val seen = attempts
        return lock.withLock {
            var epochAtStart = 0L
            val shortcut = synchronized(state) {
                val cached = entry
                val joined = lastAttempt
                epochAtStart = epoch
                when {
                    !forceRefresh && cached != null && isFresh(cached) -> DataResult.Success(cached.value)
                    attempts != seen && joined != null && joined.epoch == epoch -> joined.result
                    else -> null
                }
            }
            if (shortcut != null) return@withLock shortcut
            val result = load()
            // The caller's predicate runs outside the guarded section (it is arbitrary code); the epoch check
            // inside it then discards the write if an invalidate() happened meanwhile, even from the predicate.
            val keep = result is DataResult.Success && cacheable(result.value)
            synchronized(state) {
                attempts += 1
                lastAttempt = Attempt(epochAtStart, result)
                if (epoch == epochAtStart) store(result, keep)
            }
            result
        }
    }

    private fun store(result: DataResult<T>, keep: Boolean) {
        if (result !is DataResult.Success) return
        entry = if (keep) Entry(result.value, clock.instant()) else null
    }

    private fun isFresh(cached: Entry<T>): Boolean {
        val age = Duration.between(cached.storedAt, clock.instant())
        return !age.isNegative && age < maxAge
    }
}
