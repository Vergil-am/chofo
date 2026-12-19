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
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.WatchTarget
import dev.dogetime.plugins.PluginEnvironment
import dev.dogetime.plugins.PluginManager
import dev.dogetime.plugins.createPluginEngine
import dev.dogetime.ui.watch.WatchUiState
import dev.dogetime.ui.watch.WatchViewModel
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A Hayase extension, end to end: installed like a plugin, its anime torrents listed under "Torrents". */
class HayaseWatchTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val client = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        engine {
            addHandler { request ->
                val url = request.url.toString()
                when {
                    url == "https://ext.example.com/index.json" -> respond(
                        """[{"manifestVersion":2,"name":"Fake Nyaa","id":"fake-nyaa","version":"1.0.0","type":"torrent","code":"https://ext.example.com/nyaa.js"}]""",
                    )
                    url == "https://ext.example.com/nyaa.js" -> respond(EXTENSION)
                    url == "https://api.ani.zip/mappings?kitsu_id=46474" -> respond(
                        """{"episodeCount":28,"episodes":{"2":{"anidbEid":271419,"absoluteEpisodeNumber":2}},
                           "mappings":{"kitsu_id":46474,"anilist_id":154587,"anidb_id":17617}}""",
                    )
                    url == "https://graphql.anilist.co" -> respond(
                        """{"data":{"Media":{"id":154587,"format":"TV","status":"RELEASING","episodes":28,"title":{"romaji":"Sousou no Frieren"},"synonyms":[]}}}""",
                    )
                    url.startsWith("https://search.example.com/") -> respond(
                        """[{"t":"[SubsPlease] Sousou no Frieren - 02 (1080p)","h":"aaaa1111","s":120,"size":1450000000}]""",
                    )
                    else -> respond("missing $url", HttpStatusCode.NotFound)
                }
            }
        }
    }

    private val plugins = PluginManager(client, PreferencePluginStorage(db.preferenceDao()), createPluginEngine(client, PluginEnvironment()), scope)
    private val viewModels = mutableListOf<WatchViewModel>()
    private val subtitles = SubtitleDownloader(OpenSubtitlesApi(client), SubdlApi(client), YtsSubsApi(client), StremioSubtitlesApi(client))

    private fun watch(target: WatchTarget, item: MediaItem) = WatchViewModel(
        target = target,
        title = item.title,
        mediaItem = item,
        backdropUrl = null,
        torrentio = TorrentioApi(client),
        addonRepository = StreamAddonRepository(db.preferenceDao(), client),
        downloadManager = TorrentDownloadManager(DownloadRepository(db.downloadDao()), subtitles),
        stremioSubtitles = StremioSubtitlesApi(client),
        openSubtitles = OpenSubtitlesApi(client),
        subdl = SubdlApi(client),
        watchHistory = WatchHistoryRepository(db.watchHistoryDao(), scope),
        plugins = PluginStreams(plugins),
    ).also { viewModels += it }

    private suspend fun WatchViewModel.until(predicate: (WatchUiState) -> Boolean): WatchUiState =
        withTimeoutOrNull(10_000) { state.first(predicate) }
            ?: error("timed out; state: provider=${state.value.provider?.name} torrents=${state.value.torrents} loadingMore=${state.value.torrentsLoadingMore} addons=${state.value.addons.map { it.name }}")

    @AfterTest
    fun tearDown() = runBlocking {
        viewModels.forEach { it.clear() }
        scope.coroutineContext.job.cancelAndJoin()
        delay(200)
        db.close()
    }

    @Test
    fun anAnimeEpisodesHayaseTorrentsAreListedUnderTorrents() = runBlocking {
        plugins.addRepository("https://ext.example.com/index.json")
        val frieren = MediaItem(46474, MediaType.Anime, "Frieren", "", null, null, 9.0, "2023")
        val vm = watch(WatchTarget.Episode(46474, 1, 2, kitsuId = 46474), frieren)

        val addons = vm.until { s -> !s.isCheckingRemembered && s.addons.isNotEmpty() }.addons
        assertEquals(listOf("Torrents"), addons.map { it.name }, "no \"Direct links\": Hayase results are torrents")

        vm.selectProvider(addons.single())
        val done = vm.until { it.provider?.id == addons.single().id && !it.torrentsLoadingMore && it.torrents !is UiState.Loading }
        val streams = assertIs<UiState.Success<List<TorrentOption>>>(done.torrents).data
        val hayase = streams.single { it.addonName == "Fake Nyaa" }
        assertTrue(hayase.isTorrent)
        assertTrue(hayase.magnet.startsWith("magnet:?xt=urn:btih:aaaa1111"), hayase.magnet)
        assertEquals("1080p", hayase.quality)
        assertEquals(120, hayase.seeders)
    }

    @Test
    fun hayaseExtensionsAreNotUsedForOtherShows() = runBlocking {
        plugins.addRepository("https://ext.example.com/index.json")
        val show = MediaItem(1396, MediaType.Tv, "Breaking Bad", "", null, null, 9.5, "2008")
        val vm = watch(WatchTarget.Episode(1396, 1, 1, imdbId = "tt0903747"), show)
        val state = vm.until { !it.isCheckingRemembered }
        delay(300)
        assertTrue(vm.state.value.addons.none { it.name == "Direct links" }, state.addons.toString())
    }

    private companion object {
        val EXTENSION = """
            async function search (query) {
              const res = await query.fetch('https://search.example.com/?q=' + encodeURIComponent(query.titles[0]) + '&ep=' + query.episode);
              return (await res.json()).map(r => ({ title: r.t, link: '', hash: r.h, seeders: r.s, leechers: 0, downloads: 0, size: r.size, date: new Date(0), accuracy: 'medium' }));
            }
            var ext_default = { single (q) { return search(q) }, batch (q) { return search(q) } };
            export { ext_default as default };
        """.trimIndent()
    }
}
