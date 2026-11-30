package dev.dogetime.plugins

import io.ktor.client.HttpClient

/** Runs a plugin's code and returns the streams its `getStreams` resolved to. */
interface PluginEngine {
    suspend fun getStreams(scraper: PluginScraper, code: String, request: PluginRequest): List<PluginStream>
}

/** Values plugins can read as globals. */
data class PluginEnvironment(
    /** Exposed as `TMDB_API_KEY`; several plugins look titles up on TMDB themselves. */
    val tmdbApiKey: String = "",
    /** Called with each line a plugin logs. */
    val log: (scraperKey: String, line: String) -> Unit = { _, _ -> },
)

/** The engine for this platform, or null where plugins can't run (iOS for now). */
expect fun createPluginEngine(http: HttpClient, environment: PluginEnvironment): PluginEngine?

/** The name manifests use for this platform in `supportedPlatforms` / `disabledPlatforms`. */
internal expect val currentPlatform: String
