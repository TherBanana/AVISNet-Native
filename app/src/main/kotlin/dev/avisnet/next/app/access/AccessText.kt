package dev.avisnet.next.app.access

import dev.avisnet.next.protocol.Contact
import dev.avisnet.next.protocol.Province
import dev.avisnet.next.protocol.ProvinceConfig
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.text.Collator
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

// Funzioni pure dell'accesso: ricerca, contatto, data di nascita, informativa.

private val marks = Regex("\\p{Mn}+")

private fun fold(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").replace('’', '\'').lowercase(Locale.ROOT)

/** Se [text] contiene [query]; maiuscole e accenti non contano, una ricerca vuota trova tutto. */
internal fun matches(text: String, query: String): Boolean = fold(query.trim()) in fold(text)

/** Le province che contengono [query] (maiuscole e accenti non contano), in ordine alfabetico italiano. */
internal fun searchProvinces(all: List<Province>, query: String): List<Province> {
    val order = Collator.getInstance(Locale.ITALY)
    return all.filter { matches(it.name, query) }.sortedWith { a, b -> order.compare(a.name, b.name) }
}

/** Dove la provincia sa mandare il PIN. */
internal class Channels(val sms: Boolean, val email: Boolean)

internal fun channels(config: ProvinceConfig?): Channels {
    val sms = config?.flag("provinceAllowsSMS")?.trim() != "0"
    val email = config?.flag("provinceAllowsEMail")?.trim() != "0"
    // Entrambi vietati chiuderebbe fuori tutti: e' un errore di configurazione, decide il server.
    return if (sms || email) Channels(sms, email) else Channels(sms = true, email = true)
}

private val phoneNoise = Regex("[\\s\\u00A0\\-‐-―.()/]")
private val phoneShape = Regex("\\+?[0-9]{6,15}")
private val emailShape = Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")

internal fun toContact(raw: String): Contact =
    if ('@' in raw) Contact.Email(raw.trim()) else Contact.Phone(raw.replace(phoneNoise, ""))

internal fun contactError(raw: String, allowed: Channels): FieldError? {
    if (raw.isBlank()) return FieldError.CONTACT_MISSING
    return when (val contact = toContact(raw)) {
        is Contact.Email -> when {
            !allowed.email -> FieldError.USE_PHONE
            !emailShape.matches(contact.address) -> FieldError.EMAIL_INVALID
            else -> null
        }
        is Contact.Phone -> when {
            !allowed.sms -> FieldError.USE_EMAIL
            !phoneShape.matches(contact.number) -> FieldError.PHONE_INVALID
            else -> null
        }
    }
}

/** La data scritta come cifre `ggmmaaaa`: `null` se non esiste, e' futura o e' prima del 1900. */
internal fun birthDate(digits: String, today: LocalDate): LocalDate? {
    if (digits.length != 8 || !digits.all { it in '0'..'9' }) return null
    val date = try {
        LocalDate.of(digits.substring(4).toInt(), digits.substring(2, 4).toInt(), digits.substring(0, 2).toInt())
    } catch (_: DateTimeException) {
        return null
    }
    return date.takeIf { it.year >= 1900 && !it.isAfter(today) }
}

private const val MAX_STATEMENT = 100_000
private val hidden = Regex("<!--.*?-->|<(script|style)\\b.*?</\\1\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val spaces = Regex("\\s+")
private val listItem = Regex("<li\\b[^<>]*>", RegexOption.IGNORE_CASE)
private val block = Regex("</?(p|div|br|h[1-6]|ul|ol|table|tr)\\b[^<>]*>", RegexOption.IGNORE_CASE)
private val tag = Regex("<[/!]?[a-zA-Z][^<>]*>")
private val entity = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
private val blankLines = Regex("\n{3,}")
private val entities = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "agrave" to "à", "egrave" to "è", "eacute" to "é", "igrave" to "ì", "ograve" to "ò", "ugrave" to "ù",
    "Agrave" to "À", "Egrave" to "È", "Eacute" to "É", "Igrave" to "Ì", "Ograve" to "Ò", "Ugrave" to "Ù",
    "rsquo" to "’", "lsquo" to "‘", "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»",
    "ndash" to "–", "mdash" to "—", "hellip" to "…", "euro" to "€", "deg" to "°",
)

/** L'informativa della provincia (HTML percent-encoded, non fidato) ridotta a testo semplice. */
internal fun privacyText(raw: String): String {
    var text = percentDecode(raw.take(MAX_STATEMENT))
    text = text.replace(hidden, " ").replace(spaces, " ")
    text = text.replace(listItem, "\n• ").replace(block, "\n").replace(tag, "")
    text = entity.replace(text) { decodeEntity(it.groupValues[1]) ?: it.value }
    return text.lines().joinToString("\n") { it.trim() }.replace(blankLines, "\n\n").trim()
}

private fun decodeEntity(name: String): String? {
    if (!name.startsWith("#")) return entities[name]
    val hex = name[1] == 'x' || name[1] == 'X'
    val code = name.substring(if (hex) 2 else 1).toIntOrNull(if (hex) 16 else 10) ?: return null
    return if (Character.isValidCodePoint(code) && code > 0) String(Character.toChars(code)) else null
}

/** Come `decodeURIComponent` ma tollerante: un `%` non valido resta com'e' e il `+` non e' uno spazio. */
private fun percentDecode(text: String): String {
    val out = StringBuilder(text.length)
    val bytes = java.io.ByteArrayOutputStream()
    fun flush() {
        if (bytes.size() == 0) return
        val run = bytes.toByteArray()
        out.append(
            try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(run)).toString()
            } catch (_: CharacterCodingException) {
                String(run, Charsets.ISO_8859_1)
            },
        )
        bytes.reset()
    }
    var i = 0
    while (i < text.length) {
        val high = if (text[i] == '%' && i + 2 < text.length) Character.digit(text[i + 1], 16) else -1
        val low = if (high >= 0) Character.digit(text[i + 2], 16) else -1
        if (low >= 0) {
            bytes.write(high * 16 + low)
            i += 3
        } else {
            flush()
            out.append(text[i])
            i++
        }
    }
    flush()
    return out.toString()
}
