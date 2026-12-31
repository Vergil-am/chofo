package dev.dogetime.core

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.sun.net.httpserver.HttpServer
import dev.dogetime.data.DownloadRepository
import dev.dogetime.data.OpenSubtitlesApi
import dev.dogetime.data.StremioSubtitlesApi
import dev.dogetime.data.SubdlApi
import dev.dogetime.data.SubtitleDownloader
import dev.dogetime.data.YtsSubsApi
import dev.dogetime.data.createHttpClient
import dev.dogetime.data.local.AppDatabase
import dev.dogetime.domain.DownloadItem
import dev.dogetime.domain.DownloadStatus
import dev.dogetime.torrent.torrentDataDir
import io.ktor.client.engine.mock.respond
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pausing, resuming, playing and deleting a direct link's download. */
class DirectDownloadManagerTest {
    // Downloads go to the home folder: this test has its own. (The app's data folder is looked up first, and stays.)
    private val realHome = System.getProperty("user.home").also { torrentDataDir() }
    private val home = Files.createTempDirectory("chofo-home").toFile().also {
        File(it, "Downloads").mkdirs()
        System.setProperty("user.home", it.path)
    }
    private val video = byteArrayOf(0, 0, 0, 0) + "ftypisom".encodeToByteArray() + Random(1).nextBytes(3_000_000)
    private val ranges = CopyOnWriteArrayList<String>()
    @Volatile private var slow = true
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = this@DirectDownloadManagerTest.executor
        createContext("/") { exchange ->
            runCatching {
                val range = exchange.requestHeaders.getFirst("Range").also { ranges += it }
                val from = range.removePrefix("bytes=").substringBefore('-').toInt()
                exchange.responseHeaders.add("Content-Range", "bytes $from-${video.lastIndex}/${video.size}")
                exchange.sendResponseHeaders(206, (video.size - from).toLong())
                for (at in from until video.size step 100_000) {
                    exchange.responseBody.write(video, at, minOf(100_000, video.size - at))
                    exchange.responseBody.flush()
                    if (slow) Thread.sleep(100)
                }
            }
            exchange.close()
        }
        start()
    }
    private val db = Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
    private val client = createHttpClient()
    private val repository = DownloadRepository(db.downloadDao())
    private val manager = TorrentDownloadManager(
        repository, SubtitleDownloader(OpenSubtitlesApi(client), SubdlApi(client), YtsSubsApi(client), StremioSubtitlesApi(client)), client,
    )
    private val item = DownloadItem(
        id = "link_7_a_movie", title = "Film: One", magnet = "", infoHash = "link_7_a",
        directUrl = "http://127.0.0.1:${server.address.port}/v", headers = mapOf("Referer" to "https://a.b/"),
    )

    @AfterTest
    fun tearDown() {
        System.setProperty("user.home", realHome)
        server.stop(0)
        executor.shutdownNow()
        client.close()
        db.close()
        home.deleteRecursively()
    }

    private suspend fun until(condition: (DownloadItem?) -> Boolean) = withTimeout(15_000) { repository.observeById(item.id).first(condition) }

    @Test
    fun aMegaDownloadKeepsItsLinkAndCarriesOnFromAnotherAddress() = runBlocking {
        val key = ByteArray(32) { it.toByte() }
        val link = "https://mega.nz/file/AbCdEfGh#" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        val parsed = MegaLink.parse(link)!!
        val encrypted = javax.crypto.Cipher.getInstance("AES/CTR/NoPadding").run {
            init(1, javax.crypto.spec.SecretKeySpec(parsed.aesKey, "AES"), javax.crypto.spec.IvParameterSpec(parsed.nonce + ByteArray(8)))
            doFinal(video)
        }
        val starts = CopyOnWriteArrayList<Int>()
        fun megaServer() = MegaStreamServer(
            io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { request ->
                if (request.url.host == "g.api.mega.co.nz") respond("""[{"s":${video.size},"g":"https://gfs.example/dl/1"}]""")
                else {
                    val from = request.url.toString().substringAfterLast('/').substringBefore('-').toInt().also { starts += it }
                    respond(
                        writer(Dispatchers.IO) {
                            for (at in from until video.size step 100_000) {
                                channel.writeFully(encrypted, at, minOf(at + 100_000, video.size))
                                channel.flush()
                                if (slow) kotlinx.coroutines.delay(100)
                            }
                        }.channel,
                    )
                }
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        )
        val before = Mega.server
        val first = megaServer().also { Mega.server = it }
        val second = megaServer()
        try {
            manager.startDownload(item.copy(directUrl = link, headers = emptyMap()))
            until { it != null && it.downloadedBytes > 200_000 }
            manager.pauseDownload(item.id)
            assertEquals(link, until { it?.status == DownloadStatus.PAUSED }!!.directUrl)

            // As after a restart: the old address is gone.
            first.stop()
            Mega.server = second
            slow = false
            manager.resumeDownload(item.id)
            val done = until { it?.status == DownloadStatus.COMPLETED }!!
            assertEquals(link, done.directUrl)
            assertTrue(starts.last() > 0, "carried on: $starts")
            assertContentEquals(video, File(done.videoFilePath!!).readBytes())
        } finally {
            second.stop()
            Mega.server = before
        }
    }

    @Test
    fun pausesResumesPlaysAndDeletes() = runBlocking {
        manager.startDownload(item)
        val running = until { it != null && it.downloadedBytes > 200_000 && it.downloadRate > 0 }!!
        assertEquals(video.size.toLong(), running.totalBytes)
        manager.pauseDownload(item.id)
        val paused = until { it?.status == DownloadStatus.PAUSED }!!
        assertEquals(item.headers, paused.headers)

        slow = false
        manager.resumeDownload(item.id)
        val done = until { it?.status == DownloadStatus.COMPLETED }!!
        assertEquals(2, ranges.size)
        assertTrue(ranges[1] != "bytes=0-", "carried on: $ranges")
        val file = File(done.videoFilePath!!)
        assertEquals("Film One.mp4", file.name)
        assertContentEquals(video, file.readBytes())
        assertEquals(done.videoFilePath, manager.resolveOfflinePlayback(done).videoFilePath)

        manager.cancelDownload(item.id)
        until { it == null }
        assertFalse(file.parentFile.exists())
    }

    @Test
    fun deletingARunningDownloadLeavesNothing() = runBlocking {
        manager.startDownload(item)
        until { it != null && it.downloadedBytes > 200_000 }
        manager.cancelDownload(item.id)
        until { it == null }
        kotlinx.coroutines.delay(1_500)
        assertEquals(null, repository.getById(item.id))
        assertFalse(File(home, "Downloads/Chofo/link_7_a").exists())
    }
}
