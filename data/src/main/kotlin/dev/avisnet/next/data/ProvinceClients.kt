package dev.avisnet.next.data

import dev.avisnet.next.protocol.AvisClient
import dev.avisnet.next.protocol.FilePort
import dev.avisnet.next.protocol.FormFiles
import dev.avisnet.next.protocol.HttpPort
import dev.avisnet.next.protocol.ProvinceServer
import dev.avisnet.next.protocol.ServerClock
import java.time.Clock
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * One [AvisClient], each with its own [ServerClock], per province server.
 *
 * Every province has its own server time, so the clocks cannot be shared: calibrating one does not
 * calibrate another. The key is the normalized root ([provinceKey]: `.../avis` and
 * `.../avis/` are the same province, and the host is not case sensitive). Thread-safe: concurrent callers for the same root get the same client.
 *
 * It adds no lock around the calls: the serialization of the calibration (a single `GetTimestamp` at a
 * time, retry included) already lives in `AvisClient`.
 *
 * `internal`: a client signs requests, so `:app` must never get one (whoever holds an `AvisClient` and the credentials can
 * send any request, a write included, with every switch off). Only `DataLayer` builds it.
 *
 * @param clock the device clock the [ServerClock]s read (injectable for the tests).
 */
internal class ProvinceClients(
    private val http: HttpPort,
    private val locale: () -> String = { DataDefaults.LOCALE },
    private val clock: Clock = Clock.systemDefaultZone(),
    private val files: FilePort? = null,
) {
    private val clients = ConcurrentHashMap<String, AvisClient>()

    /**
     * @throws IllegalArgumentException if [webServiceRoot] is blank (from `ProvinceServer`).
     */
    fun clientFor(webServiceRoot: String): AvisClient {
        val server = ProvinceServer(webServiceRoot)
        return clients.computeIfAbsent(provinceKey(webServiceRoot)) {
            AvisClient(server, http, ServerClock(now = { clock.instant() }, zone = clock.zone), locale)
        }
    }


    fun formsFor(webServiceRoot: String): FormFiles? = files?.let { FormFiles(ProvinceServer(webServiceRoot), it) }

    internal fun clientCount(): Int = clients.size
}

/**
 * The key of a province in the in-memory caches: `ProvinceServer.serverRoot` (trimmed, with the trailing slash) with
 * the scheme and the host in lower case (they are not case sensitive); the path is kept as it is (it is).
 * Shared by [ProvinceClients] and `ProvinceRepository`, so that the same root written with another case in the
 * host, or with a trailing slash, is one province everywhere.
 *
 * @throws IllegalArgumentException if [webServiceRoot] is blank (from `ProvinceServer`).
 */
internal fun provinceKey(webServiceRoot: String): String {
    val serverRoot = ProvinceServer(webServiceRoot).serverRoot
    val authorityStart = serverRoot.indexOf("://").takeIf { it >= 0 }?.plus(3) ?: return serverRoot
    val pathStart = serverRoot.indexOf('/', authorityStart).takeIf { it >= 0 } ?: serverRoot.length
    return serverRoot.substring(0, pathStart).lowercase(Locale.ROOT) + serverRoot.substring(pathStart)
}
