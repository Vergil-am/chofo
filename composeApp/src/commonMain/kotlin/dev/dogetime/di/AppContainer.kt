package dev.dogetime.di

import dev.dogetime.core.TorrentDownloadManager
import dev.dogetime.core.Torrents
import dev.dogetime.domain.MediaType
import dev.dogetime.domain.WatchTarget
import dev.dogetime.ui.setup.SetupChoices
import dev.dogetime.ui.watch.StreamPreloader
import dev.dogetime.ui.watch.TitleStreams
import dev.dogetime.core.isMeteredConnection
import dev.dogetime.core.screenHeightPixels
import dev.dogetime.core.torrentSpeedSamples
import dev.dogetime.core.torrentsEnded
import dev.dogetime.data.ConnectionSpeedRepository
import dev.dogetime.data.ConnectionSpeedTest
import dev.dogetime.data.measureDownloadSpeed
import dev.dogetime.data.directLinkSize
import dev.dogetime.data.testDirectLink
import dev.dogetime.data.DownloadRepository
import dev.dogetime.data.FavoritesRepository
import dev.dogetime.data.KitsuApi
import dev.dogetime.data.KitsuMappingRepository
import dev.dogetime.data.MediaRepository
import dev.dogetime.data.OfflineCopyFinder
import dev.dogetime.data.PreferencesRepository
import dev.dogetime.data.OpenSubtitlesApi
import dev.dogetime.data.StremioSubtitlesApi
import dev.dogetime.data.SubdlApi
import dev.dogetime.data.SubtitleDownloader
import dev.dogetime.data.TmdbApi
import dev.dogetime.data.TorrentioApi
import dev.dogetime.data.addons.StreamAddonRepository
import dev.dogetime.data.plugins.DefaultPluginRepositories // nuvio-plugins
import dev.dogetime.data.plugins.FirstRunPluginRepositories // nuvio-plugins
import dev.dogetime.data.plugins.LaterDefaultPluginRepositories // nuvio-plugins
import dev.dogetime.data.plugins.PluginLaunchCheck // nuvio-plugins
import dev.dogetime.data.plugins.PluginStreams // nuvio-plugins
import dev.dogetime.data.plugins.PreferencePluginStorage // nuvio-plugins
import dev.dogetime.data.plugins.ReportingPluginEngine // nuvio-plugins
import dev.dogetime.plugins.PluginEnvironment // nuvio-plugins
import dev.dogetime.plugins.PluginManager // nuvio-plugins
import dev.dogetime.plugins.SiteChecks // nuvio-plugins
import dev.dogetime.plugins.createPluginEngine // nuvio-plugins
import dev.dogetime.ui.sitecheck.SiteAccess // nuvio-plugins
import dev.dogetime.ui.sitecheck.SiteCheckPrompt // nuvio-plugins
import dev.dogetime.data.UpdateChecker
import dev.dogetime.data.StatsRepository
import dev.dogetime.data.WatchHistoryRepository
import dev.dogetime.data.WatchlistRepository
import dev.dogetime.data.NextEpisodeFinder
import dev.dogetime.data.CompletionTracker
import dev.dogetime.data.YtsSubsApi
import dev.dogetime.data.createHttpClient
import dev.dogetime.data.sync.AccountRepository
import dev.dogetime.data.sync.ChofoApi
import dev.dogetime.data.sync.WatchSync
import dev.dogetime.Secrets
import dev.dogetime.data.local.createDatabase
import dev.dogetime.ui.player.PlaybackSource
import dev.dogetime.ui.player.PlayerViewModel
import dev.dogetime.ui.watch.AutoPlaySetup
import dev.dogetime.ui.watch.WatchViewModel
import dev.dogetime.navigation.Destination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Manual dependency container. Created once in App() and passed down to the screens. */
class AppContainer {
    private val httpClient = createHttpClient()
    private val database = createDatabase()

    /** For work that must finish even after the screen that started it is gone. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val kitsuMapping: KitsuMappingRepository = KitsuMappingRepository(httpClient).apply { warmUp() }
    val kitsuApi: KitsuApi = KitsuApi(httpClient)
    val repository: MediaRepository = MediaRepository(TmdbApi(httpClient), kitsuApi)
    val torrentio: TorrentioApi = TorrentioApi(httpClient)
    val streamAddons: StreamAddonRepository = StreamAddonRepository(database.preferenceDao(), httpClient)
    val siteCheckPrompt = SiteCheckPrompt() // nuvio-plugins
    private val siteChecks = SiteChecks(PreferencePluginStorage(database.preferenceDao()), prompter = siteCheckPrompt) // nuvio-plugins
    val siteAccess = SiteAccess(siteChecks, siteCheckPrompt) // nuvio-plugins
    val plugins: PluginManager = PluginManager( // nuvio-plugins
        httpClient, // nuvio-plugins
        PreferencePluginStorage(database.preferenceDao()), // nuvio-plugins
        createPluginEngine(httpClient, PluginEnvironment(Secrets.TMDB_API_KEY, { key, line -> println("[plugin $key] $line") }, siteChecks))?.let { ReportingPluginEngine(it, siteChecks) }, // nuvio-plugins
        appScope, // nuvio-plugins
        DefaultPluginRepositories, // nuvio-plugins
        LaterDefaultPluginRepositories, // nuvio-plugins
        FirstRunPluginRepositories, // nuvio-plugins
    ) // nuvio-plugins
    val pluginLaunchCheck = PluginLaunchCheck(plugins, siteAccess.blocked) // nuvio-plugins
    val subdl: SubdlApi = SubdlApi(httpClient, kitsuMapping)
    val openSubtitles: OpenSubtitlesApi = OpenSubtitlesApi(httpClient, kitsuMapping)
    val ytsSubs: YtsSubsApi = YtsSubsApi(httpClient, kitsuMapping)
    val stremioSubtitles: StremioSubtitlesApi = StremioSubtitlesApi(httpClient, kitsuMapping)
    val favorites: FavoritesRepository = FavoritesRepository(database.favoriteDao())
    val watchHistory: WatchHistoryRepository = WatchHistoryRepository(database.watchHistoryDao(), appScope)
    val watchlist: WatchlistRepository = WatchlistRepository(database.watchlistDao())
    val nextEpisodes: NextEpisodeFinder = NextEpisodeFinder(repository)
    val completion: CompletionTracker = CompletionTracker(watchlist, nextEpisodes, appScope)
    val updateChecker: UpdateChecker = UpdateChecker(httpClient)
    val preferences: PreferencesRepository = PreferencesRepository(database.preferenceDao(), appScope)

    // Before the download manager, which may carry on with downloads (and measure them) right away.
    private val connectionSpeed = ConnectionSpeedRepository(database.preferenceDao()).also {
        appScope.launch { it.keep(torrentSpeedSamples) }
    }
    val speedTest: ConnectionSpeedTest = ConnectionSpeedTest(
        speeds = connectionSpeed,
        enabled = preferences.observeSpeedTestEnabled(),
        measure = { measureDownloadSpeed(httpClient) },
    ).also {
        appScope.launch { it.afterTorrents(torrentsEnded) }
    }

    val chofoApi = ChofoApi(Secrets.CHOFO_API_URL)
    val accounts: AccountRepository = AccountRepository(chofoApi, database.preferenceDao(), appScope)
    val watchSync: WatchSync = WatchSync(
        api = chofoApi,
        accounts = accounts,
        dao = database.watchHistoryDao(),
        prefs = database.preferenceDao(),
        media = repository,
        appScope = appScope,
        watchlist = database.watchlistDao(),
        activityDays = database.activityDayDao(),
    ).also {
        watchHistory.listener = it
        watchlist.listener = it
    }

    /** What the user finished, and their daily streak (Library › Stats). */
    val stats: StatsRepository = StatsRepository(database.watchLogDao(), database.activityDayDao()).also {
        it.onNewDay = watchSync::onActivityDay
    }

    val downloadRepository: DownloadRepository = DownloadRepository(database.downloadDao())
    val subtitleDownloader: SubtitleDownloader = SubtitleDownloader(
        openSubtitles = openSubtitles,
        subdl = subdl,
        ytsSubs = ytsSubs,
        stremioSubtitles = stremioSubtitles,
    )
    val downloadManager: TorrentDownloadManager = TorrentDownloadManager(
        repository = downloadRepository,
        subtitleDownloader = subtitleDownloader,
        httpClient = httpClient,
    )

    val offlineCopies: OfflineCopyFinder = OfflineCopyFinder(downloadRepository, downloadManager)

    fun playerViewModel(source: PlaybackSource, startFromBeginning: Boolean = false): PlayerViewModel = PlayerViewModel(
        source = source,
        watchHistory = watchHistory,
        downloadManager = downloadManager,
        subtitleDownloader = subtitleDownloader,
        kitsuMapping = kitsuMapping,
        stremioSubtitles = stremioSubtitles,
        subdl = subdl,
        openSubtitles = openSubtitles,
        ytsSubs = ytsSubs,
        watchlist = watchlist,
        startFromBeginning = startFromBeginning,
        completion = completion,
        subtitleLanguage = preferences.observeSubtitleLanguage(),
    )

    private fun autoPlaySetup() = AutoPlaySetup(
        enabled = preferences.observeAutoPlayEnabled(),
        preferredQuality = preferences.observePreferredQuality(),
        screenHeight = screenHeightPixels(),
        testLink = { withContext(Dispatchers.Default) { testDirectLink(httpClient, it) } },
        maxLinkTests = { if (isMeteredConnection()) 3 else 8 },
    )

    /** Looks for a title's streams as soon as its page is open. */
    val streamPreloader: StreamPreloader = StreamPreloader(
        create = { target, type, scope ->
            TitleStreams(
                target, type, scope, torrentio, streamAddons,
                PluginStreams(plugins), // nuvio-plugins
                preferences.observeTorrentsEnabled(),
            )
        },
        // Testing links downloads a few MB per title: on mobile data that waits for Play. And there's nothing to
        // choose when Play opens the stream list, or the stream watched last time.
        setup = { streams ->
            val chosenAlready = when (val target = streams.target) {
                is WatchTarget.Movie -> watchHistory.rememberedStream(streams.type ?: MediaType.Movie, target.id, null, null)
                is WatchTarget.Episode -> watchHistory.rememberedStream(streams.type ?: MediaType.Tv, target.showId, target.season, target.episode)
            }
            if (chosenAlready != null || isMeteredConnection() || !preferences.observeAutoPlayEnabled().first()) null else autoPlaySetup()
        },
        language = preferences.observeSubtitleLanguage(),
    )

    /** The page of what Play would play is open: its streams are looked for, unless it's downloaded. */
    suspend fun preloadStreams(target: WatchTarget, title: String, type: MediaType, runtimeMinutes: Int?) {
        if (!Torrents.isSupported || offlineCopies.findOfflineCopy(target, title, type) != null) return
        streamPreloader.prepare(target, type, runtimeMinutes)
    }

    /** Saves the first launch's answers. The plugins chosen download in the background. */
    fun finishSetup(choices: SetupChoices) {
        appScope.launch {
            streamAddons.chooseDefaults(choices.torrentAddons)
            launch { plugins.chooseDefaults(choices.repositories) } // nuvio-plugins
            preferences.finishSetup(choices.quality, choices.subtitles, choices.torrents)
        }
    }

    fun watchViewModel(destination: Destination.Watch): WatchViewModel = WatchViewModel(
        target = destination.target,
        title = destination.title,
        mediaItem = destination.mediaItem,
        backdropUrl = destination.backdropUrl,
        torrentio = torrentio,
        addonRepository = streamAddons,
        downloadManager = downloadManager,
        stremioSubtitles = stremioSubtitles,
        openSubtitles = openSubtitles,
        subdl = subdl,
        watchHistory = watchHistory,
        resumeLastStream = destination.resumeLastStream,
        media = repository,
        plugins = PluginStreams(plugins), // nuvio-plugins
        siteAccess = siteAccess, // nuvio-plugins
        language = preferences.observeSubtitleLanguage(),
        connectionSpeed = connectionSpeed.observe(),
        findLinkSize = { withContext(Dispatchers.Default) { directLinkSize(httpClient, it) } },
        autoPlay = if (destination.chooseSource || destination.toDownload) null else autoPlaySetup(),
        torrentsEnabled = preferences.observeTorrentsEnabled(),
        found = streamPreloader.take(destination.target, destination.mediaItem?.type),
    )
}
