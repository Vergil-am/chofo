package dev.dogetime.data.plugins

import dev.dogetime.data.StreamPart
import dev.dogetime.data.addons.StreamAddon
import dev.dogetime.data.mergedStreams
import dev.dogetime.data.local.PreferenceDao
import dev.dogetime.data.local.PreferenceEntity
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.WatchTarget
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.PluginRequest
import dev.dogetime.plugins.PluginStorage
import dev.dogetime.plugins.PluginStream
import dev.dogetime.plugins.TYPE_MOVIE
import dev.dogetime.plugins.TYPE_TV
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Nuvio plugins as one stream source in the watch flow: a single "Direct links" provider next to
 * "Torrents" (the Stremio add-ons), whose list is every enabled plugin's streams together. It's a [StreamAddon]
 * with the id [ADDON_ID], so the picker, the player's sources panel and "resume" treat it like
 * any add-on. Streams show up as each plugin finishes, grouped under the plugin's name.
 *
 * Part of the removable Nuvio plugin support (see the `nuvio-plugins` module).
 */
class PluginStreams(private val manager: PluginManager) {

    /** The "Direct links" provider when at least one enabled plugin can list streams for [target]. */
    fun addonsFor(target: WatchTarget): Flow<List<StreamAddon>> = manager.loadedState.map { state ->
        val type = target.pluginType
        val any = state.enabled && manager.isSupported && state.scrapers.any { it.enabled && it.supports(type) }
        if (any) listOf(ADDON) else emptyList()
    }

    fun owns(addon: StreamAddon): Boolean = addon.id == ADDON_ID

    /**
     * Runs every enabled plugin for [target] at once. Each time one finishes, emits everything found
     * so far, grouped by plugin in the order they answered (see [mergedStreams]). A plugin that fails
     * is left out. No time limit is added here: the engine's own (30 s) only starts once a plugin
     * runs, so plugins waiting for their turn (a few run at once) don't time out in the queue.
     */
    fun streamUpdates(target: WatchTarget): Flow<List<TorrentOption>> = flow {
        val request = when (target) {
            is WatchTarget.Movie -> PluginRequest(target.id.toString(), TYPE_MOVIE)
            is WatchTarget.Episode -> PluginRequest(target.showId.toString(), TYPE_TV, target.season, target.episode)
        }
        val parts = manager.scrapersFor(target.pluginType).map { scraper ->
            StreamPart(scraper.name) { manager.streams(scraper.key, request).mapNotNull { it.toOption(scraper.name) } }
        }
        emitAll(mergedStreams(parts, timeoutMs = null))
    }

    private val WatchTarget.pluginType: String
        get() = if (this is WatchTarget.Movie) TYPE_MOVIE else TYPE_TV

    companion object {
        const val ADDON_ID = "nuvio-plugins"
        private val ADDON = StreamAddon(id = ADDON_ID, name = "Direct links", baseUrl = "", description = "Nuvio plugins")
    }
}

/** A plugin's stream as a [TorrentOption]: a direct link with its headers, or a magnet. */
internal fun PluginStream.toOption(pluginName: String): TorrentOption? {
    val magnet = when {
        url.startsWith("magnet:", ignoreCase = true) -> url
        infoHash != null && !url.startsWith("http", ignoreCase = true) -> "magnet:?xt=urn:btih:$infoHash"
        else -> null
    }
    if (magnet == null && !url.startsWith("http", ignoreCase = true)) return null
    // `name` is usually "Provider 1080p" and `title` the longer description; the release line
    // should be stable between runs, since resuming finds the stream again by it.
    val release = listOfNotNull(name, title?.takeIf { it != name }).joinToString(" · ").ifBlank { pluginName }
    return TorrentOption(
        quality = qualityLabel(quality, listOfNotNull(name, title).joinToString(" ")),
        release = release,
        seeders = seeders,
        size = size,
        // The merged list's rows say which plugin found the stream (and the site it's from, when given).
        site = provider?.takeIf { !it.equals(pluginName, ignoreCase = true) }?.let { "$pluginName · $it" } ?: pluginName,
        magnet = magnet.orEmpty(),
        fileIndex = null,
        fileName = null,
        addonName = pluginName,
        directUrl = if (magnet == null) url else null,
        headers = if (magnet == null) headers else emptyMap(),
    )
}

/**
 * The plugin's quality as the stream list groups it ("4K", "1080p", "720p", "480p"…): plugins write
 * "1080", "FHD" or "1920x1080" too. Without a resolution, the raw label ("Auto") is kept.
 */
internal fun qualityLabel(quality: String?, fallbackText: String): String {
    resolutionOf(quality.orEmpty())?.let { return it }
    quality?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return resolutionOf(fallbackText) ?: "Auto"
}

private fun resolutionOf(text: String): String? {
    val t = text.lowercase()
    Regex("""(\d{3,4})\s*[pi]?\b""").findAll(t).map { it.groupValues[1].toInt() }
        .firstOrNull { it in setOf(240, 360, 480, 540, 576, 720, 1080, 1440, 2160, 4320) }
        ?.let { return if (it >= 2160) "4K" else "${it}p" }
    return when {
        Regex("""\b(4k|uhd)\b""").containsMatchIn(t) -> "4K"
        Regex("""\b(fhd|full ?hd)\b""").containsMatchIn(t) -> "1080p"
        Regex("""\bhd\b""").containsMatchIn(t) -> "720p"
        Regex("""\bsd\b""").containsMatchIn(t) -> "480p"
        else -> null
    }
}

/** Keeps the plugin manager's data in the app's preferences table (keys start with `nuvio_plugins_`). */
class PreferencePluginStorage(private val prefs: PreferenceDao) : PluginStorage {
    override suspend fun read(key: String): String? = prefs.observe(key).first()

    override suspend fun write(key: String, value: String?) {
        if (value == null) prefs.delete(key) else prefs.upsert(PreferenceEntity(key, value))
    }
}
