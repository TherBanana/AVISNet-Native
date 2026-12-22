package dev.avisnet.next.app.card

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val longDate = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ITALY)
private val dayMonth = DateTimeFormatter.ofPattern("d MMMM", Locale.ITALY)
private val hourMinute = DateTimeFormatter.ofPattern("H:mm", Locale.ITALY)

internal fun LocalDate.long(): String = format(longDate)
internal fun LocalDate.dayAndMonth(): String = format(dayMonth)
internal fun java.time.LocalTime.short(): String = format(hourMinute)
internal fun today(): LocalDate = LocalDate.now(ZoneId.of("Europe/Rome"))

/** Il server puo' scrivere tutto maiuscolo (o minuscolo); un testo gia' misto si lascia com'e'. */
private fun String.isFlat() = this == uppercase(Locale.ITALY) || this == lowercase(Locale.ITALY)

private val particles = setOf("di", "del", "dello", "della", "dei", "degli", "delle", "e", "in", "il", "la", "da", "per")

/** "DE LUCA" -> "De Luca", "D'ANGELO" -> "D'Angelo". Con [keepParticles] (sezioni, luoghi) "di", "della"... restano minuscole. */
internal fun String.titleCased(keepParticles: Boolean = false): String {
    if (!isFlat()) return this
    val lower = lowercase(Locale.ITALY)
    val out = StringBuilder(lower)
    var start = true
    for (i in lower.indices) {
        val c = lower[i]
        if (start && c.isLetter()) {
            val word = lower.substring(i).takeWhile { it.isLetter() }
            if (!keepParticles || i == 0 || word !in particles) out[i] = c.titlecaseChar()
        }
        start = c == ' ' || c == '-' || c == '\'' || c == '’' || c == '.' || c == '/' || c == '('
    }
    return out.toString()
}

/** "SOCIO DONATORE" -> "Socio donatore". */
internal fun String.sentenceCased(): String =
    if (!isFlat()) this else lowercase(Locale.ITALY).replaceFirstChar { it.titlecase(Locale.ITALY) }

/** Per un'attivita' in mezzo a una frase: "Sangue intero" -> "sangue intero", "ECG" resta. */
internal fun String.midSentence(): String = when {
    length > 3 && this == uppercase(Locale.ITALY) -> lowercase(Locale.ITALY)
    getOrNull(1)?.isUpperCase() == true -> this
    else -> replaceFirstChar { it.lowercase(Locale.ITALY) }
}

/** Un nome composto lungo va su due righe, divise allo spazio piu' vicino a meta'. */
internal fun nameLines(name: String): List<String> {
    if (name.length <= 14) return listOf(name)
    val cut = name.indices.filter { name[it] == ' ' }.minByOrNull { kotlin.math.abs(it * 2 - name.length) } ?: return listOf(name)
    return listOf(name.substring(0, cut), name.substring(cut + 1))
}

internal fun initials(first: String?, last: String?): String =
    listOfNotNull(first, last).mapNotNull { it.trim().firstOrNull()?.uppercase() }.joinToString("")

/** Il gruppo sanguigno gia' ripulito: [positive] e' `null` se il server non l'ha detto in modo riconoscibile. */
internal class Blood(private val group: String, private val positive: Boolean?) {
    /** "0+", "AB−" (con il segno meno tipografico). */
    val short = group + when (positive) { true -> "+"; false -> "−"; null -> "" }

    /** "0 Rh positivo". */
    val long = group + when (positive) { true -> " Rh positivo"; false -> " Rh negativo"; null -> "" }

    /** A parole, per la sintesi vocale: "zero positivo". */
    val spoken = (if (group == "0") "zero" else group) + when (positive) { true -> " positivo"; false -> " negativo"; null -> "" }

    override fun toString(): String = "Blood(***)"
}

private val rhSuffix = Regex("""\s*(?:RH\s*)?(\+|-|−|POS\w*|NEG\w*)$""")

private fun rhSign(text: String?): Boolean? {
    val t = text?.trim()?.uppercase(Locale.ITALY)?.removePrefix("RH")?.trim()?.removePrefix("FATTORE")?.trim() ?: return null
    return when {
        t == "+" || t.startsWith("POS") -> true
        t == "-" || t == "−" || t.startsWith("NEG") -> false
        else -> null
    }
}

/** Il formato vero dell'Rh non e' noto, e il gruppo potrebbe gia' contenerlo: `null` se manca il gruppo. */
internal fun bloodOf(group: String?, rh: String?): Blood? {
    var name = group?.trim()?.uppercase(Locale.ITALY)?.takeIf { it.isNotEmpty() } ?: return null
    val inside = rhSuffix.find(name)
    if (inside != null) name = name.substring(0, inside.range.first).trim()
    if (name.isEmpty()) return null
    if (name == "O" || name == "ZERO") name = "0"
    return Blood(name, rhSign(inside?.groupValues?.get(1)) ?: rhSign(rh))
}
