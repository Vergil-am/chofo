package dev.dogetime

import dev.dogetime.ui.components.GlassIconButton
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalWindowInfo
import dev.dogetime.ui.stats.StatsScreen
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.LocalRippleConfiguration
import dev.dogetime.core.isTelevision
import dev.dogetime.data.PreferencesRepository
import dev.dogetime.ui.components.FocusMemory
import dev.dogetime.ui.components.LocalFocusMemory
import dev.dogetime.ui.components.LocalIsTv
import dev.dogetime.ui.components.TvOverscanHorizontal
import dev.dogetime.ui.components.TvOverscanVertical
import dev.dogetime.ui.components.TvRippleConfiguration
import dev.dogetime.ui.components.TvBringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.dogetime.core.PlatformBackHandler
import dev.dogetime.core.rememberViewModel
import dev.dogetime.di.AppContainer
import dev.dogetime.domain.DownloadStatus
import dev.dogetime.domain.MediaItem
import dev.dogetime.domain.WatchTarget
import dev.dogetime.navigation.Destination
import dev.dogetime.navigation.rememberNavigator
import dev.dogetime.ui.account.AccountViewModel
import dev.dogetime.ui.account.AuthScreen
import dev.dogetime.ui.browse.BrowseScreen
import dev.dogetime.ui.browse.BrowseViewModel
import dev.dogetime.ui.components.LocalDownloadedEpisodes
import dev.dogetime.ui.components.LocalDownloadedMediaIds
import dev.dogetime.ui.components.LocalNavAnimatedVisibilityScope
import dev.dogetime.ui.components.LocalSharedTransitionScope
import dev.dogetime.ui.details.DetailsScreen
import dev.dogetime.ui.home.HomeScreen
import dev.dogetime.ui.home.HomeViewModel
import dev.dogetime.ui.library.LibraryScreen
import dev.dogetime.ui.library.LibrarySection
import dev.dogetime.ui.library.LibraryViewModel
import dev.dogetime.ui.player.PlaybackSource
import dev.dogetime.ui.player.VideoPlayerScreen
import dev.dogetime.ui.search.SearchScreen
import dev.dogetime.ui.search.SearchViewModel
import dev.dogetime.ui.settings.SettingsScreen
import dev.dogetime.ui.settings.SettingsViewModel
import dev.dogetime.ui.setup.SetupScreen
import dev.dogetime.ui.sitecheck.PluginWarningBanner // nuvio-plugins
import dev.dogetime.ui.sitecheck.BackgroundSiteChecks // nuvio-plugins
import dev.dogetime.ui.sitecheck.SiteCheckScreen // nuvio-plugins
import dev.dogetime.core.screenHeightPixels
import dev.dogetime.domain.DEFAULT_PREFERRED_QUALITY
import dev.dogetime.domain.qualitiesFor
import dev.dogetime.ui.settings.StreamPreferences
import dev.dogetime.ui.watch.WatchScreen
import dev.dogetime.ui.components.StartupSplash
import dev.dogetime.ui.watch.runtimeMinutes
import dev.dogetime.ui.components.LocalKeyNavigation
import dev.dogetime.ui.components.keyboardNavigation
import dev.dogetime.core.hasKeyboardNavigation
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun App() {
    Box(Modifier.fillMaxSize().keyboardNavigation()) {
        AppContent()
        StartupSplash()
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class) // LocalBringIntoViewSpec, on Android
@Composable
private fun AppContent() {
    val container = remember { AppContainer() }
    // Null until the saved theme is read, so the app never shows the wrong theme first.
    val savedTheme by remember {
        container.preferences.observeThemeId().map { id -> AppTheme.entries.firstOrNull { it.id == id } ?: AppTheme.Midnight }
    }.collectAsState(initial = null)
    val currentTheme = savedTheme ?: return
    val selectTheme = { theme: AppTheme -> container.preferences.setThemeId(theme.id) }
    val torrentBufferSeconds by remember { container.preferences.observeTorrentBufferSeconds() }
        .collectAsState(initial = PreferencesRepository.DEFAULT_TORRENT_BUFFER_SECONDS)
    val speedTestEnabled by remember { container.preferences.observeSpeedTestEnabled() }.collectAsState(initial = true)
    val autoPlayEnabled by remember { container.preferences.observeAutoPlayEnabled() }.collectAsState(initial = true)
    val torrentsEnabled by remember { container.preferences.observeTorrentsEnabled() }.collectAsState(initial = true)
    val preferredQuality by remember { container.preferences.observePreferredQuality() }.collectAsState(initial = DEFAULT_PREFERRED_QUALITY)
    val subtitleLanguage by remember { container.preferences.observeSubtitleLanguage() }.collectAsState(initial = null)
    LaunchedEffect(Unit) {
        delay(5_000) // the first screen's posters go first
        container.speedTest.onLaunch()
    }
    val isTv = remember { isTelevision() }

    ChofoTheme(
        theme = currentTheme,
        onThemeChange = selectTheme,
    ) {
      CompositionLocalProvider(
        LocalIsTv provides isTv,
        LocalKeyNavigation provides (isTv || hasKeyboardNavigation),
        LocalRippleConfiguration provides if (isTv) TvRippleConfiguration else LocalRippleConfiguration.current,
        LocalBringIntoViewSpec provides if (isTv) TvBringIntoViewSpec else LocalBringIntoViewSpec.current,
      ) {
        // Coil needs a network fetcher before the first poster loads.
        setSingletonImageLoaderFactory { context ->
            ImageLoader.Builder(context)
                .components { add(KtorNetworkFetcherFactory()) }
                .build()
        }

        val navigator = rememberNavigator()
        // Only the screen's name, never the title it shows.
        val screenName = navigator.current::class.simpleName.orEmpty()
        LaunchedEffect(screenName) { dev.dogetime.core.CrashReports.step(screenName) }
        // Library › Stats. Today counts for the streak while the app is in use: when its window
        // gets focus, and every few minutes after, so a TV left on past midnight counts the new day.
        val stats by remember { container.stats.observe() }.collectAsState(initial = null)
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(windowFocused) {
            while (windowFocused) {
                container.stats.recordToday()
                delay(5 * 60_000L)
            }
        }
        val appUiScope = rememberCoroutineScope()
        var offlineLookup by remember { mutableStateOf<Job?>(null) }

        // remember: observeAll() makes a new Flow each call, and collectAsState restarts on a new one.
        val completedDownloads by remember { container.downloadManager.repository.observeAll() }
            .collectAsState(initial = emptyList())
        val downloadedMediaIds = remember(completedDownloads) {
            completedDownloads.filter { it.status == DownloadStatus.COMPLETED }.mapNotNull { it.mediaId }.toSet()
        }
        val downloadedEpisodes = remember(completedDownloads) {
            completedDownloads.filter { it.status == DownloadStatus.COMPLETED && it.mediaId != null && it.season != null && it.episode != null }
                .map { (it.mediaId!! to (it.season!! to it.episode!!)) }.toSet()
        }

        // Tab ViewModels live here so switching tabs keeps their state.
        val homeViewModel = remember { HomeViewModel(container.repository, container.favorites, container.watchHistory, container.watchSync::refresh, container.watchlist, container.nextEpisodes) }
        val accountViewModel = remember { AccountViewModel(container.accounts, container.watchSync) }
        val streamAddonsViewModel = remember { dev.dogetime.ui.settings.StreamAddonsViewModel(container.streamAddons) }
        val browseViewModel = remember { BrowseViewModel(container.repository) }
        val searchViewModel = remember { SearchViewModel(container.repository) }
        val libraryViewModel = remember { LibraryViewModel(container.downloadManager, container.watchHistory, container.favorites, container.watchlist) }
        val settingsViewModel = remember { SettingsViewModel(container.updateChecker) }
        DisposableEffect(Unit) {
            onDispose {
                homeViewModel.clear()
                browseViewModel.clear()
                searchViewModel.clear()
                libraryViewModel.clear()
                settingsViewModel.clear()
                accountViewModel.clear()
                streamAddonsViewModel.clear()
            }
        }

        // First launch: what to play, and from where. Null until it's read whether that was answered.
        val setupDone by remember { container.preferences.observeSetupDone() }.collectAsState(initial = null)
        // Then: offer to sign in, or to use the app locally. Null until the choice is read.
        val onboardingDone by remember { container.accounts.onboardingDone }.collectAsState(initial = null)
        // Sign-in opened from Settings.
        var showSignIn by remember { mutableStateOf(false) }
        val googleSignIn = dev.dogetime.data.sync.rememberGoogleSignIn(container.chofoApi)
        // Send unsynced watch progress when the app leaves the screen or (desktop) closes.
        dev.dogetime.core.OnAppBackground { container.watchSync.onBackground() }
        DisposableEffect(container) {
            dev.dogetime.core.AppShutdown.register { container.watchSync.flush() }
            onDispose { }
        }
        when (setupDone) {
            null -> return@CompositionLocalProvider
            false -> {
                SetupScreen(
                    qualities = remember { qualitiesFor(screenHeightPixels()) },
                    hasPlugins = container.plugins.isSupported, // nuvio-plugins
                    onDone = container::finishSetup,
                )
                return@CompositionLocalProvider
            }
            true -> Unit
        }
        when (onboardingDone) {
            null -> return@CompositionLocalProvider
            false -> {
                AuthScreen(viewModel = accountViewModel, googleSignIn = googleSignIn, isWelcome = true, onDone = {}, onDismiss = {})
                return@CompositionLocalProvider
            }
            true -> Unit
        }

        PlatformBackHandler(enabled = showSignIn) { showSignIn = false }
        PlatformBackHandler(enabled = navigator.canGoBack && !showSignIn) {
            navigator.back()
        }

        val current = navigator.current
        val isWatching = current is Destination.Watch || current is Destination.OfflineWatch
        LaunchedEffect(isWatching) { // nuvio-plugins; what's being watched goes first, the rest is tried afterwards
            if (isWatching) return@LaunchedEffect
            delay(10_000) // after the first screen and the speed test
            container.pluginLaunchCheck.run()
        }
        // A title's streams are kept while its page, or what's played from it, is open.
        val hasTitleOpen = navigator.entries.any { it is Destination.Details || it is Destination.Watch }
        LaunchedEffect(hasTitleOpen) { if (!hasTitleOpen) container.streamPreloader.stop() }
        val showTabs = current !is Destination.Details && current !is Destination.Watch && current !is Destination.OfflineWatch
        val hazeState = rememberHazeState()

        // Each screen on the back stack keeps its scroll positions and other saved state, so Back
        // returns to where it was, and so does a tab. (A key is the screen's JSON, which an Android
        // Bundle can hold; Destination.toString() would do too, but isn't meant to be stable.)
        val screenStates = rememberSaveableStateHolder()
        var railFocused by remember { mutableStateOf(false) }
        // On TV, which element each screen had focused, for the same reason.
        val focusMemories = remember { mutableMapOf<String, FocusMemory>() }
        val liveKeys = navigator.entries.map(::screenKey).toSet() + tabs.map { screenKey(it.destination) }
        LaunchedEffect(liveKeys) {
            (focusMemories.keys - liveKeys).forEach { key ->
                focusMemories.remove(key)
                screenStates.removeState(key)
            }
        }

        val pluginWarnings by remember { container.pluginLaunchCheck.warnings }.collectAsState(emptyList()) // nuvio-plugins

        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Desktop and landscape: a side rail instead of the bottom bar.
            val isWide = maxWidth > 839.dp || maxWidth > maxHeight
            val isShort = maxHeight < 520.dp
            // A TV reports no insets, but may crop the picture's edges: the rail keeps clear of them.
            val railInset = if (isTv) TvOverscanHorizontal / 2 else WindowInsets.safeDrawing.only(WindowInsetsSides.Start).asPaddingValues().calculateStartPadding(LocalLayoutDirection.current)
            val startInset = if (isWide && showTabs) railInset + NavBarWidth else 0.dp

            BackgroundSiteChecks(container.siteCheckPrompt) // nuvio-plugins; first, so under everything

            Scaffold { innerPadding ->
                val bottomInset = if (isWide || !showTabs) 0.dp else innerPadding.calculateBottomPadding() + NavBarHeight + NavBarMargin * 2
                fun screenModifier(dest: Destination): Modifier = when {
                    // Home's hero runs under the status bar and the transparent rail; Home insets its own content.
                    dest == Destination.Home -> Modifier
                    dest !is Destination.Details && dest !is Destination.Watch && dest !is Destination.OfflineWatch -> Modifier
                        .padding(top = innerPadding.calculateTopPadding())
                        .padding(start = startInset)
                        .then(if (isTv) Modifier.padding(top = TvOverscanVertical, end = TvOverscanHorizontal / 2) else Modifier)
                    dest is Destination.Details -> Modifier.padding(bottom = innerPadding.calculateBottomPadding())
                    dest is Destination.Watch || dest is Destination.OfflineWatch -> Modifier
                    else -> Modifier.padding(innerPadding)
                }
                val openDetails = { item: MediaItem ->
                    navigator.open(Destination.Details(item.type, item.id, item))
                }

                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().hazeSource(hazeState)) {
                        @OptIn(ExperimentalSharedTransitionApi::class)
                        SharedTransitionLayout {
                            AnimatedContent(
                                targetState = current,
                                transitionSpec = {
                                    fadeIn(animationSpec = tween(300)) togetherWith fadeOut(animationSpec = tween(300))
                                },
                                label = "ScreenTransition",
                            ) { targetDestination ->
                                val stateKey = screenKey(targetDestination)
                                val focusMemory = focusMemories.getOrPut(stateKey) { FocusMemory() }
                                // Runs each time the screen is shown again, e.g. after Back. A tab picked
                                // in the rail leaves the focus there, rather than jumping into the tab.
                                remember(focusMemory) {
                                    focusMemory.restore()
                                    if (railFocused) focusMemory.skipInitialFocus()
                                }
                                screenStates.SaveableStateProvider(stateKey) {
                                CompositionLocalProvider(
                                    LocalSharedTransitionScope provides this@SharedTransitionLayout,
                                    LocalNavAnimatedVisibilityScope provides this@AnimatedContent,
                                    LocalDownloadedMediaIds provides downloadedMediaIds,
                                    LocalDownloadedEpisodes provides downloadedEpisodes,
                                    LocalFocusMemory provides focusMemory,
                                ) {
                                    val destModifier = screenModifier(targetDestination)
                                    when (targetDestination) {
                                        Destination.Home -> HomeScreen(
                                            banner = if (pluginWarnings.isEmpty()) null else { bannerModifier -> // nuvio-plugins
                                                PluginWarningBanner(
                                                    warnings = pluginWarnings,
                                                    onUnlock = { appUiScope.launch { container.siteAccess.unlock(it.site) } },
                                                    onTurnOff = { appUiScope.launch { container.pluginLaunchCheck.turnOff(it) } },
                                                    onDismiss = container.pluginLaunchCheck::dismiss,
                                                    modifier = bannerModifier,
                                                )
                                            },
                                            viewModel = homeViewModel,
                                            onOpen = openDetails,
                                            modifier = destModifier,
                                            bottomInset = bottomInset,
                                            isWide = isWide,
                                            startInset = startInset,
                                            onNavigateToBrowse = { type, category ->
                                                browseViewModel.selectFilter(type, category)
                                                navigator.selectTab(Destination.Browse)
                                            },
                                            onOpenWatchlist = {
                                                libraryViewModel.showSection(LibrarySection.Watchlist)
                                                navigator.selectTab(Destination.Library)
                                            },
                                            onContinue = { history ->
                                                if (offlineLookup?.isActive != true) {
                                                    offlineLookup = appUiScope.launch {
                                                        navigator.open(continueWatching(container, history))
                                                    }
                                                }
                                            },
                                            continueActions = dev.dogetime.ui.components.ContinueWatchingActions(
                                                onDetails = { openDetails(it.mediaItem) },
                                                onStartOver = { history ->
                                                    if (offlineLookup?.isActive != true) {
                                                        offlineLookup = appUiScope.launch {
                                                            navigator.open(continueWatching(container, history, fromBeginning = true))
                                                        }
                                                    }
                                                },
                                                onRemove = { history ->
                                                    appUiScope.launch {
                                                        container.watchHistory.deleteByMedia(history.mediaItem.type, history.mediaItem.id)
                                                    }
                                                },
                                            ),
                                        )
                                        Destination.Browse -> BrowseScreen(
                                            viewModel = browseViewModel,
                                            onOpen = openDetails,
                                            modifier = destModifier,
                                            bottomInset = bottomInset,
                                        )
                                        Destination.Search -> SearchScreen(
                                            viewModel = searchViewModel,
                                            onOpen = openDetails,
                                            modifier = destModifier,
                                            bottomInset = bottomInset,
                                        )
                                        Destination.Library -> LibraryScreen(
                                            viewModel = libraryViewModel,
                                            onOpen = openDetails,
                                            onPlayDownload = { item ->
                                                navigator.open(Destination.OfflineWatch(item))
                                            },
                                            modifier = destModifier,
                                            bottomInset = bottomInset,
                                            stats = stats,
                                            onOpenStats = { navigator.open(Destination.Stats) },
                                        )
                                        Destination.Stats -> StatsScreen(
                                            summary = stats,
                                            onBack = { navigator.back() },
                                            onOpen = openDetails,
                                            modifier = destModifier,
                                            bottomInset = bottomInset,
                                        )
                                        Destination.Settings -> SettingsScreen(
                                            currentTheme = currentTheme,
                                            onThemeSelect = selectTheme,
                                            torrentBufferSeconds = torrentBufferSeconds,
                                            onTorrentBufferChange = container.preferences::setTorrentBufferSeconds,
                                            speedTestEnabled = speedTestEnabled,
                                            onSpeedTestChange = container.preferences::setSpeedTestEnabled,
                                            streams = StreamPreferences(
                                                autoPlay = autoPlayEnabled,
                                                quality = preferredQuality,
                                                qualities = remember { qualitiesFor(screenHeightPixels()) },
                                                subtitleLanguage = subtitleLanguage,
                                                torrents = torrentsEnabled,
                                                onTorrentsChange = container.preferences::setTorrentsEnabled,
                                                onAutoPlayChange = container.preferences::setAutoPlayEnabled,
                                                onQualityChange = container.preferences::setPreferredQuality,
                                                onSubtitleLanguageChange = container.preferences::setSubtitleLanguage,
                                            ),
                                            viewModel = settingsViewModel,
                                            accountViewModel = accountViewModel,
                                            streamAddonsViewModel = streamAddonsViewModel,
                                            plugins = container.plugins, // nuvio-plugins
                                            siteAccess = container.siteAccess, // nuvio-plugins
                                            onSignIn = {
                                                accountViewModel.setMode(dev.dogetime.ui.account.AuthMode.SignIn)
                                                showSignIn = true
                                            },
                                            modifier = destModifier,
                                            bottomInset = bottomInset,
                                            onBack = { navigator.back() },
                                        )
                                        is Destination.Details -> DetailsScreen(
                                            type = targetDestination.type,
                                            id = targetDestination.id,
                                            initialItem = targetDestination.initialItem,
                                            repository = container.repository,
                                            favorites = container.favorites,
                                            watchHistory = container.watchHistory,
                                            watchlist = container.watchlist,
                                            nextEpisodes = container.nextEpisodes,
                                            onReadyToPlay = { target, title, details ->
                                                container.preloadStreams(target, title, details.item.type, runtimeMinutes(details.runtime))
                                            },
                                            onBack = { navigator.back() },
                                            onWatch = { target, title, backdropUrl, mediaItem, resume ->
                                                // The lookup reads the database and disk, so it runs off the main
                                                // thread. The guard stops a double tap from opening the player twice.
                                                if (offlineLookup?.isActive != true) {
                                                    offlineLookup = appUiScope.launch {
                                                        val copy = container.offlineCopies.findOfflineCopy(target, title, mediaItem?.type)
                                                        navigator.open(
                                                            if (copy != null) {
                                                                Destination.OfflineWatch(copy)
                                                            } else {
                                                                Destination.Watch(target, title, backdropUrl, mediaItem, resumeLastStream = resume)
                                                            },
                                                        )
                                                    }
                                                }
                                            },
                                            onChooseSource = { target, title, backdropUrl, mediaItem ->
                                                navigator.open(Destination.Watch(target, title, backdropUrl, mediaItem, chooseSource = true))
                                            },
                                            onDownload = if (container.downloadManager.isSupported) {
                                                { target, title, backdropUrl, mediaItem ->
                                                    navigator.open(Destination.Watch(target, title, backdropUrl, mediaItem, toDownload = true))
                                                }
                                            } else null,
                                            onOpen = openDetails,
                                            modifier = destModifier,
                                        )
                                        is Destination.Watch -> WatchScreen(
                                            viewModel = rememberViewModel(targetDestination) {
                                                container.watchViewModel(targetDestination)
                                            },
                                            target = targetDestination.target,
                                            title = targetDestination.title,
                                            toDownload = targetDestination.toDownload,
                                            torrentBufferSeconds = torrentBufferSeconds,
                                            // "Start from the beginning" applies to the first player only, not
                                            // after a change of source mid-way.
                                            createPlayerViewModel = remember(targetDestination) {
                                                var fromBeginning = targetDestination.fromBeginning
                                                val factory: dev.dogetime.ui.player.PlayerViewModelFactory = { source ->
                                                    container.playerViewModel(source, startFromBeginning = fromBeginning).also { fromBeginning = false }
                                                }
                                                factory
                                            },
                                            backdropUrl = targetDestination.backdropUrl,
                                            mediaItem = targetDestination.mediaItem,
                                            onBack = { navigator.back() },
                                            // Another episode from the player's panel replaces this one, so Back
                                            // still leads to the show. It plays a download of it when there's one,
                                            // else carries on with the same add-on or season pack.
                                            onPlayEpisode = { episode, episodeTitle ->
                                                if (offlineLookup?.isActive != true) {
                                                    offlineLookup = appUiScope.launch {
                                                        val copy = container.offlineCopies.findOfflineCopy(
                                                            episode, episodeTitle, targetDestination.mediaItem?.type,
                                                        )
                                                        navigator.replace(
                                                            copy?.let { Destination.OfflineWatch(it) } ?: targetDestination.copy(
                                                                target = episode,
                                                                title = episodeTitle,
                                                                resumeLastStream = true,
                                                                fromBeginning = false,
                                                                chooseSource = false,
                                                            ),
                                                        )
                                                    }
                                                }
                                            },
                                            modifier = destModifier,
                                        )
                                        is Destination.OfflineWatch -> VideoPlayerScreen(
                                            source = PlaybackSource.Download(targetDestination.item),
                                            createViewModel = { source -> container.playerViewModel(source, targetDestination.fromBeginning) },
                                            onBack = { navigator.back() },
                                            onOpenExternal = null,
                                            modifier = destModifier,
                                        )
                                    }
                                }
                                }
                            }
                        }
                    }

                    if (showTabs) {
                        if (isWide) {
                            FloatingNavBar(
                                root = navigator.root,
                                onSelect = navigator::selectTab,
                                hazeState = hazeState,
                                isVertical = true,
                                // Phones in landscape are short: tighter tabs so all of them fit.
                                compact = isShort,
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .onFocusChanged { railFocused = it.hasFocus }
                                    .then(
                                        if (isTv) {
                                            Modifier.padding(start = railInset, top = TvOverscanVertical, bottom = TvOverscanVertical)
                                        } else {
                                            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                                        },
                                    ),
                            )
                        } else {
                            FloatingNavBar(
                                root = navigator.root,
                                onSelect = navigator::selectTab,
                                hazeState = hazeState,
                                isVertical = false,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = innerPadding.calculateBottomPadding() + NavBarMargin),
                            )
                        }
                    }

                    // Settings: a gear floating at the top right of the tab screens themselves, not
                    // over the pages opened from them.
                    if (navigator.entries.size == 1 && current != Destination.Settings) {
                        GlassIconButton(
                            icon = SettingsIcon,
                            contentDescription = "Settings",
                            onClick = { navigator.open(Destination.Settings) },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .then(
                                    if (isTv) {
                                        Modifier.padding(top = TvOverscanVertical, end = TvOverscanHorizontal)
                                    } else {
                                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                                    },
                                )
                                .padding(top = 10.dp, end = 12.dp),
                        )
                    }

                    if (showSignIn) {
                        AuthScreen(
                            viewModel = accountViewModel,
                            googleSignIn = googleSignIn,
                            isWelcome = false,
                            onDone = { showSignIn = false },
                            onDismiss = { showSignIn = false },
                        )
                    }

                    val siteCheck by container.siteCheckPrompt.current.collectAsState() // nuvio-plugins
                    siteCheck?.let { key(it) { SiteCheckScreen(it) } } // nuvio-plugins
                }
            }
        }
      }
    }
}

private val screenKeyJson = kotlinx.serialization.json.Json { classDiscriminator = "#destination" }

/** Identifies a screen's saved state: the destination itself, as JSON. */
private fun screenKey(destination: Destination): String =
    screenKeyJson.encodeToString(Destination.serializer(), destination)

/**
 * Where a Continue Watching card leads: the movie or episode itself, playing the stream it was
 * last played with (or the downloaded copy), rather than the title's page. The title is looked
 * up first for its IMDb and Kitsu ids, which the add-ons and web sources need.
 */
private suspend fun continueWatching(
    container: AppContainer,
    history: dev.dogetime.domain.WatchHistoryItem,
    fromBeginning: Boolean = false,
): Destination {
    val media = history.mediaItem
    val details = try {
        kotlinx.coroutines.withTimeoutOrNull(8_000) { container.repository.details(media.type, media.id) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null // offline: the remembered stream may still play
    }
    val season = history.season
    val episode = history.episode
    val target = if (season != null && episode != null) {
        WatchTarget.Episode(media.id, season, episode, imdbId = details?.imdbId, kitsuId = details?.kitsuId)
    } else {
        WatchTarget.Movie(media.id, imdbId = details?.imdbId, kitsuId = details?.kitsuId)
    }
    val title = if (season != null && episode != null) "${media.title} S${season}E$episode" else media.title
    val item = details?.item ?: media
    container.offlineCopies.findOfflineCopy(target, title, media.type)?.let { return Destination.OfflineWatch(it, fromBeginning) }
    return Destination.Watch(target, title, item.backdropUrl, item, resumeLastStream = true, fromBeginning = fromBeginning)
}
