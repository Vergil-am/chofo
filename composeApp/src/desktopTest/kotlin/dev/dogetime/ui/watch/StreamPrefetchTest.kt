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

/** Opening the watch screen fetches every provider's list at once, so switching provider is instant. */
class StreamPrefetchTest {
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val target = WatchTarget.Movie(550, imdbId = "tt0137523")

    /** Requests per add-on host. */
    private val hits = ConcurrentHashMap<String, AtomicInteger>()

    /** Held until released, to see that the add-ons are asked at the same time, not one by one. */
    private val release = CompletableDeferred<Unit>()

    private val client = HttpClient(MockEngine) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        engine {
            addHandler { request ->
                val host = request.url.host
                hits.getOrPut(host) { AtomicInteger() }.incrementAndGet()
                release.await()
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
    fun everyProviderIsFetchedOnceAndInParallel() = runBlocking {
        val addons = withTimeout(5_000) { vm.state.first { it.addons.size >= 2 } }.addons
        // All of them are asked while none has answered yet.
        withTimeout(5_000) { while (hits.size < addons.size) delay(10) }
        release.complete(Unit)

        val first = withTimeout(5_000) { vm.state.first { it.torrents is UiState.Success } }
        assertEquals(addons.first().id, first.provider?.id)

        // Switching provider: the list is there already, without another request.
        val other = addons.last()
        vm.selectProvider(other)
        val shown = assertIs<UiState.Success<List<dev.dogetime.domain.TorrentOption>>>(vm.state.value.torrents, "shown at once, no spinner")
        val option = shown.data.single()
        assertEquals(other.name, option.addonName, "the new provider's list, not the old one's")
        assertTrue(hits.values.all { it.get() == 1 }, hits.toString())

        // Retry fetches that provider again.
        vm.loadTorrents()
        withTimeout(5_000) { while (hits.values.sumOf { it.get() } < addons.size + 1) delay(10) }
        withTimeout(5_000) { vm.state.first { it.torrents is UiState.Success } }
        assertEquals(addons.size + 1, hits.values.sumOf { it.get() })
    }
}
