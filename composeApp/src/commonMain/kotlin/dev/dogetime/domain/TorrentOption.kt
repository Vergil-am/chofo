package dev.dogetime.domain

/** One stream with the video for a [WatchTarget], as listed by a stream add-on: a torrent or a direct link. */
data class TorrentOption(
    /** Resolution label such as "1080p" or "4k HDR". */
    val quality: String,
    /** The release's name, e.g. "Movie.2024.1080p.WEB-DL.x265". */
    val release: String,
    val seeders: Int?,
    /** Human-readable size of the video file, e.g. "2.01 GB". */
    val size: String?,
    /** The site the torrent was found on. */
    val site: String?,
    val magnet: String,
    /** Which file in the torrent is the video, for torrents of a whole season or series. */
    val fileIndex: Int?,
    val fileName: String?,
    /** The stream add-on that listed it. */
    val addonName: String? = null,
    /** Set for a direct HTTP(S) stream; [magnet] is then empty. */
    val directUrl: String? = null,
    /** Headers [directUrl] needs (Stremio's `proxyHeaders.request`). */
    val headers: Map<String, String> = emptyMap(),
    /** See `CapturedStream.hidesSeeking`. */
    val hidesSeeking: Boolean = false,
    /** Codes of its languages, "AR" or "EN" and "HI": the stream's own, or else all its plugin's. Also "Dual" and "Multi". */
    val languages: List<String> = emptyList(),
    /** The subtitle files that come with it. */
    val subtitles: List<Subtitle> = emptyList(),
) {
    /** A torrent, as opposed to a direct link. */
    val isTorrent: Boolean get() = directUrl == null
}

private const val MAX_LANGUAGES_SHOWN = 3

/** A stream has several audio languages, without saying which. */
internal const val MULTI = "Multi"
internal const val DUAL = "Dual"

/** The label for language codes, such as "EN, HI, TA +2", or null for none. [first] is put first, so it's never in the "+2". */
fun languageLabel(codes: List<String>, first: SubtitleLanguage? = null): String? {
    if (codes.isEmpty()) return null
    val ordered = codes.sortedByDescending { first != null && it == first.label }
    val more = ordered.size - MAX_LANGUAGES_SHOWN
    return ordered.take(MAX_LANGUAGES_SHOWN).joinToString(", ") + if (more > 0) " +$more" else ""
}

/** The language as streams' labels write it. */
private val SubtitleLanguage.label: String get() = code.uppercase()

/** How a stream's languages compare to the one the user chose. Best first. */
enum class LanguageMatch { Same, Unknown, Other }

/** Compares with [chosen]. Without a choice, every stream is as good. */
fun TorrentOption.languageMatch(chosen: SubtitleLanguage?): LanguageMatch = when {
    chosen == null || chosen.label in languages -> LanguageMatch.Same
    // "Dual, EN": the other one isn't said.
    languages.isEmpty() || MULTI in languages || DUAL in languages -> LanguageMatch.Unknown
    else -> LanguageMatch.Other
}

/** Extracts the infoHash hex string from a magnet URI. */
fun extractInfoHash(magnet: String): String {
    val prefix = "urn:btih:"
    val index = magnet.indexOf(prefix, ignoreCase = true)
    if (index == -1) return magnet.hashCode().toString()
    val after = magnet.substring(index + prefix.length)
    val end = after.indexOf('&')
    return if (end != -1) after.substring(0, end) else after
}
