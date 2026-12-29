package dev.dogetime.plugins

import io.ktor.client.HttpClient

/** Runs a plugin's code and returns the streams its `getStreams` resolved to. */
interface PluginEngine {
    /**
     * [onStreams] gets streams while the plugin is still working, when it hands them to the global
     * `onStream(stream)`; the returned list has them too. It's called on the engine's thread.
     */
    suspend fun getStreams(
        scraper: PluginScraper,
        code: String,
        request: PluginRequest,
        onStreams: (List<PluginStream>) -> Unit = {},
    ): List<PluginStream>
}

/** Values plugins can read as globals. */
data class PluginEnvironment(
    /** Exposed as `TMDB_API_KEY`; several plugins look titles up on TMDB themselves. */
    val tmdbApiKey: String = "",
    /** Called with each line a plugin logs. */
    val log: (scraperKey: String, line: String) -> Unit = { _, _ -> },
    /** Gets the user past the checks sites put up; without it, plugins get the check's page as the answer. */
    val siteChecks: SiteChecks? = null,
)

/** The engine for this platform, or null where plugins can't run (iOS for now). */
expect fun createPluginEngine(http: HttpClient, environment: PluginEnvironment): PluginEngine?

/** The name manifests use for this platform in `supportedPlatforms` / `disabledPlatforms`. */
internal expect val currentPlatform: String
