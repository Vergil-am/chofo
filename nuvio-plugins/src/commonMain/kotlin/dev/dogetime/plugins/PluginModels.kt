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
    /** Off: none of its plugins run, whatever their own switches say (those are kept). */
    val enabled: Boolean = true,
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
    /** [KIND_NUVIO] (`getStreams`) or [KIND_HAYASE] (a Hayase torrent extension, anime only). */
    val kind: String = KIND_NUVIO,
    /** A Hayase extension's option defaults, as a JSON object; passed to it as its `options`. */
    val options: String? = null,
) {
    val isHayase: Boolean get() = kind == KIND_HAYASE

    fun supports(type: String): Boolean = normalizeType(type) in supportedTypes

    /** Whether to run it for a [type] title; Hayase extensions only search anime. */
    fun runsFor(type: String, isAnime: Boolean): Boolean = supports(type) && (isAnime || !isHayase)

    /** The `mediaType` this plugin is called with: "movie", "tv", or "series" (see [saysSeries]). */
    internal fun mediaTypeFor(type: String): String {
        val normalized = normalizeType(type)
        return if (normalized == TYPE_TV && saysSeries) "series" else normalized
    }
}

/**
 * A well-known title to try this plugin with: Fight Club for movies, Breaking Bad's first episode for shows, and
 * Frieren's first episode (Kitsu 46474) for Hayase extensions, which search anime.
 */
fun PluginScraper.sampleRequest(): PluginRequest = when {
    isHayase -> PluginRequest("46474", TYPE_TV, 1, 1, kitsuId = "46474")
    supports(TYPE_MOVIE) -> PluginRequest("550", TYPE_MOVIE)
    else -> PluginRequest("1396", TYPE_TV, 1, 1)
}

/** Everything the user set up, saved as one JSON value. */
@Serializable
data class PluginsState(
    /** The master switch: when off, no plugin runs. */
    val enabled: Boolean = true,
    /** In the user's order: the first one's plugins start first and are listed first. */
    val repositories: List<PluginRepository> = emptyList(),
    val scrapers: List<PluginScraper> = emptyList(),
) {
    /** The plugins that may run (every switch on), in the order of their repositories. */
    val activeScrapers: List<PluginScraper>
        get() = if (!enabled) emptyList() else repositories.filter { it.enabled }.flatMap { repo ->
            scrapers.filter { it.enabled && it.repositoryUrl == repo.manifestUrl }
        }
}

/** What to look streams up for. [tmdbId] is TMDB's id, as plugins expect. */
data class PluginRequest(
    val tmdbId: String,
    /** [TYPE_MOVIE] or [TYPE_TV]. */
    val type: String,
    val season: Int? = null,
    val episode: Int? = null,
    /**
     * Kitsu's id, for anime. Plugins read it as the global `KITSU_ID` (null otherwise); for anime
     * listed from Kitsu, [season] is 1 and [episode] counts within that Kitsu entry.
     */
    val kitsuId: String? = null,
    /** For Hayase extensions: the query object they're called with, as JSON (see `AnimeLookup`). */
    internal val hayaseQuery: String? = null,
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
    /** The plugin's `hidesSeeking: true`: its server can seek but doesn't announce it (no `Accept-Ranges`). */
    val hidesSeeking: Boolean = false,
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

const val KIND_NUVIO = "nuvio"
const val KIND_HAYASE = "hayase"

internal fun normalizeType(value: String): String = when (value.lowercase()) {
    "series", "show", "tv", "other" -> TYPE_TV
    else -> value.lowercase()
}
