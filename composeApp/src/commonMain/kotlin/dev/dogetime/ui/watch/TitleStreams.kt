package dev.dogetime.ui.watch

import dev.dogetime.core.UiState
import dev.dogetime.data.LinkTest
import dev.dogetime.data.StreamPart
import dev.dogetime.data.TorrentioApi
import dev.dogetime.data.addons.StreamAddon
import dev.dogetime.data.addons.StreamAddonRepository
import dev.dogetime.data.mergedStreams
import dev.dogetime.data.plugins.PluginStreams // nuvio-plugins
import dev.dogetime.domain.MediaType
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.WatchTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** How long one add-on may take before the Torrents list goes on without it. */
private const val ADDON_TIMEOUT_MS = 30_000L

/**
 * The streams of one movie or episode: which providers have them, each provider's list as it comes in, and the
 * direct links tested so far. Made when the title is played, or already on its page (see [StreamPreloader]).
 * Everything runs in [scope], and is used from its (main) thread.
 */
class TitleStreams(
    val target: WatchTarget,
    val type: MediaType?,
    private val scope: CoroutineScope,
    private val torrentio: TorrentioApi,
    addonRepository: StreamAddonRepository,
    private val plugins: PluginStreams? = null, // nuvio-plugins
    /** Off: no torrent is looked for, and the ones plugins find are left out. */
    private val torrentsEnabled: Flow<Boolean> = flowOf(true),
) {
    /** When the plugins started being asked: the sites that held them up since then matter for this title. */
    val startedAt: Long = Clock.System.now().toEpochMilliseconds()

    private val isAnime: Boolean get() = type == MediaType.Anime

    /**
     * Each provider's stream list, by add-on id: fetched for every provider in parallel as soon as
     * the title is opened, so picking a provider shows its list at once (or waits for the fetch already
     * running). A list that failed is fetched again the next time it's asked for.
     */
    private val streamLists = mutableMapOf<String, MutableStateFlow<StreamListProgress>>()

    /** The installed stream add-ons that can serve this title. Their streams are listed together as [TorrentsProvider]. */
    private val torrentAddons: Flow<List<StreamAddon>> = addonRepository.addons.map { all -> all.filter { it.canServe(target) } }

    /** The providers offered for this title: "Direct links" with plugins, then "Torrents" (every add-on together). */
    val sources: Flow<List<StreamAddon>> = run {
        var hasTorrents = torrentAddons.map { it.isNotEmpty() }
        plugins?.let { p -> hasTorrents = combine(hasTorrents, p.hasTorrentsFor(target, isAnime)) { a, b -> a || b } } // nuvio-plugins
        var flow = combine(hasTorrents, torrentsEnabled) { any, enabled -> if (any && enabled) listOf(TorrentsProvider) else emptyList() }
        plugins?.let { p -> flow = combine(flow, p.addonsFor(target)) { torrents, fromPlugins -> fromPlugins + torrents } } // nuvio-plugins
        flow
    }

    /** [addon]'s streams for this title: everything found so far, each time more is found. */
    private fun streamUpdates(addon: StreamAddon): Flow<List<TorrentOption>> {
        plugins?.let { // nuvio-plugins
            if (it.owns(addon)) return flow {
                val withTorrents = torrentsEnabled.first()
                emitAll(it.streamUpdates(target).map { found -> if (withTorrents) found else found.filterNot { option -> option.isTorrent } })
            }
        }
        return flow {
            var parts = torrentAddons.first().map { a -> StreamPart(a.name) { torrentio.streams(target, a) } }
            plugins?.let { parts = parts + it.torrentParts(target, isAnime) } // nuvio-plugins: Hayase extensions, for anime
            emitAll(mergedStreams(parts, ADDON_TIMEOUT_MS))
        }
    }

    /**
     * [addon]'s stream list: the one already fetched or being fetched, or a new fetch. Shows what's
     * there as it comes in; a list that failed is fetched again the next time it's asked for.
     */
    internal fun list(addon: StreamAddon, previous: List<TorrentOption> = emptyList()): StateFlow<StreamListProgress> {
        streamLists[addon.id]?.takeIf { !(it.value.finished && it.value.result is UiState.Error) }?.let { return it }
        val progress = MutableStateFlow(StreamListProgress(if (previous.isEmpty()) UiState.Loading else UiState.Success(previous)))
        streamLists[addon.id] = progress
        // [previous] stays for the sources that haven't answered again.
        fun shown(list: List<TorrentOption>) = list + previous.filter { old -> list.none { it.addonName == old.addonName } }
        scope.launch {
            var latest: List<TorrentOption> = emptyList()
            try {
                streamUpdates(addon).collect { list ->
                    latest = list
                    // Until something is found, the spinner stays rather than "No streams found".
                    if (list.isNotEmpty()) progress.value = StreamListProgress(UiState.Success(shown(list)), finished = false)
                }
                progress.value = StreamListProgress(UiState.Success(shown(latest)), finished = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val result = if (shown(latest).isNotEmpty()) UiState.Success(shown(latest)) else UiState.Error(e.message ?: "Something went wrong")
                progress.value = StreamListProgress(result, finished = true)
            }
        }
        return progress
    }

    /** Asks [addon] again, keeping what it had until then in the list. */
    internal fun refresh(addon: StreamAddon) {
        val before = (streamLists.remove(addon.id)?.value?.result as? UiState.Success)?.data.orEmpty()
        list(addon, before)
    }

    /** Forgets [addon]'s list, to fetch it again, unless that's still going on. */
    internal fun forget(addon: StreamAddon) {
        if (streamLists[addon.id]?.value?.finished != false) streamLists.remove(addon.id)
    }

    /** Keeps [into] up to date with every provider's list, each provider added as it's known. */
    internal suspend fun collectInto(into: MutableStateFlow<StreamSearch>) = sources.collectLatest { providers ->
        if (providers.isEmpty()) {
            into.value = StreamSearch(finished = true)
            return@collectLatest
        }
        combine(providers.map { provider -> list(provider).map { provider.id to it } }) { lists ->
            StreamSearch(
                streams = lists.flatMap { (id, list) -> (list.result as? UiState.Success)?.data.orEmpty().map { FoundStream(it, id) } },
                finished = lists.all { it.second.finished },
            )
        }.collect { into.value = it }
    }

    /** Link tests by URL, done or running: each link is only tested once. */
    private val tests = mutableMapOf<String, Deferred<LinkTest?>>()

    /** [test]s [option], unless it was already. */
    internal suspend fun tested(option: TorrentOption, test: suspend (TorrentOption) -> LinkTest?): LinkTest? {
        val url = option.directUrl ?: return null
        return tests.getOrPut(url) { scope.async { test(option) } }.await()
    }

    private var preparing: Job? = null
    private var prepared: List<TestedLink>? = null

    /** Fetches every list, and with a [setup] looks for the best links too: Play then has nothing to wait for. */
    internal fun prepare(setup: AutoPlaySetup?, language: SubtitleLanguage?, runtimeMinutes: Int?) {
        if (preparing != null) return
        preparing = scope.launch {
            val search = MutableStateFlow(StreamSearch())
            val searching = launch { collectInto(search) }
            if (setup != null) {
                val wish = QualityWish(setup.preferredQuality.first(), setup.screenHeight)
                prepared = fastestDirectLinks(
                    search, wish, setup.maxLinkTests(), { runtimeMinutes }, { tested(it, setup.testLink) }, PREPARE_WAIT_MS, PREPARE_SETTLE_MS, language,
                )
            }
            searching.join()
        }
    }

    /** The best links, once [prepare] has settled on them. After this, it no longer tests any. */
    internal fun takePrepared(): List<TestedLink>? {
        preparing?.cancel()
        return prepared?.takeIf { it.isNotEmpty() }.also { prepared = null }
    }

    /** Leaves the connection to the video that's about to play. */
    internal fun stopTests() {
        tests.values.filter { it.isActive }.forEach { it.cancel() }
        tests.entries.removeAll { it.value.isCancelled }
    }

    /** How many players use these. A player's streams must outlast the preloader moving on to another title. */
    private var users = 0
    private var isClosed = false

    internal fun use() {
        users++
    }

    internal fun release() {
        users--
        if (isClosed && users == 0) scope.cancel()
    }

    /** Stops everything, once no player uses it any more. */
    internal fun close() {
        isClosed = true
        if (users == 0) scope.cancel()
    }

    private companion object {
        /** Nobody is waiting: slow plugins get their chance too. */
        const val PREPARE_WAIT_MS = 35_000L
        const val PREPARE_SETTLE_MS = 2_000L
    }
}

/**
 * Finds a title's streams while its page is open, so Play and the stream lists don't start from nothing.
 * Keeps those of one title: the page open, or the one being watched from it.
 */
class StreamPreloader(
    private val create: (WatchTarget, MediaType?, CoroutineScope) -> TitleStreams,
    /** What the best links are picked by, or null to leave them untested for now. */
    private val setup: suspend (TitleStreams) -> AutoPlaySetup? = { null },
    private val language: Flow<SubtitleLanguage?> = flowOf(null),
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var current: TitleStreams? = null
    private var starting: Job? = null

    /** The page of [target] is open. Starts after a moment, as pages are often only passed through. */
    fun prepare(target: WatchTarget, type: MediaType?, runtimeMinutes: Int?) {
        if (fresh(target, type) != null) return
        starting?.cancel()
        starting = scope.launch {
            delay(START_AFTER_MS)
            val streams = open(target, type)
            streams.prepare(setup(streams), language.first(), runtimeMinutes)
        }
    }

    /** The streams of [target], for playing it: those found so far, or a new search. [TitleStreams.release] them after. */
    fun take(target: WatchTarget, type: MediaType?): TitleStreams {
        starting?.cancel()
        return (fresh(target, type) ?: open(target, type)).also { it.use() }
    }

    /** No title is open any more. */
    fun stop() {
        starting?.cancel()
        current?.close()
        current = null
    }

    /** Links expire, so a page left open for long starts over. */
    private fun fresh(target: WatchTarget, type: MediaType?): TitleStreams? =
        current?.takeIf { it.target == target && it.type == type && now() - it.startedAt < FRESH_MS }

    private fun open(target: WatchTarget, type: MediaType?): TitleStreams {
        current?.close()
        return create(target, type, CoroutineScope(SupervisorJob() + Dispatchers.Main)).also { current = it }
    }

    private companion object {
        const val START_AFTER_MS = 700L
        const val FRESH_MS = 10 * 60_000L
    }
}
