package dev.avisnet.next.data

/** Longest text of the server that we pass on (a `TextView` with megabytes is an ANR; real texts are a few lines). */
private const val MAX_SERVER_TEXT = 500

/**
 * A text written by the server, as we hand it to the UI: trimmed, blank is `null` ("no text"), at most
 * [MAX_SERVER_TEXT] characters (never cutting a surrogate pair in half). It is PLAIN text from an untrusted
 * source (the answer of the server or the tracker file): it is not interpreted here in any way (no HTML is removed,
 * decoded or kept on purpose), and the UI must show it as text, never as HTML.
 *
 * Every text of the server that becomes part of a [DataError] goes through here (a guard test checks the sources):
 * [DataError.ServerMessage], [DataError.LoginRejected] and [DataError.SessionExpired] in [dataCall], and
 * [DataError.ServiceOutage] and [DataError.AppBlocked] in `ProvinceRepository`.
 */
internal fun String?.toDisplayText(): String? {
    val text = this?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (text.length <= MAX_SERVER_TEXT) return text
    val cut = if (text[MAX_SERVER_TEXT - 1].isHighSurrogate()) MAX_SERVER_TEXT - 1 else MAX_SERVER_TEXT
    return text.substring(0, cut)
}
