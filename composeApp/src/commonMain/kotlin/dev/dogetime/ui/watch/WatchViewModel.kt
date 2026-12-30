package dev.dogetime.ui.watch

import kotlinx.coroutines.flow.flowOf
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.languageMatch
import dev.dogetime.domain.LanguageMatch
import dev.dogetime.core.TorrentDownloadManager
import dev.dogetime.core.Torrents
import dev.dogetime.core.UiState
import dev.dogetime.core.ViewModel
import dev.dogetime.core.parseSizeBytes
import dev.dogetime.core.runForUiState
import dev.dogetime.core.streamingSpaceBytes
import dev.dogetime.data.LinkSize
import dev.dogetime.data.MediaRepository
import dev.dogetime.data.OpenSubtitlesApi
import dev.dogetime.data.StremioSubtitlesApi
import dev.dogetime.data.SubdlApi
import dev.dogetime.data.addons.StreamAddon
import dev.dogetime.data.addons.StreamAddonRepository
import dev.dogetime.data.plugins.PluginStreams // nuvio-plugins
import dev.dogetime.data.StreamPart
import dev.dogetime.data.TorrentioApi
import dev.dogetime.data.mergedStreams
import dev.dogetime.data.WatchHistoryRepository
import dev.dogetime.domain.ConnectionSpeed
import dev.dogetime.domain.DownloadItem
import dev.dogetime.domain.MediaDetails
import dev.dogetime.ui.details.EpisodesState
import dev.dogetime.ui.player.inLanguage
import dev.dogetime.plugins.BlockedSite // nuvio-plugins
import dev.dogetime.ui.sitecheck.SiteAccess // nuvio-plugins
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine // nuvio-plugins
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import dev.dogetime.domain.MediaItem
import dev.dogetime.domain.MediaType
import dev.dogetime.domain.RememberedStream
import dev.dogetime.domain.StreamRating
import dev.dogetime.domain.Subtitle
import dev.dogetime.domain.SubtitleGroup
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.VideoSource
import dev.dogetime.domain.WatchTarget
import dev.dogetime.domain.extractInfoHash
import dev.dogetime.domain.rateStream
import dev.dogetime.domain.videoHeight
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Where the user is in the watch flow. */
sealed interface WatchStep {
    /** Choosing a source or the torrent list. */
    data object SourceMenu : WatchStep

    /** Playing a web source's page. */
    data class Source(val source: VideoSource) : WatchStep

    /** Browsing torrents. */
    data object Torrents : WatchStep

    /** Playing a torrent picked from the list. */
    data class Torrent(val pick: TorrentPick) : WatchStep
}

/** The stream you tapped download on, and the subtitles you can save with it. */
data class DownloadChoice(
    val option: TorrentOption,
    val subtitles: List<Subtitle> = emptyList(),
    val isLoadingSubtitles: Boolean = true,
    /** The stream's own subtitle in the user's language, picked at first. */
    val suggested: Subtitle? = null,
)

data class WatchUiState(
    val step: WatchStep = WatchStep.SourceMenu,
    /** The stream add-ons that can serve this title, in the user's order. */
    val addons: List<StreamAddon> = emptyList(),
    /** The add-on whose streams are shown. */
    val provider: StreamAddon? = null,
    /** The stream list for [provider]. */
    val torrents: UiState<List<TorrentOption>> = UiState.Loading,
    /** [torrents] is shown but more is on its way (plugins answering one by one). */
    val torrentsLoadingMore: Boolean = false,
    val downloadChoice: DownloadChoice? = null,
    /** A short message, e.g. that a download was queued. Clears itself after a few seconds. */
    val notice: String? = null,
    /** The stream last played for this movie or episode, here or on another signed-in device. */
    val remembered: RememberedStream? = null,
    /** Looking up a fresh link for [remembered] from its add-on. */
    val isResuming: Boolean = false,
    /** Still working out what to open: the last stream, or which add-on's list. */
    val isCheckingRemembered: Boolean = false,
    /** No installed add-on can list streams for this title (or torrents don't work here). */
    val noStreamSources: Boolean = false,
    /** The show's episodes, for the player's episode panel. Untouched for movies. */
    val episodePanel: EpisodePanelState = EpisodePanelState(),
    /** The title's logo and runtime, for the buffering screen. Null until looked up (or if that fails). */
    val art: TitleArt? = null,
    /** How fast torrents have run on this connection. Null until some have. */
    val connection: ConnectionSpeed? = null,
    /** The user's subtitle language: streams in it are listed first. Null when none is chosen. */
    val language: SubtitleLanguage? = null,
    /** Looking for a stream to play by itself, or trying one. */
    val isAutoPlaying: Boolean = false,
    /** The stream playing was opened without the user picking it: if it doesn't start, another is tried. */
    val canTryAnother: Boolean = false,
    /** Sites whose streams are missing until the user passes their check. */
    val blockedSites: List<BlockedSite> = emptyList(), // nuvio-plugins
    /** Sizes direct links' servers gave ("1.45 GB"), by [linkSizeKey]. */
    val linkSizes: Map<String, String> = emptyMap(),
)

/** One link can be listed once per quality, each with its own size. */
private fun TorrentOption.linkSizeKey(): String = "$quality $directUrl"

/** A direct link that came without a size. */
private val TorrentOption.lacksSize: Boolean get() = !isTorrent && size?.let(::parseSizeBytes) == null

/** [option] with the size its server gave, if it came without one. */
internal fun WatchUiState.withSize(option: TorrentOption): TorrentOption =
    if (option.lacksSize) linkSizes[option.linkSizeKey()]?.let { option.copy(size = it) } ?: option else option

/** How well [option] should play here (see [rateStream]). */
internal fun WatchUiState.rate(option: TorrentOption, target: WatchTarget): StreamRating? =
    rateStream(option, target, art?.runtimeMinutes, connection)

/** What the buffering screen needs of the title: its logo, and its runtime to size the buffer by. */
data class TitleArt(val logoUrl: String?, val runtimeMinutes: Int?)

/** "118 min" or "45 min per episode" as minutes. */
internal fun runtimeMinutes(runtime: String?): Int? =
    runtime?.trim()?.takeWhile { it.isDigit() }?.toIntOrNull()?.takeIf { it > 0 }

/** Every installed stream add-on, listed together as one provider. */
internal val TorrentsProvider = StreamAddon(id = "torrents", name = "Torrents", baseUrl = "")

/** How long one add-on may take before the Torrents list goes on without it. */
private const val ADDON_TIMEOUT_MS = 30_000L

/** A provider's stream list as it comes in. [finished] once every part of it has answered. */
internal data class StreamListProgress(
    val result: UiState<List<TorrentOption>> = UiState.Loading,
    val finished: Boolean = false,
)

/** The show and its selected season's episodes, loaded when the player's episode panel first opens. */
data class EpisodePanelState(
    val details: UiState<MediaDetails> = UiState.Loading,
    val episodes: EpisodesState = EpisodesState(),
)

/**
 * State behind [WatchScreen]: which step of the watch flow is shown, the torrent list for the
 * chosen provider, and queueing downloads with an optional subtitle.
 */
class WatchViewModel(
    private val target: WatchTarget,
    private val title: String,
    private val mediaItem: MediaItem?,
    private val backdropUrl: String?,
    private val torrentio: TorrentioApi,
    private val addonRepository: StreamAddonRepository,
    private val downloadManager: TorrentDownloadManager,
    private val stremioSubtitles: StremioSubtitlesApi,
    private val openSubtitles: OpenSubtitlesApi,
    private val subdl: SubdlApi,
    private val watchHistory: WatchHistoryRepository? = null,
    /** Opened from Continue Watching: play the last stream without showing the source menu. */
    private val resumeLastStream: Boolean = false,
    /** Looks up the show's episodes for the player's panel. Without it, there's no episode list. */
    private val media: MediaRepository? = null,
    private val plugins: PluginStreams? = null, // nuvio-plugins
    private val connectionSpeed: Flow<ConnectionSpeed?> = emptyFlow(),
    /** Picks and plays a stream instead of listing them. Null when the list was asked for. */
    private val autoPlay: AutoPlaySetup? = null,
    private val siteAccess: SiteAccess? = null, // nuvio-plugins
    /** See [WatchUiState.language]. */
    private val language: Flow<SubtitleLanguage?> = flowOf(null),
    /** Asks a direct link's server how big its video is. */
    private val findLinkSize: suspend (TorrentOption) -> LinkSize? = { null },
) : ViewModel() {

    private val _state = MutableStateFlow(WatchUiState(isCheckingRemembered = true))
    val state: StateFlow<WatchUiState> = _state.asStateFlow()

    /** Whether streams can be downloaded on this platform. */
    val canDownload: Boolean get() = downloadManager.isSupported

    /** Free space, in bytes, where downloads are saved, or null if unknown. */
    fun downloadSpaceBytes(): Long? = downloadManager.freeSpaceBytes()

    private val sizeLookups = Semaphore(SIZE_LOOKUPS_AT_ONCE)

    /** Links whose server was asked for the size, whether it said or not. */
    private val sizesAsked = mutableSetOf<String>()

    /** Looks up [option]'s size, for as long as its row is on screen: the list may be hundreds of links long. */
    suspend fun findSize(option: TorrentOption) {
        if (!option.lacksSize) return
        val key = option.linkSizeKey()
        sizeLookups.withPermit {
            if (key in sizesAsked) return
            val size = findLinkSize(option)
            sizesAsked += key
            if (size != null) _state.update { it.copy(linkSizes = it.linkSizes + (key to size.label)) }
        }
    }

    private var torrentsJob: Job? = null

    /**
     * Each provider's stream list, by add-on id: fetched for every provider in parallel as soon as
     * the screen opens, so picking a provider shows its list at once (or waits for the fetch already
     * running). A list that failed is fetched again the next time it's asked for.
     */
    private val streamLists = mutableMapOf<String, MutableStateFlow<StreamListProgress>>()
    private var resumeJob: Job? = null
    private var autoPlayJob: Job? = null

    /** Autoplay found nothing: a site the user unlocks is worth another try. */
    private var autoPlayGaveUp = false
    private var unlockJob: Job? = null

    /** Whether the stream autoplay is trying started. Null when it isn't trying one. */
    private var attempt: CompletableDeferred<Boolean>? = null

    /** Streams autoplay tried, by [FoundStream.key]. */
    private val triedStreams = mutableSetOf<String>()
    private var subtitlesJob: Job? = null
    private var noticeJob: Job? = null
    private var seasonsJob: Job? = null
    private var episodesJob: Job? = null

    private val isAnime: Boolean get() = mediaItem?.type == MediaType.Anime

    /** The installed stream add-ons that can serve this title. Their streams are listed together as [TorrentsProvider]. */
    private val torrentAddons: Flow<List<StreamAddon>> = addonRepository.addons.map { all -> all.filter { it.canServe(target) } }

    /** The providers offered for this title: "Torrents" (every add-on together), and "Direct links" with plugins. */
    private val sources: Flow<List<StreamAddon>> = run {
        var hasTorrents = torrentAddons.map { it.isNotEmpty() }
        plugins?.let { p -> hasTorrents = combine(hasTorrents, p.hasTorrentsFor(target, isAnime)) { a, b -> a || b } } // nuvio-plugins
        var flow = hasTorrents.map { if (it) listOf(TorrentsProvider) else emptyList() }
        plugins?.let { p -> flow = combine(flow, p.addonsFor(target)) { torrents, fromPlugins -> torrents + fromPlugins } } // nuvio-plugins
        flow
    }

    /**
     * The provider saved as [id] in the watch history. History from before the add-ons were listed
     * together names a single add-on: that's now part of "Torrents".
     */
    private suspend fun providerFor(id: String?): StreamAddon? {
        val all = sources.first()
        return all.firstOrNull { it.id == id } ?: all.firstOrNull { it.id == TorrentsProvider.id }?.takeIf { id != null }
    }

    /** [addon]'s streams for this title: everything found so far, each time more is found. */
    private fun streamUpdates(addon: StreamAddon): Flow<List<TorrentOption>> {
        plugins?.let { if (it.owns(addon)) return it.streamUpdates(target) } // nuvio-plugins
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
    private fun streamList(addon: StreamAddon, previous: List<TorrentOption> = emptyList()): StateFlow<StreamListProgress> {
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

    /** [addon]'s whole stream list, once every part of it has answered. */
    private suspend fun finishedList(addon: StreamAddon): UiState<List<TorrentOption>> =
        streamList(addon).first { it.finished }.result

    /** Whether the player can list this show's other episodes. */
    val hasEpisodes: Boolean get() = target is WatchTarget.Episode && media != null

    fun pickSource(source: VideoSource) {
        _state.update { it.copy(step = WatchStep.Source(source)) }
    }

    init {
        scope.launch {
            val key = historyKey()
            val remembered = watchHistory?.rememberedStream(key.type, key.id, key.season, key.episode)
                ?.takeIf { it.kind != RememberedStream.Kind.Torrent || Torrents.isSupported }
            // Unless "Change source" was pressed while this was looked up.
            // The spinner stays up until the stream is opened, so the menu never flashes by.
            val stillWaiting = _state.value.isCheckingRemembered
            _state.update { it.copy(remembered = remembered, isCheckingRemembered = stillWaiting) }
            val picksItself = autoPlay != null && Torrents.isSupported && autoPlay.enabled.first()
            if (picksItself && _state.value.isCheckingRemembered) {
                _state.update { it.copy(canTryAnother = true) }
            }
            when {
                !stillWaiting || !_state.value.isCheckingRemembered -> Unit
                (resumeLastStream || picksItself) && remembered != null -> resumeRemembered()
                // A new episode: carry on with what the show was last watched with.
                resumeLastStream -> continueWithPreviousStream(key)
                // From the title's page: straight to the stream list, of the add-on used last time.
                picksItself -> startAutoPlay()
                else -> openDefaultTorrents(remembered?.addonId)
            }
        }
        siteAccess?.let { access -> // nuvio-plugins
            val openedAt = Clock.System.now().toEpochMilliseconds()
            scope.launch {
                access.blocked.collect { sites -> _state.update { it.copy(blockedSites = sites.filter { site -> site.metAt >= openedAt }) } }
            }
            // Web pages stay out of a playing video's way.
            scope.launch {
                _state.map { it.step is WatchStep.Torrent || it.step is WatchStep.Source }.distinctUntilChanged()
                    .collectLatest { playing -> if (playing) access.hold() }
            }
        }
        scope.launch {
            connectionSpeed.collect { speed -> _state.update { it.copy(connection = speed) } }
        }
        scope.launch {
            language.collect { chosen -> _state.update { it.copy(language = chosen) } }
        }
        media?.let { repository ->
            scope.launch {
                val key = historyKey()
                val details = runForUiState { repository.details(key.type, key.id) }
                if (details is UiState.Success) {
                    _state.update { it.copy(art = TitleArt(details.data.logoUrl, runtimeMinutes(details.data.runtime))) }
                }
            }
        }
        scope.launch {
            sources.collect { usable ->
                // Start every provider's list now (plugins included), instead of when it's picked.
                if (Torrents.isSupported) usable.forEach { streamList(it) }
                _state.update { state ->
                    state.copy(addons = usable, provider = state.provider?.let { p -> usable.firstOrNull { it.id == p.id } })
                }
            }
        }
    }

    /** Looks for the best stream and plays it, going on to the next while they don't start. */
    private fun startAutoPlay() {
        val setup = autoPlay ?: return
        autoPlayJob?.cancel()
        _state.update { it.copy(isAutoPlaying = true, canTryAnother = true) }
        showAutoPlaySearch()
        autoPlayJob = scope.launch {
            val search = MutableStateFlow(StreamSearch())
            val searching = launch { collectStreams(search) }
            val wish = QualityWish(setup.preferredQuality.first(), setup.screenHeight)
            val chosen = language.first()
            var attemptsLeft = MAX_ATTEMPTS

            /** Tries [streams] in order until one starts. */
            suspend fun playFirstOf(streams: List<FoundStream>): Boolean {
                for (stream in streams) {
                    if (attemptsLeft == 0) return false
                    if (!triedStreams.add(stream.key)) continue
                    attemptsLeft--
                    if (tryStream(stream)) return true
                    showAutoPlaySearch()
                }
                return false
            }

            val links = fastestDirectLinks(
                search, wish, setup.maxLinkTests(), { _state.value.art?.runtimeMinutes }, setup.testLink, LINKS_WAIT_MS, LINKS_SETTLE_MS, chosen,
            )
            val (fastLinks, slowLinks) = links.partition { it.keepsUp(_state.value.art?.runtimeMinutes) }
            val inLanguage = fastLinks.map { it.stream }.filter { it.option.languageMatch(chosen) == LanguageMatch.Same }
            // In the chosen language first, torrents included. Without one, every link counts as in it.
            val started = playFirstOf(inLanguage.take(MAX_ATTEMPTS - 1)) || // a torrent gets a turn too
                chosen != null && playFirstOf(torrentsIn(chosen, search, wish, if (fastLinks.isEmpty()) TORRENTS_WAIT_MS else LANGUAGE_WAIT_MS)) ||
                playFirstOf(fastLinks.map { it.stream }.minus(inLanguage).take(maxOf(1, attemptsLeft - 1))) ||
                playFirstOf(findTorrents(search, wish, chosen)) ||
                playFirstOf(slowLinks.map { it.stream })
            searching.cancel()
            if (started) {
                _state.update { it.copy(isAutoPlaying = false, canTryAnother = false) }
            } else {
                stopAutoPlay()
                autoPlayGaveUp = true
                showNotice(
                    if (_state.value.blockedSites.isEmpty()) "Nothing could be started automatically. Pick a stream."
                    else "Nothing could be started yet. Unlock a site, or pick a stream.",
                )
                // Not in this job, which was just stopped.
                scope.launch { openDefaultTorrents(null) }
            }
        }
    }

    private fun showAutoPlaySearch() = _state.update { it.copy(step = WatchStep.SourceMenu, isCheckingRemembered = true, isResuming = false) }

    /** Keeps [into] up to date with every provider's list, each provider added as it's known. */
    private suspend fun collectStreams(into: MutableStateFlow<StreamSearch>) = sources.collectLatest { providers ->
        if (providers.isEmpty()) {
            into.value = StreamSearch(finished = true)
            return@collectLatest
        }
        combine(providers.map { provider -> streamList(provider).map { provider.id to it } }) { lists ->
            StreamSearch(
                streams = lists.flatMap { (id, list) -> (list.result as? UiState.Success)?.data.orEmpty().map { FoundStream(it, id) } },
                finished = lists.all { it.second.finished },
            )
        }.collect { into.value = it }
    }

    /** The torrents in [language] that should keep up, best first. Waits up to [waitMs] for one. */
    private suspend fun torrentsIn(language: SubtitleLanguage, search: StateFlow<StreamSearch>, wish: QualityWish, waitMs: Long): List<FoundStream> {
        val freeSpace = withContext(Dispatchers.Default) { streamingSpaceBytes() }
        fun found(now: StreamSearch) = now.streams.bestTorrents(wish, freeSpace, language) { _state.value.rate(it, target) }
            .filter { it.rating != StreamRating.WillBuffer && it.stream.option.languageMatch(language) == LanguageMatch.Same }
        withTimeoutOrNull(waitMs) { search.first { it.finished || found(it).isNotEmpty() } }
        return found(search.value).map { it.stream }
    }

    /** The torrents to try, best first: at once when one will play smoothly in the wanted quality, else after a wait for more. */
    private suspend fun findTorrents(search: StateFlow<StreamSearch>, wish: QualityWish, language: SubtitleLanguage?): List<FoundStream> {
        val freeSpace = withContext(Dispatchers.Default) { streamingSpaceBytes() }
        val found = combine(search, _state.map { it.art to it.connection }.distinctUntilChanged()) { now, _ ->
            now.finished to now.streams.bestTorrents(wish, freeSpace, language) { _state.value.rate(it, target) }
        }
        val ready = withTimeoutOrNull(TORRENTS_WAIT_MS) {
            found.first { (finished, best) ->
                finished || best.firstOrNull()?.let { it.rating == StreamRating.Smooth && wish.isPreferred(it.stream.option.videoHeight) } == true
            }
        }
        // Nothing yet at all: then the first ones to come.
        val (_, best) = ready ?: found.first { (finished, best) -> finished || best.isNotEmpty() }
        return best.map { it.stream }
    }

    /** Opens [stream] and waits until it plays (true) or turns out not to. */
    private suspend fun tryStream(stream: FoundStream): Boolean {
        val outcome = CompletableDeferred<Boolean>()
        attempt = outcome
        _state.update { it.copy(step = WatchStep.Torrent(pickFor(stream.option, stream.addonId)), isCheckingRemembered = false) }
        return try {
            outcome.await()
        } finally {
            if (attempt === outcome) attempt = null
        }
    }

    /** The stream opened by itself plays: from now on, its problems are shown rather than skipped. */
    fun onStreamStarted() {
        attempt?.complete(true) ?: _state.update { it.copy(canTryAnother = false) }
    }

    /** The stream opened by itself doesn't start: on to the next, or when it was the remembered one, to the best. */
    fun onStreamFailed() {
        if (!_state.value.canTryAnother) return
        val trying = attempt
        if (trying != null) {
            trying.complete(false)
        } else {
            (_state.value.step as? WatchStep.Torrent)?.pick?.let { triedStreams += streamKey(it.directUrl, it.magnet, it.fileIndex, it.fileName) }
            startAutoPlay()
        }
    }

    /** The user takes over. */
    private fun stopAutoPlay() {
        autoPlayGaveUp = false
        attempt = null
        autoPlayJob?.cancel()
        _state.update { it.copy(isAutoPlaying = false, canTryAnother = false) }
    }

    /** The user does [site]'s check. Its streams then join the list, and autoplay tries again if it had found nothing. */
    fun unlockSite(site: BlockedSite) { // nuvio-plugins
        val access = siteAccess ?: return
        if (unlockJob?.isActive == true) return
        unlockJob = scope.launch {
            if (!access.unlock(site)) return@launch
            // Hayase's sites are in the torrents list, for anime.
            sources.first().filter { plugins?.owns(it) == true || ((isAnime || target.kitsuId != null) && it.id == TorrentsProvider.id) }.forEach { addon ->
                val before = (streamLists.remove(addon.id)?.value?.result as? UiState.Success)?.data.orEmpty()
                streamList(addon, before)
            }
            if (autoPlayGaveUp && _state.value.step == WatchStep.Torrents) startAutoPlay() else _state.value.provider?.let(::showList)
        }
    }

    fun openTorrents(provider: StreamAddon) {
        _state.update { it.copy(step = WatchStep.Torrents) }
        selectProvider(provider)
    }

    fun selectProvider(provider: StreamAddon) {
        _state.update { it.copy(provider = provider) }
        showList(provider)
    }

    /** Fetches the chosen provider's list again (Retry), unless a fetch is already running. */
    fun loadTorrents() {
        val provider = _state.value.provider ?: return
        if (streamLists[provider.id]?.value?.finished != false) streamLists.remove(provider.id)
        showList(provider)
    }

    /** Shows [provider]'s list: at once when it's already fetched, and growing while more comes in. */
    private fun showList(provider: StreamAddon) {
        torrentsJob?.cancel()
        val list = streamList(provider)
        // Undispatched, so a list that's already there replaces the previous provider's at once.
        torrentsJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            list.collect { progress ->
                _state.update {
                    if (it.provider?.id != provider.id) it
                    else it.copy(torrents = progress.result, torrentsLoadingMore = !progress.finished && progress.result is UiState.Success)
                }
            }
        }
    }

    fun playTorrent(option: TorrentOption) {
        stopAutoPlay()
        val pick = pickFor(option, _state.value.provider?.id)
        _state.update { it.copy(step = WatchStep.Torrent(pick)) }
    }

    private fun pickFor(option: TorrentOption, addonId: String?): TorrentPick {
        val episode = target as? WatchTarget.Episode
        return TorrentPick(
            option.magnet, option.fileName, option.fileIndex, episode?.season, episode?.episode,
            directUrl = option.directUrl, headers = option.headers, hidesSeeking = option.hidesSeeking,
            remembered = RememberedStream.of(option, addonId),
            subtitles = option.subtitles,
        )
    }

    /**
     * Opens [WatchUiState.remembered] again. A direct link is asked for again from its add-on
     * when that's installed here, since such links often expire; the saved one is the fallback.
     */
    fun resumeRemembered() {
        val remembered = _state.value.remembered ?: return
        val episode = target as? WatchTarget.Episode
        when (remembered.kind) {
            RememberedStream.Kind.Web -> {
                val source = remembered.videoSource ?: return backToSourceMenu()
                _state.update { it.copy(step = WatchStep.Source(source), isCheckingRemembered = false) }
            }
            RememberedStream.Kind.Torrent -> {
                val magnet = remembered.magnet ?: return backToSourceMenu()
                val pick = TorrentPick(magnet, remembered.fileName, remembered.fileIndex, episode?.season, episode?.episode, remembered = remembered)
                _state.update { it.copy(step = WatchStep.Torrent(pick), isCheckingRemembered = false) }
            }
            RememberedStream.Kind.Direct -> {
                if (resumeJob?.isActive == true) return
                _state.update { it.copy(isResuming = true, isCheckingRemembered = false) }
                resumeJob = scope.launch {
                    val fresh = freshLink(remembered)
                    val pick = fresh?.let {
                        TorrentPick(it.magnet, it.fileName, it.fileIndex, episode?.season, episode?.episode, it.directUrl, it.headers, it.hidesSeeking, remembered, it.subtitles)
                    } ?: TorrentPick(
                        "", remembered.fileName, remembered.fileIndex, episode?.season, episode?.episode,
                        remembered.url, remembered.headers, remembered = remembered,
                    )
                    _state.update { it.copy(isResuming = false, step = WatchStep.Torrent(pick)) }
                }
            }
        }
    }

    /**
     * Opens this episode the way the show's previous one was watched: the same web source, or the
     * same add-on. From an add-on, the same torrent plays when it has this episode too (a season
     * pack); otherwise its list for this episode is shown. With nothing to go on, the menu shows.
     */
    private suspend fun continueWithPreviousStream(key: HistoryKey) {
        val previous = if (target is WatchTarget.Episode) watchHistory?.latestRememberedStream(key.type, key.id) else null
        val source = previous?.videoSource
        if (previous?.kind == RememberedStream.Kind.Web && source != null) {
            _state.update { it.copy(step = WatchStep.Source(source), isCheckingRemembered = false) }
            return
        }
        val addon = providerFor(previous?.addonId)
        if (previous == null || addon == null || (previous.kind == RememberedStream.Kind.Torrent && !Torrents.isSupported)) {
            if (_state.value.canTryAnother) startAutoPlay() else openDefaultTorrents(previous?.addonId)
            return
        }
        // Only a torrent can have this episode too.
        if (_state.value.canTryAnother && previous.kind != RememberedStream.Kind.Torrent) return startAutoPlay()
        val streams = finishedList(addon)
        if (!_state.value.isCheckingRemembered) return // the user went to the list meanwhile
        val hash = previous.magnet?.let(::extractInfoHash)?.lowercase()
        val samePack = (streams as? UiState.Success)?.data?.firstOrNull {
            hash != null && it.isTorrent && extractInfoHash(it.magnet).lowercase() == hash
        }
        if (samePack == null && _state.value.canTryAnother) return startAutoPlay()
        val step = samePack?.let { WatchStep.Torrent(pickFor(it, addon.id)) } ?: WatchStep.Torrents
        _state.update { it.copy(provider = addon, torrents = streams, torrentsLoadingMore = false, isCheckingRemembered = false, step = step) }
    }

    /** The same file from the same add-on, with a link fetched now. Null when it can't be found. */
    private suspend fun freshLink(remembered: RememberedStream): TorrentOption? {
        // Read the installed add-ons directly: on a resume at start-up the state may not have them yet.
        val addon = providerFor(remembered.addonId) ?: return null
        val name = remembered.fileName ?: return null
        return try {
            (finishedList(addon) as? UiState.Success)?.data
                ?.firstOrNull { it.directUrl != null && (it.fileName ?: it.release) == name }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private data class HistoryKey(val type: MediaType, val id: Int, val season: Int?, val episode: Int?)

    /** Where the player saves this target's progress (see [downloadItemFor] for the type). */
    private fun historyKey(): HistoryKey {
        val type = mediaItem?.type ?: if (target is WatchTarget.Movie) MediaType.Movie else MediaType.Tv
        return when (target) {
            is WatchTarget.Movie -> HistoryKey(type, mediaItem?.id ?: target.id, null, null)
            is WatchTarget.Episode -> HistoryKey(type, mediaItem?.id ?: target.showId, target.season, target.episode)
        }
    }

    /**
     * The stream list of [preferredAddonId] when it can serve this title, else of the first add-on
     * that can. With none (or no torrent support here), says so instead.
     */
    private suspend fun openDefaultTorrents(preferredAddonId: String?) {
        val addon = providerFor(preferredAddonId) ?: sources.first().firstOrNull()
        if (addon == null || !Torrents.isSupported) {
            _state.update { it.copy(step = WatchStep.SourceMenu, isCheckingRemembered = false, isResuming = false, noStreamSources = true) }
            return
        }
        _state.update { it.copy(step = WatchStep.Torrents, provider = addon, isCheckingRemembered = false, isResuming = false) }
        showList(addon)
    }

    /**
     * Makes sure the player's source panel has a stream list: when the player was opened straight
     * from a remembered stream, no list was loaded yet. A failed list is tried again.
     */
    fun loadSourcesForPanel() {
        val state = _state.value
        if (state.provider == null) {
            val playing = (state.step as? WatchStep.Torrent)?.pick?.remembered?.addonId
            val addon = state.addons.firstOrNull { it.id == (playing ?: state.remembered?.addonId) }
                ?: state.addons.firstOrNull { it.id == TorrentsProvider.id && state.remembered?.addonId != null }
                ?: state.addons.firstOrNull() ?: return
            selectProvider(addon)
            return
        }
        val needsList = state.torrents is UiState.Error || (state.torrents is UiState.Loading && torrentsJob?.isActive != true)
        if (needsList) loadTorrents()
    }

    /** Plays [option] from the player's panel, unless it's what's playing already. */
    fun switchSource(option: TorrentOption) {
        val current = (_state.value.step as? WatchStep.Torrent)?.pick
        if (current != null && current.isSameStream(option)) return
        playTorrent(option)
    }

    /** How far each episode of the show was watched (season to episode), for the episode panel. */
    val episodeProgress: StateFlow<Map<Pair<Int, Int>, Float>> by lazy {
        val key = historyKey()
        (watchHistory?.observeByMedia(key.type, key.id) ?: emptyFlow())
            .map { list ->
                list.mapNotNull { item ->
                    val s = item.season
                    val e = item.episode
                    if (s != null && e != null && item.progress > 0f) (s to e) to item.progress else null
                }.toMap()
            }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    }

    /** Loads the show and the playing episode's season, the first time the episode panel opens. */
    fun loadEpisodePanel() {
        val episode = target as? WatchTarget.Episode ?: return
        val repository = media ?: return
        val panel = _state.value.episodePanel
        if (seasonsJob?.isActive == true) return
        if (panel.details is UiState.Success) {
            if (panel.episodes.content is UiState.Error) panel.episodes.seasonNumber?.let(::selectEpisodeSeason)
            return
        }
        _state.update { it.copy(episodePanel = EpisodePanelState()) }
        seasonsJob = scope.launch {
            val details = runForUiState { repository.details(historyKey().type, episode.showId) }
            _state.update { it.copy(episodePanel = it.episodePanel.copy(details = details)) }
            if (details is UiState.Success) {
                val seasons = details.data.seasons
                val season = seasons.firstOrNull { it.number == episode.season }?.number
                    ?: seasons.firstOrNull()?.number
                    ?: episode.season
                selectEpisodeSeason(season)
            }
        }
    }

    fun selectEpisodeSeason(season: Int) {
        val episode = target as? WatchTarget.Episode ?: return
        val repository = media ?: return
        val current = _state.value.episodePanel.episodes
        if (current.seasonNumber == season && current.content is UiState.Success) return
        episodesJob?.cancel()
        _state.update { it.copy(episodePanel = it.episodePanel.copy(episodes = EpisodesState(season, UiState.Loading))) }
        episodesJob = scope.launch {
            val episodes = runForUiState { repository.episodes(episode.showId, season, historyKey().type) }
            _state.update { it.copy(episodePanel = it.episodePanel.copy(episodes = EpisodesState(season, episodes))) }
        }
    }

    /** Back to the stream list ("Change source"), opening one if none was yet. */
    fun backToTorrents() {
        resumeJob?.cancel()
        stopAutoPlay()
        val state = _state.value
        if (state.provider != null) {
            _state.update { it.copy(step = WatchStep.Torrents, isResuming = false, isCheckingRemembered = false) }
            return
        }
        scope.launch { openDefaultTorrents(state.remembered?.addonId) }
    }

    /** There's no source menu any more: "Change source" goes to the stream list. */
    fun backToSourceMenu() = backToTorrents()

    /** Opens the download dialog for [option] and looks for subtitles to save with it. */
    fun chooseDownload(option: TorrentOption) {
        // The stream's own come first, without waiting for the search.
        _state.update {
            it.copy(
                downloadChoice = DownloadChoice(
                    option, option.subtitles,
                    isLoadingSubtitles = option.subtitles.isEmpty(),
                    suggested = it.language?.let(option.subtitles::inLanguage),
                ),
            )
        }
        subtitlesJob?.cancel()
        subtitlesJob = scope.launch {
            val subtitles = findSubtitles()
            _state.update { state ->
                state.copy(downloadChoice = state.downloadChoice?.copy(subtitles = option.subtitles + subtitles, isLoadingSubtitles = false))
            }
        }
    }

    fun dismissDownload() {
        subtitlesJob?.cancel()
        _state.update { it.copy(downloadChoice = null) }
    }

    /** Queues [option] for download, with [subtitle] saved next to it if one was picked. */
    fun download(option: TorrentOption, subtitle: Subtitle?) {
        if (!canDownload) return
        downloadManager.startDownload(downloadItemFor(target, title, mediaItem, backdropUrl, option), subtitle)
        val withSubtitle = subtitle?.let { " with ${it.language} subtitles" }.orEmpty()
        dismissDownload()
        showNotice("Download queued: $title$withSubtitle")
    }

    private fun showNotice(message: String) {
        noticeJob?.cancel()
        _state.update { it.copy(notice = message) }
        noticeJob = scope.launch {
            delay(NOTICE_DURATION_MS)
            _state.update { it.copy(notice = null) }
        }
    }

    /**
     * Subtitles for the download dialog. Providers are tried in order until one has results:
     * the Stremio add-ons first, since they have no rate limit.
     */
    private suspend fun findSubtitles(): List<Subtitle> {
        val providers: List<suspend (WatchTarget) -> List<SubtitleGroup>> = listOf(
            { stremioSubtitles.search(it) },
            { openSubtitles.search(it) },
            { subdl.search(it) },
        )
        for (search in providers) {
            val found = try {
                search(target).flatMap { it.subtitles }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("Subtitle search for the download dialog failed: ${e.message}")
                emptyList()
            }
            if (found.isNotEmpty()) return found.distinctBy { "${it.language}-${it.releaseName}" }
        }
        return emptyList()
    }

    private companion object {
        const val NOTICE_DURATION_MS = 4_000L

        /** Few enough not to be taken for a bot, or to get in the way of a playing video. */
        const val SIZE_LOOKUPS_AT_ONCE = 3

        /** Streams autoplay tries before it leaves the choice to the user. */
        const val MAX_ATTEMPTS = 4

        /** How long direct links are looked for and tested before torrents get their turn. */
        const val LINKS_WAIT_MS = 10_000L

        /** How long others may still beat a fast link. */
        const val LINKS_SETTLE_MS = 2_000L
        const val TORRENTS_WAIT_MS = 5_000L

        /** How long a torrent in the chosen language is waited for while there are links that aren't in it. */
        const val LANGUAGE_WAIT_MS = 2_000L
    }
}

/**
 * The [DownloadItem] for downloading [option] of [target]. Its id is the torrent's info hash,
 * plus the episode and file for episodes, since one season pack can hold many of them. Links change each
 * time they're listed, so a direct one goes by its title and name: picking it again carries on with it.
 */
internal fun downloadItemFor(
    target: WatchTarget,
    title: String,
    mediaItem: MediaItem?,
    backdropUrl: String?,
    option: TorrentOption,
    now: Long = Clock.System.now().toEpochMilliseconds(),
): DownloadItem {
    val episode = target as? WatchTarget.Episode
    val hash = if (option.isTorrent) extractInfoHash(option.magnet) else {
        val media = if (episode != null) "${episode.showId}s${episode.season}e${episode.episode}" else "${(target as WatchTarget.Movie).id}"
        val stream = listOf(mediaItem?.type, option.addonName, option.site, option.release, option.quality).joinToString("|")
        "link_${media}_${stream.hashCode().toUInt().toString(16)}"
    }
    val id = if (episode != null) {
        "${hash}_s${episode.season}e${episode.episode}_${option.fileIndex ?: option.fileName?.hashCode() ?: 0}"
    } else {
        "${hash}_movie"
    }
    return DownloadItem(
        id = id,
        title = title,
        // The media's own type, so anime (whose id is a Kitsu id) is saved as Anime and shares
        // watch history with streaming instead of landing under a TV show or movie that happens
        // to have the same TMDB id.
        mediaType = mediaItem?.type ?: when (target) {
            is WatchTarget.Movie -> MediaType.Movie
            is WatchTarget.Episode -> MediaType.Tv
        },
        mediaId = when (target) {
            is WatchTarget.Movie -> target.id
            is WatchTarget.Episode -> target.showId
        },
        season = episode?.season,
        episode = episode?.episode,
        posterUrl = mediaItem?.posterUrl,
        backdropUrl = backdropUrl,
        magnet = option.magnet,
        infoHash = hash,
        fileName = option.fileName,
        fileIndex = option.fileIndex,
        quality = option.quality,
        createdAt = now,
        directUrl = option.directUrl,
        headers = option.headers,
    )
}
