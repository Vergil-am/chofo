package dev.dogetime.domain

/**
 * A subtitle language the user can prefer. [displayName] is what the subtitle providers' lists call it,
 * and [codes] are what video files call it (ISO 639-1 first, which is also what's saved).
 */
enum class SubtitleLanguage(val displayName: String, vararg val codes: String) {
    Arabic("Arabic", "ar", "ara"),
    Bengali("Bengali", "bn", "ben"),
    Bulgarian("Bulgarian", "bg", "bul"),
    Chinese("Chinese", "zh", "zho", "chi"),
    Croatian("Croatian", "hr", "hrv"),
    Czech("Czech", "cs", "ces", "cze"),
    Danish("Danish", "da", "dan"),
    Dutch("Dutch", "nl", "nld", "dut"),
    English("English", "en", "eng"),
    Finnish("Finnish", "fi", "fin"),
    French("French", "fr", "fra", "fre"),
    German("German", "de", "deu", "ger"),
    Greek("Greek", "el", "ell", "gre"),
    Hebrew("Hebrew", "he", "heb", "iw"),
    Hindi("Hindi", "hi", "hin"),
    Hungarian("Hungarian", "hu", "hun"),
    Indonesian("Indonesian", "id", "ind"),
    Italian("Italian", "it", "ita"),
    Japanese("Japanese", "ja", "jpn"),
    Korean("Korean", "ko", "kor"),
    Malay("Malay", "ms", "msa", "may"),
    Norwegian("Norwegian", "no", "nor", "nob", "nb"),
    Persian("Persian", "fa", "fas", "per"),
    Polish("Polish", "pl", "pol"),
    Portuguese("Portuguese", "pt", "por", "pob"),
    Romanian("Romanian", "ro", "ron", "rum"),
    Russian("Russian", "ru", "rus"),
    Serbian("Serbian", "sr", "srp"),
    Spanish("Spanish", "es", "spa"),
    Swedish("Swedish", "sv", "swe"),
    Thai("Thai", "th", "tha"),
    Turkish("Turkish", "tr", "tur"),
    Ukrainian("Ukrainian", "uk", "ukr"),
    Vietnamese("Vietnamese", "vi", "vie"),
    ;

    val code: String get() = codes.first()

    /** Whether a provider's language name is this one: "Portuguese (BR)" is Portuguese too. */
    fun matchesName(name: String): Boolean =
        name.equals(displayName, ignoreCase = true) || name.startsWith("$displayName (", ignoreCase = true)

    /** Whether a video's track is in it, by its language code ("en", "eng", "en-US"), else by its title. */
    fun matchesTrack(language: String?, title: String): Boolean {
        val tag = language?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')
        if (!tag.isNullOrEmpty() && tag != "und") return tag in codes
        return Regex("""\b${Regex.escape(displayName)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(title)
    }

    companion object {
        fun ofCode(code: String?): SubtitleLanguage? = entries.firstOrNull { it.code == code }
    }
}
