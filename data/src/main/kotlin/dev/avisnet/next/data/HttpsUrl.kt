package dev.avisnet.next.data

private const val HTTPS_PREFIX = "https://"

/**
 * Whether [text] (trimmed) is an absolute `https` URL with a host and no `userInfo`.
 *
 * Shared by the values that decide where credentials are sent ([SelectedProvince], [DataConfig]): the
 * host comes from a remote file (the tracker), so a plain `http` value must never get through. The
 * transport refuses it anyway (defence in depth). It is a shape check, not a full URL parser.
 */
internal fun isHttpsUrl(text: String): Boolean {
    val trimmed = text.trim()
    if (!trimmed.startsWith(HTTPS_PREFIX, ignoreCase = true)) return false
    val rest = trimmed.substring(HTTPS_PREFIX.length)
    if (rest.isEmpty() || rest.any { it.isWhitespace() }) return false
    val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
    return authority.isNotEmpty() && '@' !in authority && authority.first() != ':'
}
