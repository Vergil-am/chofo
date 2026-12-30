package dev.dogetime.data.plugins

import dev.dogetime.core.isMeteredConnection
import dev.dogetime.plugins.BlockedSite
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.PluginScraper
import dev.dogetime.plugins.sampleRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** A site that holds up [plugins] (key to name) until the user passes its check. */
data class PluginWarning(val site: BlockedSite, val plugins: Map<String, String>)

/**
 * When the app starts, tries every plugin that's on with a well-known title, to find the ones whose site
 * asks if you're human before the user needs them. (Only running a plugin tells which sites it uses.)
 */
class PluginLaunchCheck(
    private val manager: PluginManager,
    private val blocked: Flow<List<BlockedSite>>,
    private val metered: () -> Boolean = ::isMeteredConnection,
) {
    /** The plugins tried so far, so a check that was interrupted goes on where it was. */
    private val tried = MutableStateFlow(emptySet<String>())

    /** The sites to warn about. */
    private val found = MutableStateFlow(emptySet<String>())
    private var dismissed = false

    /** Without the sites unlocked and the plugins turned off since. */
    val warnings: Flow<List<PluginWarning>> = combine(found, blocked, manager.state) { found, blocked, state ->
        val active = state.activeScrapers.associate { it.key to it.name }
        blocked.filter { it.site in found }
            .map { site -> PluginWarning(site, active.filterKeys { it in site.plugins }) }
            .filter { it.plugins.isNotEmpty() }
    }

    /** Tries the plugins not tried yet, a few at a time. Not on metered connections such as mobile data. */
    suspend fun run() {
        val plugins = manager.loadedState.first().activeScrapers.filter { it.key !in tried.value }
        if (plugins.isEmpty() || metered()) return
        val slots = Semaphore(AT_ONCE)
        try {
            coroutineScope {
                // There can be dozens: the first finds are shown early, and the rest together at the end,
                // rather than one by one under the user's finger.
                val early = launch { delay(EARLY_MS); warn() }
                withContext(Unreported) {
                    plugins.map { plugin -> launch { slots.withPermit { tryOut(plugin) } } }.joinAll()
                }
                early.cancel()
            }
        } finally {
            withContext(NonCancellable) { warn() }
        }
    }

    private suspend fun tryOut(plugin: PluginScraper) {
        try {
            manager.streams(plugin.key, plugin.sampleRequest())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Broken or offline: Settings' "Test" tells.
        }
        tried.update { it + plugin.key }
    }

    private suspend fun warn() {
        if (dismissed) return
        found.value = blocked.first().filter { site -> site.plugins.any { it in tried.value } }.map { it.site }.toSet()
    }

    /** "Not now": until the next start. */
    fun dismiss() {
        dismissed = true
        found.value = emptySet()
    }

    suspend fun turnOff(warning: PluginWarning) = warning.plugins.keys.forEach { manager.setScraperEnabled(it, false) }

    private companion object {
        /** Fewer than the engine runs at once, so a title's page isn't kept waiting. */
        const val AT_ONCE = 5
        const val EARLY_MS = 30_000L
    }
}
