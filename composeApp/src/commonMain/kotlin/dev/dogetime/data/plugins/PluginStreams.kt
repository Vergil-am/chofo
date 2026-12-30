package dev.dogetime.data.plugins

import dev.dogetime.data.streamLanguages
import dev.dogetime.data.torrentLanguages
import dev.dogetime.data.StreamPart
import dev.dogetime.data.languageCodes
import dev.dogetime.data.addons.StreamAddon
import dev.dogetime.data.mergedStreams
import dev.dogetime.data.local.PreferenceDao
import dev.dogetime.data.local.PreferenceEntity
import dev.dogetime.domain.Subtitle
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.SubtitleProvider
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.WatchTarget
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.PluginRequest
import dev.dogetime.plugins.PluginScraper
import dev.dogetime.plugins.PluginStorage
import dev.dogetime.plugins.PluginStream
import dev.dogetime.plugins.PluginSubtitle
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
 * any add-on. Streams show up as each plugin finds them, grouped under the plugin's name.
 * Hayase torrent extensions are installed the same way, but their results join "Torrents" for anime.
 *
 * Part of the removable Nuvio plugin support (see the `nuvio-plugins` module).
 */
class PluginStreams(private val manager: PluginManager) {

    /** The "Direct links" provider when at least one enabled Nuvio plugin can list streams for [target]. */
    fun addonsFor(target: WatchTarget): Flow<List<StreamAddon>> = manager.loadedState.map { state ->
        val type = target.pluginType
        val any = manager.isSupported && state.activeScrapers.any { !it.isHayase && it.supports(type) }
        if (any) listOf(ADDON) else emptyList()
    }

    /**
     * Whether an enabled Hayase extension can search torrents for [target]: only anime. Their
     * results join the "Torrents" provider (see [torrentParts]), not "Direct links".
     */
    fun hasTorrentsFor(target: WatchTarget, isAnime: Boolean = false): Flow<Boolean> = manager.loadedState.map { state ->
        val anime = isAnime || target.kitsuId != null
        manager.isSupported && state.activeScrapers.any { it.isHayase && it.runsFor(target.pluginType, anime) }
    }

    fun owns(addon: StreamAddon): Boolean = addon.id == ADDON_ID

    /**
     * Runs every enabled Nuvio plugin for [target] at once. Each time one finds a stream (plugins
     * that report them early) or finishes, emits everything found so far, grouped by plugin: in the
     * repositories' order, then the order they answered (see [mergedStreams]). A plugin that fails is left out. No time limit is added here: the engine's own (30 s) only starts once a
     * plugin runs, so plugins waiting for their turn (a few run at once) don't time out in the queue.
     */
    fun streamUpdates(target: WatchTarget): Flow<List<TorrentOption>> = flow {
        val request = request(target, isAnime = false)
        val order = manager.state.value.repositories.map { it.manifestUrl }
        val parts = manager.scrapersFor(target.pluginType).filterNot { it.isHayase }
            .map { part(it, request, rank = order.indexOf(it.repositoryUrl)) }
        emitAll(mergedStreams(parts, timeoutMs = null))
    }

    /**
     * One part per enabled Hayase extension for [target], to merge into the "Torrents" list next to
     * the Stremio add-ons. Empty unless it's anime. Like plugins, they get no extra time limit.
     */
    suspend fun torrentParts(target: WatchTarget, isAnime: Boolean = false): List<StreamPart> {
        val request = request(target, isAnime)
        if (request.kitsuId == null) return emptyList()
        return manager.scrapersFor(target.pluginType, isAnime = true).filter { it.isHayase }.map { part(it, request) }
    }

    private fun part(scraper: PluginScraper, request: PluginRequest, rank: Int = 0) =
        StreamPart(scraper.name, noTimeout = true, rank = rank) { onFound ->
            manager.streams(scraper.key, request) { early -> onFound(early.mapNotNull { it.toOption(scraper.name, scraper.contentLanguage) }) }
                .mapNotNull { it.toOption(scraper.name, scraper.contentLanguage) }
        }

    private fun request(target: WatchTarget, isAnime: Boolean): PluginRequest {
        // Anime is listed from Kitsu, so its id is Kitsu's; targets made from a details screen don't
        // always carry kitsuId.
        val id = when (target) {
            is WatchTarget.Movie -> target.id
            is WatchTarget.Episode -> target.showId
        }
        val kitsuId = (target.kitsuId ?: id.takeIf { isAnime })?.toString()
        return when (target) {
            is WatchTarget.Movie -> PluginRequest(id.toString(), TYPE_MOVIE, kitsuId = kitsuId)
            is WatchTarget.Episode -> PluginRequest(id.toString(), TYPE_TV, target.season, target.episode, kitsuId = kitsuId)
        }
    }

    private val WatchTarget.pluginType: String
        get() = if (this is WatchTarget.Movie) TYPE_MOVIE else TYPE_TV

    companion object {
        const val ADDON_ID = "nuvio-plugins"
        private val ADDON = StreamAddon(id = ADDON_ID, name = "Direct links", baseUrl = "", description = "Nuvio plugins")
    }
}

/** A plugin's stream as a [TorrentOption]: a direct link with its headers, or a magnet. */
internal fun PluginStream.toOption(pluginName: String, pluginLanguages: List<String> = emptyList()): TorrentOption? {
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
        hidesSeeking = magnet == null && hidesSeeking,
        // A torrent's name often tells, where the plugin's languages are only what it may have.
        languages = (if (magnet != null && language.isNullOrBlank()) torrentLanguages(listOfNotNull(name, title)) else emptyList())
            .ifEmpty { streamLanguages(language, pluginLanguages) },
        subtitles = subtitles.mapNotNull { it.toSubtitle(pluginName) }.distinctBy { it.downloadUrl },
    )
}

private fun PluginSubtitle.toSubtitle(pluginName: String): Subtitle? {
    if (!url.startsWith("http", ignoreCase = true)) return null
    val label = name ?: language
    return Subtitle(
        releaseName = "$pluginName · $label",
        // Named as the subtitle sites do, so they're listed together and the user's language is found.
        language = subtitleLanguage(language)?.displayName ?: subtitleLanguage(label)?.displayName ?: label,
        author = "",
        provider = SubtitleProvider.Stream,
        downloadUrl = url,
        hearingImpaired = HEARING_IMPAIRED.containsMatchIn(label),
        headers = headers,
    )
}

private val HEARING_IMPAIRED = Regex("""(?i)\b(sdh|cc|hi)\b""")

/** The language plugins write as "ar", "eng", "en-US", "Arabic" or "English [CC]". */
private fun subtitleLanguage(text: String): SubtitleLanguage? =
    SubtitleLanguage.entries.firstOrNull { it.matchesTrack(text, "") || it.matchesName(text) }
        ?: languageCodes(text).firstNotNullOfOrNull { SubtitleLanguage.ofCode(it.lowercase()) }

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
