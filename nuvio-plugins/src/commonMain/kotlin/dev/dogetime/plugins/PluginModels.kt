package dev.dogetime.plugins

import kotlinx.serialization.Serializable

/** A plugin repository the user added: the `manifest.json` it was read from, and what it said. */
@Serializable
data class PluginRepository(
    val manifestUrl: String,
    val name: String,
    val version: String? = null,
    val description: String? = null,
    /** When it was last read, in epoch milliseconds. */
    val updatedAt: Long = 0L,
    /** Plugins whose code couldn't be downloaded last time. Refreshing tries them again. */
    val failedPlugins: List<String> = emptyList(),
)

/** One plugin ("scraper" in Nuvio's manifests) from a [PluginRepository]. Its code is stored apart. */
@Serializable
data class PluginScraper(
    /** Unique across repositories: `<manifest url>#<id in the manifest>`. */
    val key: String,
    val repositoryUrl: String,
    val id: String,
    val name: String,
    val version: String,
    val description: String? = null,
    val logo: String? = null,
    /** `movie` and/or `tv`, normalized. */
    val supportedTypes: List<String> = listOf(TYPE_MOVIE, TYPE_TV),
    val formats: List<String> = emptyList(),
    val contentLanguage: List<String> = emptyList(),
    /** What the user chose. Can only be true while the manifest also allows it. */
    val enabled: Boolean = true,
    /** False when the manifest ships it switched off. */
    val manifestEnabled: Boolean = true,
    /** The manifest calls TV shows "series", so the plugin expects that word as `mediaType`. */
    val saysSeries: Boolean = false,
) {
    fun supports(type: String): Boolean = normalizeType(type) in supportedTypes

    /** The `mediaType` this plugin is called with: "movie", "tv", or "series" (see [saysSeries]). */
    internal fun mediaTypeFor(type: String): String {
        val normalized = normalizeType(type)
        return if (normalized == TYPE_TV && saysSeries) "series" else normalized
    }
}

/** Everything the user set up, saved as one JSON value. */
@Serializable
data class PluginsState(
    /** The master switch: when off, no plugin runs. */
    val enabled: Boolean = true,
    val repositories: List<PluginRepository> = emptyList(),
    val scrapers: List<PluginScraper> = emptyList(),
)

/** What to look streams up for. [tmdbId] is TMDB's id, as plugins expect. */
data class PluginRequest(
    val tmdbId: String,
    /** [TYPE_MOVIE] or [TYPE_TV]. */
    val type: String,
    val season: Int? = null,
    val episode: Int? = null,
)

/** One stream a plugin returned. */
data class PluginStream(
    val url: String,
    /** The plugin's label, usually the provider and quality ("VidSrc 1080p"). */
    val name: String?,
    /** Longer description: release name, size, language… */
    val title: String?,
    val quality: String? = null,
    val size: String? = null,
    val language: String? = null,
    val provider: String? = null,
    val type: String? = null,
    val seeders: Int? = null,
    val infoHash: String? = null,
    /** Headers the URL must be requested with (Referer, User-Agent, Origin…). */
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<PluginSubtitle> = emptyList(),
)

data class PluginSubtitle(
    val url: String,
    val language: String,
    val name: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

class PluginException(message: String, cause: Throwable? = null) : Exception(message, cause)

const val TYPE_MOVIE = "movie"
const val TYPE_TV = "tv"

internal fun normalizeType(value: String): String = when (value.lowercase()) {
    "series", "show", "tv", "other" -> TYPE_TV
    else -> value.lowercase()
}
