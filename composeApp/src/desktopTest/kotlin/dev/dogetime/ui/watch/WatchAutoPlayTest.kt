package dev.dogetime.ui.watch

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.dogetime.core.TorrentDownloadManager
import dev.dogetime.data.LinkTest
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
import dev.dogetime.domain.RememberedStream
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.WatchTarget
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Play picks a stream by itself, and goes on to the next when one does not start. */
class WatchAutoPlayTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val history = WatchHistoryRepository(db.watchHistoryDao(), scope)
    private val show = MediaItem(247718, MediaType.Tv, "MobLand", "", null, null, 8.1, "2025")
    private val target = WatchTarget.Episode(247718, 1, 3, imdbId = "tt31510819")

    /** The add-on now hands out a new link for the same file. */
    private val client = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        engine {
            addHandler { request ->
                val json = headersOf("Content-Type", "application/json")
                val url = request.url.toString()
                when {
                    url.endsWith("/manifest.json") -> respond(
                        """{"id":"org.example.debrid","name":"Debrid","resources":["stream"],"types":["series"],"idPrefixes":["tt"]}""",
                        HttpStatusCode.OK, json,
                    )
                    // Only the debrid add-on has the file; the built-in ones list nothing here.
                    "/stream/" in url && request.url.host != "debrid.example" -> respond("""{"streams":[]}""", HttpStatusCode.OK, json)
                    "/stream/" in url -> respond(
                        """{"streams":[
                            {"name":"Debrid 1080p","title":"slow","url":"https://cdn.example/slow.mkv"},
                            {"name":"Debrid 1080p","title":"fast","url":"https://cdn.example/fast.mkv"},
                            {"name":"Debrid 1080p","title":"dead","url":"https://cdn.example/dead.mkv"},
                            {"name":"Debrid 1080p","title":"torrent 👤 50\\n🇸🇦","infoHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]}""",
                        HttpStatusCode.OK, json,
                    )
                    else -> respond("{}", HttpStatusCode.NotFound, json)
                }
            }
        }
    }
    private val addons = StreamAddonRepository(db.preferenceDao(), client)
    private val viewModels = mutableListOf<WatchViewModel>()
    private val subtitles = SubtitleDownloader(OpenSubtitlesApi(client), SubdlApi(client), YtsSubsApi(client), StremioSubtitlesApi(client))
    private val downloads = TorrentDownloadManager(DownloadRepository(db.downloadDao()), subtitles)

    private fun watch(resume: Boolean = false, enabled: Boolean = true, language: SubtitleLanguage? = null) = WatchViewModel(
        target = target,
        title = "MobLand S1E3",
        mediaItem = show,
        backdropUrl = null,
        torrentio = TorrentioApi(client),
        addonRepository = addons,
        downloadManager = downloads,
        stremioSubtitles = StremioSubtitlesApi(client),
        openSubtitles = OpenSubtitlesApi(client),
        subdl = SubdlApi(client),
        watchHistory = history,
        resumeLastStream = resume,
        language = flowOf(language),
        autoPlay = AutoPlaySetup(
            enabled = flowOf(enabled),
            preferredQuality = flowOf(1080),
            screenHeight = 1080,
            testLink = { option ->
                when (option.directUrl?.substringAfterLast('/')) {
                    "fast.mkv" -> LinkTest(9_000_000, streamBytesPerSecond = 8_000_000)
                    "slow.mkv" -> LinkTest(8_500_000, streamBytesPerSecond = 8_000_000)
                    else -> null
                }
            },
        ),
    ).also { viewModels += it }

    private suspend fun WatchViewModel.plays(url: String?) = withTimeout(15_000) {
        state.first { (it.step as? WatchStep.Torrent)?.pick?.let { pick -> pick.directUrl == url } == true }
    }

    @AfterTest
    fun tearDown() = runBlocking {
        viewModels.forEach { it.clear() }
        scope.coroutineContext.job.cancelAndJoin()
        delay(200)
        db.close()
    }

    @Test
    fun fastestLinkFirstThenTheOthersThenTheList() = runBlocking {
        addons.install("https://debrid.example/key=1/manifest.json")
        val vm = watch()
        assertTrue(vm.plays("https://cdn.example/fast.mkv").canTryAnother)
        vm.onStreamFailed()
        vm.plays("https://cdn.example/slow.mkv")
        vm.onStreamFailed()
        vm.plays(null) // the torrent
        vm.onStreamFailed()
        val gaveUp = withTimeout(15_000) { vm.state.first { it.step == WatchStep.Torrents } }
        assertFalse(gaveUp.canTryAnother)
        assertTrue(gaveUp.notice != null)
    }

    @Test
    fun onceItPlaysProblemsAreNotSkipped() = runBlocking {
        addons.install("https://debrid.example/key=1/manifest.json")
        val vm = watch()
        val step = vm.plays("https://cdn.example/fast.mkv").step
        vm.onStreamStarted()
        withTimeout(5_000) { vm.state.first { !it.canTryAnother && !it.isAutoPlaying } }
        vm.onStreamFailed()
        delay(200)
        assertEquals(step, vm.state.value.step)
    }

    @Test
    fun theUserCanTakeOver() = runBlocking {
        addons.install("https://debrid.example/key=1/manifest.json")
        val vm = watch()
        vm.plays("https://cdn.example/fast.mkv")
        vm.backToTorrents()
        withTimeout(5_000) { vm.state.first { it.step == WatchStep.Torrents && !it.canTryAnother } }
        vm.onStreamFailed()
        delay(300)
        assertEquals(WatchStep.Torrents, vm.state.value.step)
    }

    @Test
    fun theRememberedStreamGoesFirstAndTheBestReplacesIt() = runBlocking {
        addons.install("https://debrid.example/key=1/manifest.json")
        history.saveProgress(target, show, 600_000, 3_600_000, stream = RememberedStream(RememberedStream.Kind.Torrent, magnet = "magnet:?xt=urn:btih:abc"))
        val vm = watch()
        assertEquals("magnet:?xt=urn:btih:abc", (vm.plays(null).step as WatchStep.Torrent).pick.magnet)
        vm.onStreamFailed()
        vm.plays("https://cdn.example/fast.mkv")
        Unit
    }

    @Test
    fun turnedOffTheListShows() = runBlocking {
        addons.install("https://debrid.example/key=1/manifest.json")
        val state = withTimeout(5_000) { watch(enabled = false).state.first { !it.isCheckingRemembered } }
        assertEquals(WatchStep.Torrents, state.step)
    }

    @Test
    fun aTorrentInTheChosenLanguageGoesBeforeLinksThatArent() = runBlocking {
        addons.install("https://debrid.example/key=1/manifest.json")
        val vm = watch(language = SubtitleLanguage.Arabic)
        vm.plays(null) // the torrent
        vm.onStreamFailed()
        vm.plays("https://cdn.example/fast.mkv")
        Unit
    }
}
