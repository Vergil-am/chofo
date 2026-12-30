package dev.dogetime.data

import dev.dogetime.domain.DUAL
import dev.dogetime.domain.MULTI

/**
 * The languages of a torrent, as [streamLanguages] gives a plugin's stream's. [lines] are what
 * the add-on wrote about it, and its file name. Add-ons that name languages do so with flags
 * ("Dual Audio / 🇬🇧 / 🇯🇵") or after a globe ("🌐 English + Hindi"); otherwise the release's name is read.
 * Empty when nothing says: it isn't guessed.
 */
internal fun torrentLanguages(lines: List<String>): List<String> {
    val countries = lines.flatMap(::flags)
    val named = lines.flatMap { line -> LISTED.find(line)?.let { languageCodes(it.groupValues[1]) }.orEmpty() }.filter { it != MULTI }
    // India's flag stands for any of its languages: only the name can say which.
    val fromFlags = countries.mapNotNull { COUNTRIES[it] } + named
    val codes = when {
        fromFlags.isEmpty() || "IN" in countries -> fromFlags + lines.flatMap(::languagesInName)
        else -> fromFlags
    }.distinct()
    val several = when {
        lines.any { DUAL_AUDIO.containsMatchIn(it) || BARE_DUAL.containsMatchIn(afterTitle(it)) } -> DUAL
        lines.any { MULTI_AUDIO.containsMatchIn(it) || BARE_MULTI.containsMatchIn(afterTitle(it)) } -> MULTI
        else -> null
    }
    // "Dual, EN": there's another language than the one that's named.
    return if (codes.size < 2) listOfNotNull(several) + codes else codes
}

private val LISTED = Regex("""(?:🌐|🌎|🌍|🌏|🗣)\uFE0F?\s*([\p{L}\s,+/&|-]+)""")
private val DUAL_AUDIO = Regex("""(?i)\bdual[ ._-]?audio\b""")
private val MULTI_AUDIO = Regex("""(?i)\bmulti[ ._-]?audio\b""")
private val BARE_DUAL = Regex("""(?i)\bdual\b""")
private val BARE_MULTI = Regex("""(?i)\bmulti\b(?![ ._-]?subs?\b)""")

private val EPISODE = Regex("""(?i)\bS\d{1,2}[ ._-]?E\d{1,4}""")
private val RESOLUTION = Regex("""(?i)\b(2160p|4k|1080p|720p|576p|480p)\b""")
private val YEAR_OR_RESOLUTION = Regex("""(?i)\b((19|20)\d\d|2160p|4k|1080p|720p|576p|480p)\b""")

/**
 * The part of a release's name after its title, where the words describe the release: "The Italian Job
 * 2003 1080p" isn't in Italian. Episodes have a title of their own, up to the resolution.
 */
private fun afterTitle(name: String): String {
    val episode = EPISODE.find(name)
    val end = if (episode != null) RESOLUTION.find(name, episode.range.last + 1)
    // Not at the very start: "1917 (2019)".
    else YEAR_OR_RESOLUTION.find(name, minOf(1, name.length))
    return end?.let { name.substring(it.range.last + 1) }.orEmpty()
}

// "Eng Subs", and all that follows up to a bracket: "Sub Ita Eng". An "ESub" says nothing of the word before it.
private val SUBTITLES = Regex("""(?i)(\p{L}+[ ._-]?)?\bsub(s|bed|titles?)?\b[^\[\]]*""")

private fun languagesInName(name: String): List<String> =
    afterTitle(name).replace(SUBTITLES, " ").lowercase().split(Regex("[^\\p{L}]+"))
        .filter { it.length > 2 && it !in OTHER_WORDS }
        .mapNotNull { CODES[it] }
        .filter { it != MULTI }

/** Language codes that are more often a word, a name or a release group. */
private val OTHER_WORDS = setOf("ben", "bul", "dan", "dut", "fil", "fin", "hun", "ind", "kan", "mar", "may", "pan", "per", "ron", "rum")

/** The countries of the flags in [text]: a flag is two "regional indicator" letters. */
private fun flags(text: String): List<String> = buildList {
    var i = 0
    while (i + 3 < text.length) {
        val first = regionalLetter(text, i)
        val second = regionalLetter(text, i + 2)
        if (first != null && second != null) {
            add("$first$second")
            i += 4
        } else {
            i++
        }
    }
}

private fun regionalLetter(text: String, at: Int): Char? =
    if (text[at] == '\uD83C' && text[at + 1] in '\uDDE6'..'\uDDFF') 'A' + (text[at + 1] - '\uDDE6') else null

private val COUNTRIES = mapOf(
    "GB" to "EN", "US" to "EN", "AU" to "EN",
    "SA" to "AR", "AE" to "AR", "EG" to "AR",
    "BD" to "BN", "BG" to "BG", "CZ" to "CS", "DK" to "DA", "DE" to "DE", "GR" to "EL",
    "ES" to "ES", "MX" to "ES", "EE" to "ET", "IR" to "FA", "FI" to "FI", "FR" to "FR", "IL" to "HE",
    "HR" to "HR", "HU" to "HU", "ID" to "ID", "IT" to "IT", "JP" to "JA", "KR" to "KO",
    "LT" to "LT", "LV" to "LV", "MY" to "MS", "NL" to "NL", "NO" to "NO", "PL" to "PL",
    "PT" to "PT", "BR" to "PT", "RO" to "RO", "RU" to "RU", "SK" to "SK", "SI" to "SL", "RS" to "SR",
    "SE" to "SV", "TH" to "TH", "PH" to "TL", "TR" to "TR", "UA" to "UK", "PK" to "UR", "VN" to "VI",
    "CN" to "ZH", "TW" to "ZH", "HK" to "ZH",
)
