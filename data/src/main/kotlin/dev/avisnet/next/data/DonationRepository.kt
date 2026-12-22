package dev.avisnet.next.data

import dev.avisnet.next.protocol.Donation
import dev.avisnet.next.protocol.DonationsApi
import dev.avisnet.next.protocol.RecordKey

/**
 * One page of the donor's donations: the [items] downloaded, in the order of the server (`Data DESC`: the most recent
 * first), and the [total] the server says there are. [remaining] is how many were not downloaded.
 *
 * Donations hold dates, places and keys of the donor: [toString] is `"DonationPage(***)"`.
 */
class DonationPage(val items: List<Donation>, val total: Int) {
    /** How many donations of [total] are not in [items]; never negative (the count and the list are two requests). */
    val remaining: Int get() = (total - items.size).coerceAtLeast(0)

    override fun toString(): String = "DonationPage(***)"
}

/**
 * The donor's donations. Reading only: it uses the saved session through [SignedAccess] and never logs in or touches the
 * session. The constructor is `internal` (see [DonorRepository]). No cache, no "load more" of its own: the UI asks for a
 * bigger page (the step of the legacy is [DonationsApi.DEFAULT_PAGE_SIZE]).
 *
 * Every failure is a [DataError] (see [dataCall]); cancellation is never turned into a result.
 */
class DonationRepository internal constructor(private val access: SignedAccess) {
    /**
     * A page: `GetEntitiesCount` then `GetEntities` (sequential), in the order of the server, which is `Data DESC`:
     * nothing is re-sorted (the most recent first is what the screen wants). If the count works and the list fails the
     * result is the failure: there is no partial page. The list is asked even when the count is 0.
     *
     * @param maxRows how many rows to ask for, at most [MAX_PAGE_ROWS]; the UI stops offering "load more" when it has that many.
     * @throws IllegalArgumentException if [maxRows] is not positive or above [MAX_PAGE_ROWS]; nothing is sent (a programming
     * error of the caller, not a [DataError]; the message is fixed, it never repeats the value).
     */
    suspend fun page(maxRows: Int = DonationsApi.DEFAULT_PAGE_SIZE): DataResult<DonationPage> {
        require(maxRows > 0) { "maxRows must be positive" }
        require(maxRows <= MAX_PAGE_ROWS) { "maxRows is above the maximum" }
        return access.run { signed ->
            val api = DonationsApi(signed.client)
            val total = api.count(signed.credentials)
            val items = api.list(signed.credentials, maxRows)
            DonationPage(items, total)
        }
    }

    /** The last donation (`SoloUltimo` 1), or `Success(null)` when the donor has none. One request. */
    suspend fun latest(): DataResult<Donation?> = access.run { signed -> DonationsApi(signed.client).latest(signed.credentials) }

    /** The donation with [key] (the key of the donation, not of the donor), or `Success(null)` when it is not found. One request. */
    suspend fun detail(key: RecordKey): DataResult<Donation?> =
        access.run { signed -> DonationsApi(signed.client).detail(signed.credentials, key) }
}
