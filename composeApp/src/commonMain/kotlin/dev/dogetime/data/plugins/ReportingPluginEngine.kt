package dev.dogetime.data.plugins

import dev.dogetime.core.CrashReports
import dev.dogetime.plugins.PluginEngine
import dev.dogetime.plugins.PluginRequest
import dev.dogetime.plugins.PluginScraper
import dev.dogetime.plugins.PluginStream
import dev.dogetime.plugins.SiteChecks
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException

/** Reports the plugins that fail, and how long each takes; never what they were asked for. */
class ReportingPluginEngine(private val engine: PluginEngine, private val siteChecks: SiteChecks? = null) : PluginEngine {
    override suspend fun getStreams(
        scraper: PluginScraper,
        code: String,
        request: PluginRequest,
        onStreams: (List<PluginStream>) -> Unit,
    ): List<PluginStream> {
        val start = TimeSource.Monotonic.markNow()
        val timesAsked = siteChecks?.timesAsked
        fun duration(succeeded: Boolean) {
            // With a site's check in between, it may be the user's time rather than the plugin's.
            if (siteChecks?.timesAsked != timesAsked) return
            CrashReports.recordDuration("plugin", scraper.name, start.elapsedNow().inWholeMilliseconds, succeeded)
        }
        return try {
            engine.getStreams(scraper, code, request, onStreams).also { duration(succeeded = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            duration(succeeded = false)
            CrashReports.recordError(e, "plugin", scraper.name, oncePerDay = true)
            throw e
        }
    }
}
