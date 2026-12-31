package dev.dogetime.data.plugins

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.dogetime.core.TorrentDownloadManager
import dev.dogetime.core.UiState
import dev.dogetime.data.DownloadRepository
import dev.dogetime.data.OpenSubtitlesApi
import dev.dogetime.data.StremioSubtitlesApi
import dev.dogetime.data.SubdlApi
import dev.dogetime.data.SubtitleDownloader
import dev.dogetime.data.TorrentioApi
import dev.dogetime.data.WatchHistoryRepository
import dev.dogetime.data.YtsSubsApi
import dev.dogetime.data.addons.StreamAddonRepository
import dev.dogetime.data.local.AppDatabase
import dev.dogetime.domain.MediaItem
import dev.dogetime.domain.MediaType
import dev.dogetime.domain.WatchTarget
import dev.dogetime.plugins.PluginEnvironment
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.createPluginEngine
import dev.dogetime.domain.RememberedStream
import dev.dogetime.ui.watch.StreamPreloader
import dev.dogetime.ui.watch.TitleStreams
import dev.dogetime.ui.watch.WatchStep
import dev.dogetime.ui.watch.WatchUiState
import dev.dogetime.ui.watch.WatchViewModel
import dev.dogetime.ui.watch.isFromSeveralSources
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import dev.dogetime.data.LinkTest
import dev.dogetime.plugins.SiteCheckAnswer
import dev.dogetime.plugins.SiteChecks
import dev.dogetime.plugins.SiteClearance
import dev.dogetime.ui.sitecheck.SiteAccess
import dev.dogetime.ui.sitecheck.SiteCheckPrompt
import dev.dogetime.ui.watch.AutoPlaySetup
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A Nuvio plugin, end to end: added in settings, offered as a provider, its streams listed and played. */
class PluginWatchTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val history = WatchHistoryRepository(db.watchHistoryDao(), scope)
    private val movie = MediaItem(550, MediaType.Movie, "Fight Club", "", null, null, 8.4, "1999")
    private val target = WatchTarget.Movie(550, imdbId = "tt0137523")

    /** Each call to the site hands out a new token, like real expiring links. */
    private var token = 0

    /** VidSite's site answers only once this is completed: a slow plugin. */
    private val vidSiteAnswers = CompletableDeferred<Unit>()

    /** How often the Mixed plugin ran. */
    @Volatile private var mixedAsked = 0

    private val client = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        engine {
            addHandler { request ->
                when (val url = request.url.toString()) {
                    "https://plugins.example.com/manifest.json" -> respond(
                        """{"name":"Example Plugins","version":"1.0.0","scrapers":[
                           {"id":"vidsite","name":"VidSite","version":"1.2.0","filename":"providers/vidsite.js","supportedTypes":["movie","tv"],"enabled":true},
                           {"id":"other","name":"OtherSite","version":"1.0.0","filename":"providers/other.js","supportedTypes":["movie"],"enabled":true},
                           {"id":"broken","name":"Broken","version":"1.0.0","filename":"providers/broken.js","supportedTypes":["movie"],"enabled":true}]}""",
                    )
                    "https://plugins.example.com/providers/vidsite.js" -> respond(PLUGIN)
                    "https://plugins.example.com/providers/other.js" -> respond(
                        "module.exports = { getStreams: async () => [{ name: 'OtherSite 4K', url: 'https://cdn.other.example.com/550.mkv', quality: '2160p' }] };",
                    )
                    "https://plugins.example.com/providers/broken.js" -> respond(
                        "module.exports = { getStreams: async () => { throw new Error('site changed'); } };",
                    )
                    "https://vidsite.example.com/api/movie/550" -> vidSiteAnswers.await().let { _ -> respond(
                        """{"sources":[
                             {"file":"https://cdn.vidsite.example.com/550/master.m3u8?t=${++token}","label":"1080"},
                             {"file":"https://cdn.vidsite.example.com/550/720.mp4?t=$token","label":"HD"}]}""",
                        headers = headersOf("Content-Type", "application/json"),
                    ) }
                    "https://guarded.example.org/manifest.json" -> respond(
                        """{"name":"Guarded","version":"1.0.0","scrapers":[
                           {"id":"open","name":"OpenSite","version":"1.0.0","filename":"open.js","supportedTypes":["movie"],"enabled":true},
                           {"id":"guarded","name":"GuardedSite","version":"1.0.0","filename":"guarded.js","supportedTypes":["movie"],"enabled":true}]}""",
                    )
                    "https://guarded.example.org/open.js" -> respond(
                        "module.exports = { getStreams: async () => [{ name: 'Open', url: 'https://cdn.example.com/open.mp4', quality: '1080p' }] };",
                    )
                    "https://guarded.example.org/guarded.js" -> respond(
                        "module.exports = { getStreams: async () => { const r = await fetch('https://site.example.net/'); " +
                            "return r.ok ? [{ name: 'Guarded', url: 'https://cdn.example.com/guarded.mp4', quality: '1080p' }] : []; } };",
                    )
                    "https://mixed.example.org/manifest.json" -> respond(
                        """{"name":"Mixed","version":"1.0.0","scrapers":[
                           {"id":"mixed","name":"Mixed","version":"1.0.0","filename":"mixed.js","supportedTypes":["movie"],"enabled":true}]}""",
                    ).also { mixedAsked = 0 }
                    "https://mixed.example.org/mixed.js" -> respond(
                        "module.exports = { getStreams: async () => { await fetch('https://mixed.example.org/ask'); return [" +
                            "{ name: 'Link', url: 'https://cdn.example.com/link.mp4', quality: '1080p' }, " +
                            "{ name: 'Magnet', url: 'magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', quality: '1080p' }]; } };",
                    )
                    "https://mixed.example.org/ask" -> respond("ok").also { mixedAsked++ }
                    "https://site.example.net/" ->
                        if ("cf_clearance=yes" in request.headers["Cookie"].orEmpty()) respond("film")
                        else respond("Just a moment...", HttpStatusCode.Forbidden, headersOf("cf-mitigated", "challenge"))
                    else -> respond("missing $url", HttpStatusCode.NotFound)
                }
            }
        }
    }

    private var webViews = true
    private val prompt = SiteCheckPrompt(canTryUnseen = { webViews }, unseenMs = 300)
    private val checks = SiteChecks(PreferencePluginStorage(db.preferenceDao()), prompter = prompt)
    private val passed = SiteCheckAnswer.Passed(SiteClearance(mapOf("cf_clearance" to "yes"), "Browser"))

    private val plugins = PluginManager(
        client,
        PreferencePluginStorage(db.preferenceDao()),
        createPluginEngine(client, PluginEnvironment(siteChecks = checks)),
        scope,
    )
    private val viewModels = mutableListOf<WatchViewModel>()
    private val subtitles = SubtitleDownloader(OpenSubtitlesApi(client), SubdlApi(client), YtsSubsApi(client), StremioSubtitlesApi(client))

    private fun watch(resume: Boolean = false, autoPlay: AutoPlaySetup? = null, torrents: Boolean = true, found: TitleStreams? = null) = WatchViewModel(
        target = target,
        title = "Fight Club",
        mediaItem = movie,
        backdropUrl = null,
        torrentio = TorrentioApi(client),
        addonRepository = StreamAddonRepository(db.preferenceDao(), client),
        downloadManager = TorrentDownloadManager(DownloadRepository(db.downloadDao()), subtitles),
        stremioSubtitles = StremioSubtitlesApi(client),
        openSubtitles = OpenSubtitlesApi(client),
        subdl = SubdlApi(client),
        watchHistory = history,
        resumeLastStream = resume,
        plugins = PluginStreams(plugins),
        autoPlay = autoPlay,
        siteAccess = SiteAccess(checks, prompt),
        torrentsEnabled = flowOf(torrents),
        found = found,
    ).also { viewModels += it }

    private suspend fun WatchViewModel.until(predicate: (WatchUiState) -> Boolean): WatchUiState =
        withTimeout(10_000) { state.first(predicate) }

    @AfterTest
    fun tearDown() = runBlocking {
        viewModels.forEach { it.clear() }
        scope.coroutineContext.job.cancelAndJoin()
        delay(200)
        db.close()
    }

    @Test
    fun aPluginIsListedAndItsStreamsPlay() = runBlocking {
        plugins.addRepository("https://plugins.example.com/manifest.json")

        val vm = watch()
        // Two providers: one "Direct links" for every plugin, and "Torrents" (the add-ons).
        val addons = vm.until { s -> !s.isCheckingRemembered && s.addons.any { it.name == "Direct links" } }.addons
        assertEquals(listOf("Direct links", "Torrents"), addons.map { it.name })
        val provider = addons.first()
        assertEquals("Direct links", vm.until { it.provider != null }.provider?.name, "what the list opens on")

        vm.selectProvider(provider)
        // OtherSite answers first: its streams show while VidSite is still searching.
        val early = vm.until { it.provider?.id == provider.id && it.torrents is UiState.Success }
        assertTrue(early.torrentsLoadingMore, "more is on its way")
        assertEquals(listOf("OtherSite"), (early.torrents as UiState.Success).data.map { it.addonName })

        // Then VidSite's are added after them; the broken plugin is just left out.
        vidSiteAnswers.complete(Unit)
        val done = vm.until { it.provider?.id == provider.id && !it.torrentsLoadingMore && it.torrents is UiState.Success }
        val streams = assertIs<UiState.Success<List<dev.dogetime.domain.TorrentOption>>>(done.torrents).data
        assertEquals(listOf("4K", "1080p", "720p"), streams.map { it.quality }, "sorted into the 4K, Full HD and HD tabs")
        assertEquals(listOf("OtherSite", "VidSite", "VidSite"), streams.map { it.addonName }, "grouped by plugin, in the order they answered")
        assertTrue(streams.isFromSeveralSources(), "so each row names its plugin")
        assertTrue(streams.all { !it.isTorrent })
        val vidSite = streams.first { it.addonName == "VidSite" }
        assertEquals("https://cdn.vidsite.example.com/550/master.m3u8?t=1", vidSite.directUrl)
        assertEquals(mapOf("Referer" to "https://vidsite.example.com/"), vidSite.headers)

        // Picking one plays the link, with the headers the plugin asked for.
        vm.playTorrent(vidSite)
        val pick = assertIs<WatchStep.Torrent>(vm.state.value.step).pick
        assertEquals("https://cdn.vidsite.example.com/550/master.m3u8?t=1", pick.directUrl)
        assertEquals(mapOf("Referer" to "https://vidsite.example.com/"), pick.headers)

        // Continue Watching asks the plugin again, so an expired link is replaced by a fresh one.
        history.saveProgress(target, movie, 600_000, 8_000_000, stream = pick.remembered)
        val resumed = watch(resume = true).until { !it.isCheckingRemembered && !it.isResuming && it.step is WatchStep.Torrent }
        val again = (resumed.step as WatchStep.Torrent).pick
        assertEquals("https://cdn.vidsite.example.com/550/master.m3u8?t=2", again.directUrl)
        assertEquals(mapOf("Referer" to "https://vidsite.example.com/"), again.headers)
    }

    @Test
    fun whenEveryPluginFailsTheListSaysWhy() = runBlocking {
        vidSiteAnswers.complete(Unit)
        plugins.addRepository("https://plugins.example.com/manifest.json")
        plugins.state.value.scrapers.filter { it.id != "broken" }.forEach { plugins.setScraperEnabled(it.key, false) }
        val vm = watch()
        val provider = vm.until { s -> !s.isCheckingRemembered && s.addons.any { it.name == "Direct links" } }.addons.first()
        vm.selectProvider(provider)
        val error = assertIs<UiState.Error>(vm.until { it.provider?.id == provider.id && it.torrents !is UiState.Loading }.torrents)
        assertTrue("site changed" in error.message, error.message)
    }

    private fun WatchUiState.names() = (torrents as? UiState.Success)?.data.orEmpty().map { it.addonName }

    @Test
    fun aSiteIsUnlockedFromTheListAndItsStreamsJoin() = runBlocking {
        plugins.addRepository("https://guarded.example.org/manifest.json")
        val vm = watch()
        val provider = vm.until { s -> !s.isCheckingRemembered && s.addons.any { it.name == "Direct links" } }.addons.first()
        vm.selectProvider(provider)
        // The hidden page didn't get through in time: the list is done without it, and names the site.
        val blocked = vm.until { it.blockedSites.isNotEmpty() && it.provider?.id == provider.id && it.torrents is UiState.Success && !it.torrentsLoadingMore }
        assertEquals(listOf("OpenSite"), blocked.names())
        assertEquals("site.example.net", blocked.blockedSites.single().site)
        assertEquals(null, prompt.current.value, "nothing is shown unasked")

        vm.unlockSite(blocked.blockedSites.single())
        withTimeout(5_000) { prompt.current.first { it != null } }!!.answer(passed)
        val done = vm.until { it.blockedSites.isEmpty() && "GuardedSite" in it.names() && !it.torrentsLoadingMore }
        assertEquals(setOf<String?>("OpenSite", "GuardedSite"), done.names().toSet())
        assertEquals(2, done.names().size)
    }

    @Test
    fun theLaunchCheckWarnsAboutPluginsThatNeedTheUser() = runBlocking {
        webViews = false
        plugins.addRepository("https://guarded.example.org/manifest.json")
        PluginLaunchCheck(plugins, checks.blocked, metered = { true }).run { run(); assertTrue(warnings.first().isEmpty()) }
        assertTrue(checks.blocked.first().isEmpty(), "nothing is tried on mobile data")

        val check = PluginLaunchCheck(plugins, checks.blocked, metered = { false })
        withTimeout(20_000) { check.run() }
        val warning = check.warnings.first().single()
        assertEquals("site.example.net", warning.site.site)
        assertEquals(listOf("GuardedSite"), warning.plugins.values.toList())
        assertEquals(null, prompt.current.value, "nothing opens unasked")

        // Each way out takes the warning away.
        check.turnOff(warning)
        assertTrue(check.warnings.first().isEmpty())
        assertEquals(listOf("OpenSite"), plugins.state.value.activeScrapers.filter { "guarded" in it.repositoryUrl }.map { it.name })
        plugins.setScraperEnabled(warning.plugins.keys.single(), true)
        assertEquals(1, check.warnings.first().size)
        checks.accept(warning.site.url, passed.clearance)
        assertTrue(check.warnings.first().isEmpty())
    }

    @Test
    fun dismissedWarningsStayAwayAndPluginsAreTriedOnce() = runBlocking {
        webViews = false
        plugins.addRepository("https://guarded.example.org/manifest.json")
        val check = PluginLaunchCheck(plugins, checks.blocked, metered = { false })
        withTimeout(20_000) { check.run() }
        assertEquals(1, check.warnings.first().size)
        check.dismiss()
        withTimeout(20_000) { check.run() } // back from watching something
        assertTrue(check.warnings.first().isEmpty())
    }

    @Test
    fun aSiteThatLetsTheHiddenPageInNeedsNobody() = runBlocking {
        plugins.addRepository("https://guarded.example.org/manifest.json")
        val vm = watch()
        launch { withTimeout(10_000) { prompt.unseen.first { it.isNotEmpty() } }.single().answer(passed) }
        vm.selectProvider(vm.until { s -> !s.isCheckingRemembered && s.addons.any { it.name == "Direct links" } }.addons.first())
        val done = vm.until { "GuardedSite" in it.names() }
        assertTrue(done.blockedSites.isEmpty())
        withTimeout(2_000) { prompt.unseen.first { it.isEmpty() } }
        Unit
    }

    @Test
    fun autoplayTriesAgainAfterAnUnlock() = runBlocking {
        webViews = false
        plugins.addRepository("https://guarded.example.org/manifest.json")
        val setup = AutoPlaySetup(flowOf(true), flowOf(1080), 1080, { if ("guarded" in it.directUrl.orEmpty()) LinkTest(9, streamBytesPerSecond = 1) else null })
        val vm = watch(autoPlay = setup)
        val gaveUp = withTimeout(20_000) { vm.state.first { it.step == WatchStep.Torrents && it.blockedSites.isNotEmpty() } }
        vm.unlockSite(gaveUp.blockedSites.single())
        withTimeout(5_000) { prompt.current.first { it != null } }!!.answer(passed)
        val step = withTimeout(20_000) { vm.state.first { it.step is WatchStep.Torrent } }.step as WatchStep.Torrent
        assertEquals("https://cdn.example.com/guarded.mp4", step.pick.directUrl)
        // While it plays, no page is opened behind it.
        webViews = true
        delay(100)
        assertEquals(SiteCheckAnswer.Skipped(askAgain = true), prompt.ask("https://another.example.net/"))
    }

    @Test
    fun turnedOffPluginsAreNotOffered() = runBlocking {
        vidSiteAnswers.complete(Unit)
        plugins.addRepository("https://plugins.example.com/manifest.json")
        plugins.setEnabled(false)
        val state = watch().until { !it.isCheckingRemembered }
        delay(300)
        assertTrue(state.addons.none { it.name == "Direct links" })
    }

    @Test
    fun withTorrentsOffOnlyLinksAreListedAndPlayed() = runBlocking {
        plugins.addRepository("https://mixed.example.org/manifest.json")
        fun streams(state: WatchUiState) = (state.torrents as UiState.Success).data.map { it.isTorrent }
        assertEquals(listOf(false, true), streams(watch().until { it.torrents is UiState.Success && !it.torrentsLoadingMore }).sorted())

        val off = watch(torrents = false).until { it.torrents is UiState.Success && !it.torrentsLoadingMore }
        assertEquals(listOf("Direct links"), off.addons.map { it.name })
        assertEquals(listOf(false), streams(off))

        // Nor is one resumed that was watched before they were turned off.
        history.saveProgress(target, movie, 600_000, 8_000_000, stream = RememberedStream(RememberedStream.Kind.Torrent, magnet = "magnet:?xt=urn:btih:abc"))
        val resumed = watch(resume = true, torrents = false).until { !it.isCheckingRemembered }
        assertEquals(WatchStep.Torrents, resumed.step)
    }

    private val linkTests = java.util.concurrent.atomic.AtomicInteger()
    private val setup = AutoPlaySetup(flowOf(true), flowOf(1080), 1080, { linkTests.incrementAndGet(); LinkTest(9_000_000, streamBytesPerSecond = 1_000_000) })
    private var time = System.currentTimeMillis()

    private fun preloader() = StreamPreloader(
        create = { target, type, scope ->
            TitleStreams(target, type, scope, TorrentioApi(client), StreamAddonRepository(db.preferenceDao(), client), PluginStreams(plugins), flowOf(false))
        },
        setup = { setup },
        now = { time },
    )

    private suspend fun <T> onMain(block: suspend () -> T): T = kotlinx.coroutines.withContext(Dispatchers.Main) { block() }

    @Test
    fun playUsesWhatWasFoundOnTheTitlesPage() = runBlocking {
        plugins.addRepository("https://mixed.example.org/manifest.json")
        val preloader = preloader()
        onMain { preloader.prepare(target, MediaType.Movie, 139) }
        withTimeout(10_000) { while (linkTests.get() == 0) delay(20) }
        delay(3_000) // it settles on the best links
        assertEquals(1, mixedAsked)

        val found = onMain { preloader.take(target, MediaType.Movie) }
        val vm = watch(autoPlay = setup, torrents = false, found = found)
        val step = withTimeout(1_000) { vm.state.first { it.step is WatchStep.Torrent } }.step as WatchStep.Torrent
        assertEquals("https://cdn.example.com/link.mp4", step.pick.directUrl)
        assertEquals(1, mixedAsked, "the plugin isn't asked again")
        assertEquals(1, linkTests.get(), "nor the link tested again")
        onMain { preloader.stop() }
    }

    @Test
    fun theUserCanChooseASourceWhileOneIsLookedFor() = runBlocking {
        plugins.addRepository("https://mixed.example.org/manifest.json")
        val testing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val slow = AutoPlaySetup(flowOf(true), flowOf(1080), 1080, { testing.complete(Unit); finish.await(); LinkTest(9_000_000, streamBytesPerSecond = 1_000_000) })
        val vm = watch(autoPlay = slow)
        withTimeout(10_000) { testing.await() }
        vm.chooseSource()
        val list = vm.until { it.step == WatchStep.Torrents }
        assertEquals("Direct links", list.provider?.name)
        // The stream that would have played doesn't open over the list any more.
        finish.complete(Unit)
        delay(500)
        assertEquals(WatchStep.Torrents, vm.state.value.step)
        assertTrue(!vm.state.value.isAutoPlaying && !vm.state.value.canTryAnother)
    }

    @Test
    fun aPlayersStreamsOutlastTheNextTitlesPreparation() = runBlocking {
        plugins.addRepository("https://mixed.example.org/manifest.json")
        val preloader = preloader()
        val found = onMain { preloader.take(target, MediaType.Movie) }
        val vm = watch(torrents = false, found = found)
        onMain {
            // Another title's page takes the preloader over while this one is playing.
            preloader.take(WatchTarget.Movie(551, imdbId = "tt0000551"), MediaType.Movie).release()
        }
        vm.until { it.torrents is UiState.Success && !it.torrentsLoadingMore }
        vm.loadTorrents()
        vm.until { it.torrents is UiState.Success && !it.torrentsLoadingMore && mixedAsked >= 2 }
        onMain { preloader.stop() }
    }

    @Test
    fun streamsFoundLongAgoAreLookedForAgain() = runBlocking {
        val preloader = preloader()
        val first = onMain { preloader.take(target, MediaType.Movie) }
        time = first.startedAt
        assertTrue(first === onMain { preloader.take(target, MediaType.Movie) })
        time += 11 * 60_000L
        assertTrue(first !== onMain { preloader.take(target, MediaType.Movie) }, "its links may have expired")
        onMain { preloader.stop() }
    }

    private companion object {
        /** Written like a real Nuvio provider: CommonJS, async/await, fetch, headers on each stream. */
        val PLUGIN = """
            const BASE = 'https://vidsite.example.com';
            async function getStreams(tmdbId, mediaType, season, episode) {
              const res = await fetch(BASE + '/api/' + mediaType + '/' + tmdbId, { headers: { Referer: BASE + '/' } });
              if (!res.ok) return [];
              const data = await res.json();
              return data.sources.map(s => ({
                name: 'VidSite ' + s.label,
                title: 'Fight Club',
                url: s.file,
                quality: s.label,
                headers: { Referer: BASE + '/' },
                provider: 'vidsite',
              }));
            }
            module.exports = { getStreams };
        """.trimIndent()
    }
}
