package dev.avisnet.next.data

import java.time.ZoneId

/**
 * The most rows a repository accepts in one request (`maxRows`). Why 100: a real list (appointments, donations,
 * notifications) is far shorter, the legacy "load more" grows by 10, and the `total` that tells the UI how much to ask for
 * comes from a third-party server: a repository does not send `MaxRows = 2147483647` because a reply said so. A bigger
 * `maxRows` is a programming error (`IllegalArgumentException` with a fixed message, nothing sent): the UI stops offering
 * "load more" when it has [MAX_PAGE_ROWS] rows.
 */
const val MAX_PAGE_ROWS = 100

/** Constants shared by the data layer. */
internal object DataDefaults {
    /** The v1 app is Italian only (AVIS is used only in Italy): the locale is fixed, not configurable. */
    const val LOCALE = "it-IT"

    /**
     * The zone of "today" for appointments and notifications: the dates of the server (`DataXCG`, ...) are wall-clock
     * values of the province server, assumed to be Italian time (D8, unverified), and the app is used only in Italy. It does
     * not depend on the zone of the device: a phone set to another zone must not move "today" by a day.
     */
    val SERVER_ZONE: ZoneId = ZoneId.of("Europe/Rome")
}
