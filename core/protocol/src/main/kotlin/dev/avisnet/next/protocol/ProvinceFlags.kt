package dev.avisnet.next.protocol

// Minimal accessors over the flags of [ProvinceConfig] (a `Map<String, String>`: every payload value
// arrives as text, a numeric flag `1` as "1"). The typing of the whole payload (menus, texts) is out of
// scope for this part.

/** `true` if the flag [name] is `"1"` or `"true"` (any case) after `trim`; absent or anything else is `false`. */
fun ProvinceConfig.isFlagOn(name: String): Boolean {
    val value = flag(name)?.trim() ?: return false
    return value == "1" || value.equals("true", ignoreCase = true)
}

/** The flag [name] as an integer (trimmed); `null` if absent or not an integer. */
fun ProvinceConfig.intFlag(name: String): Int? = flag(name)?.trim()?.toIntOrNull()

/**
 * The flag [name] as a text to show (trimmed, never altered otherwise); `null` if absent, blank,
 * `null`/`undefined` or the "Nessun valore" placeholder.
 */
fun ProvinceConfig.textFlag(name: String): String? = flag(name)?.trim()?.takeIf { isValued(it) }
