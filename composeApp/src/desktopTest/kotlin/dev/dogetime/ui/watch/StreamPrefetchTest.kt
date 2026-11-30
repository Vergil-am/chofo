package dev.dogetime.ui.watch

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
import dev.dogetime.data.YtsSubsApi
import dev.dogetime.data.addons.StreamAddon
import dev.dogetime.data.addons.StreamAddonRepository
import dev.dogetime.data.local.AppDatabase
import dev.dogetime.domain.WatchTarget
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Opening the watch screen asks every add-on at once. Their streams are listed together under
 * "Torrents", growing as each add-on answers, grouped by add-on.
 */
class StreamPrefetchTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val target = WatchTarget.Movie(550, imdbId = "tt0137523")

    /** Requests per add-on host. */
    private val hits = ConcurrentHashMap<String, AtomicInteger>()

    /** Held until released, to see that the add-ons are asked at the same time, not one by one. */
    private val release = CompletableDeferred<Unit>()

    /** Torrentio answers at once; the others wait for [release]; Comet is down. */
    private val fastHost = "torrentio.strem.fun"
    private val brokenHost = "comet.feels.legal"

    private val client = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        engine {
            addHandler { request ->
                val host = request.url.host
                hits.getOrPut(host) { AtomicInteger() }.incrementAndGet()
                if (host != fastHost) release.await()
                if (host == brokenHost) return@addHandler respond("down", HttpStatusCode.ServiceUnavailable)
                respond(
                    """{"streams":[{"name":"$host 1080p","title":"Fight.Club.1999.1080p","infoHash":"${host.hashCode().toUInt().toString(16)}"}]}""",
                    HttpStatusCode.OK,
                    headersOf("Content-Type", "application/json"),
                )
            }
        }
    }
    private val subtitles = SubtitleDownloader(OpenSubtitlesApi(client), SubdlApi(client), YtsSubsApi(client), StremioSubtitlesApi(client))
    private val vm = WatchViewModel(
        target = target,
        title = "Fight Club",
        mediaItem = null,
        backdropUrl = null,
        torrentio = TorrentioApi(client),
        addonRepository = StreamAddonRepository(db.preferenceDao(), client),
        downloadManager = TorrentDownloadManager(DownloadRepository(db.downloadDao()), subtitles),
        stremioSubtitles = StremioSubtitlesApi(client),
        openSubtitles = OpenSubtitlesApi(client),
        subdl = SubdlApi(client),
    )

    @AfterTest
    fun tearDown() = runBlocking {
        vm.clear()
        delay(200)
        db.close()
    }

    @Test
    fun everyAddOnIsAskedAtOnceAndListedTogether() = runBlocking {
        val providers = withTimeout(5_000) { vm.state.first { it.addons.isNotEmpty() && !it.isCheckingRemembered } }.addons
        assertEquals(listOf(TorrentsProvider), providers)
        val addonCount = StreamAddon.Defaults.size

        // Every add-on is asked before any of the slow ones has answered...
        withTimeout(5_000) { while (hits.size < addonCount) delay(10) }
        // ...and the fast one's streams show already, with more on the way.
        val early = withTimeout(5_000) { vm.state.first { it.torrents is UiState.Success } }
        assertTrue(early.torrentsLoadingMore)
        assertEquals(listOf("Torrentio"), (early.torrents as UiState.Success).data.map { it.addonName })

        release.complete(Unit)
        val done = withTimeout(5_000) { vm.state.first { it.torrents is UiState.Success && !it.torrentsLoadingMore } }
        val streams = (done.torrents as UiState.Success).data
        // Torrentio first (it answered first), then the others; Comet, which is down, is left out.
        assertEquals("Torrentio", streams.first().addonName)
        assertEquals(StreamAddon.Defaults.map { it.name }.toSet() - "Comet", streams.mapNotNull { it.addonName }.toSet())
        assertTrue(streams.isFromSeveralSources(), "so the list shows a header per add-on")
        assertTrue(hits.values.all { it.get() == 1 }, hits.toString())

        // Retry asks every add-on again.
        vm.loadTorrents()
        withTimeout(5_000) { while (hits.values.sumOf { it.get() } < addonCount * 2) delay(10) }
        withTimeout(5_000) { vm.state.first { it.torrents is UiState.Success && !it.torrentsLoadingMore } }
        assertTrue(hits.values.all { it.get() == 2 }, hits.toString())
    }
}
