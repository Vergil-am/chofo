package dev.dogetime.data.plugins

private const val MAX_SHOWN = 3
private const val MULTI = "Multi"

/**
 * The languages to show on a stream, such as "AR" or "EN, HI, TA +2": the stream's own when it says
 * ([stream], free text: "ar", "jp", "Hindi-English", "Multi Audio"), otherwise all its plugin's
 * ([plugin], from the manifest). Null when neither names a known language.
 */
internal fun languageLabel(stream: String?, plugin: List<String>): String? {
    val codes = languageCodes(stream.orEmpty()).ifEmpty { languageCodes(plugin.joinToString(" ")) }
    if (codes.isEmpty()) return null
    val more = codes.size - MAX_SHOWN
    return codes.take(MAX_SHOWN).joinToString(", ") + if (more > 0) " +$more" else ""
}

private fun languageCodes(text: String): List<String> =
    text.lowercase().split(Regex("[^\\p{L}]+")).mapNotNull { CODES[it] }.distinct()
        // "Multi" only says something when no language is named.
        .let { codes -> codes.filter { it != MULTI }.ifEmpty { codes } }

/** What plugins write → the code shown. Region codes ("en-US") and other words aren't in it, so they're dropped. */
private val CODES: Map<String, String> = buildMap {
    fun add(code: String, vararg names: String) {
        put(code.lowercase(), code)
        names.forEach { put(it, code) }
    }
    add("AR", "ara", "arabic", "العربية")
    add("BN", "ben", "bengali", "bangla")
    add("DE", "deu", "ger", "german", "deutsch")
    add("EL", "ell", "gre", "greek")
    add("EN", "eng", "english")
    add("ES", "spa", "spanish", "español", "latino", "castellano")
    add("FA", "fas", "per", "persian", "farsi")
    add("FR", "fra", "fre", "french", "français", "vf", "vostfr")
    add("GU", "guj", "gujarati")
    add("HE", "heb", "hebrew")
    add("HI", "hin", "hindi")
    add("ID", "ind", "indonesian", "indonesia")
    add("IT", "ita", "italian", "italiano")
    add("JA", "jpn", "jp", "japanese")
    add("KN", "kan", "kannada")
    add("KO", "kor", "kr", "korean")
    add("ML", "mal", "malayalam")
    add("MR", "mar", "marathi")
    add("MS", "msa", "may", "malay")
    add("NL", "nld", "dut", "dutch")
    add("PA", "pan", "punjabi")
    add("PL", "pol", "polish")
    add("PT", "por", "portuguese", "português")
    add("RO", "ron", "rum", "romanian")
    add("RU", "rus", "russian")
    add("SV", "swe", "swedish")
    add("TA", "tam", "tamil")
    add("TE", "tel", "telugu")
    add("TH", "tha", "thai")
    add("TL", "tgl", "fil", "tagalog", "filipino")
    add("TR", "tur", "turkish")
    add("UK", "ukr", "ukrainian")
    add("UR", "urd", "urdu")
    add("VI", "vie", "vietnamese")
    add("ZH", "zho", "chi", "cn", "chinese", "mandarin", "cantonese")
    add(MULTI, "multilang", "multiaudio")
}
