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
                    else -> respond("missing $url", HttpStatusCode.NotFound)
                }
            }
        }
    }

    private val plugins = PluginManager(
        client,
        PreferencePluginStorage(db.preferenceDao()),
        createPluginEngine(client, PluginEnvironment()),
        scope,
    )
    private val viewModels = mutableListOf<WatchViewModel>()
    private val subtitles = SubtitleDownloader(OpenSubtitlesApi(client), SubdlApi(client), YtsSubsApi(client), StremioSubtitlesApi(client))

    private fun watch(resume: Boolean = false) = WatchViewModel(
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
        // One "Plugins" provider after the built-in add-ons, not one per plugin.
        val addons = vm.until { s -> !s.isCheckingRemembered && s.addons.any { it.name == "Plugins" } }.addons
        assertEquals(1, addons.count { PluginStreams(plugins).owns(it) })
        val provider = addons.last()
        assertEquals("Plugins", provider.name)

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
        assertTrue(streams.isFromSeveralSources(), "so the list shows a header per plugin")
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
        val provider = vm.until { s -> !s.isCheckingRemembered && s.addons.any { it.name == "Plugins" } }.addons.last()
        vm.selectProvider(provider)
        val error = assertIs<UiState.Error>(vm.until { it.provider?.id == provider.id && it.torrents !is UiState.Loading }.torrents)
        assertTrue("site changed" in error.message, error.message)
    }

    @Test
    fun turnedOffPluginsAreNotOffered() = runBlocking {
        vidSiteAnswers.complete(Unit)
        plugins.addRepository("https://plugins.example.com/manifest.json")
        plugins.setEnabled(false)
        val state = watch().until { !it.isCheckingRemembered }
        delay(300)
        assertTrue(state.addons.none { it.name == "Plugins" })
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
