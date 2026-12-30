package dev.dogetime.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.dogetime.data.createHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Downloads from a real server on this machine. */
class DirectDownloaderTest {
    private val dir = Files.createTempDirectory("chofo-direct").toFile()
    private val executor = Executors.newCachedThreadPool()
    private val requests = CopyOnWriteArrayList<Pair<String, String?>>()
    private var answer: (HttpExchange) -> Unit = {}
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = this@DirectDownloaderTest.executor
        createContext("/") { exchange ->
            requests += exchange.requestURI.toString() to exchange.requestHeaders.getFirst("Range")
            exchange.use { runCatching { answer(it) } }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val client = createHttpClient()
    private val downloader = DirectDownloader(client, retryDelayMs = 1, minVideoBytes = 100)
    private val video = byteArrayOf(0, 0, 0, 0) + "ftypisom".encodeToByteArray() + Random(1).nextBytes(600_000)
    private val progress = DirectProgress()

    @AfterTest
    fun tearDown() {
        client.close()
        server.stop(0)
        executor.shutdownNow()
        dir.deleteRecursively()
    }

    private fun download(path: String, height: Int? = null, headers: Map<String, String> = emptyMap()): File =
        runBlocking(Dispatchers.IO) { downloader.download(base + path, headers, dir, "Film", height, progress) }

    private fun HttpExchange.send(bytes: ByteArray, type: String = "video/mp4", status: Int = 200) {
        responseHeaders.add("Content-Type", type)
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        responseBody.write(bytes)
    }

    /** As servers with ranges do; sends no more than [limit] bytes before it hangs up. */
    private fun HttpExchange.sendRange(bytes: ByteArray, limit: Int = Int.MAX_VALUE) {
        val (from, to) = requestHeaders.getFirst("Range").removePrefix("bytes=").split('-').let { it[0].toInt() to (it[1].toIntOrNull() ?: bytes.lastIndex) }
        responseHeaders.add("Content-Range", "bytes $from-$to/${bytes.size}")
        sendResponseHeaders(206, (to + 1 - from).toLong())
        responseBody.write(bytes, from, minOf(limit, to + 1 - from))
        responseBody.flush()
    }

    @Test
    fun aFileIsSavedAndNamedByWhatItIs() {
        answer = { if (it.requestHeaders.getFirst("Referer") == "https://a.b/") it.send(video, "application/octet-stream") else it.send(ByteArray(0), status = 403) }
        val file = download("/v?x=1", headers = mapOf("Referer" to "https://a.b/", "range" to "bytes=5-"))
        assertEquals("Film.mp4", file.name)
        assertContentEquals(video, file.readBytes())
        assertEquals(1f, progress.fraction)
        assertEquals(listOf("Film.mp4"), dir.list()!!.toList())
    }

    @Test
    fun aLostConnectionCarriesOnWhereItWas() {
        answer = { it.sendRange(video, limit = 150_000) }
        assertContentEquals(video, download("/v.mp4").readBytes())
        assertTrue(requests.size >= 4)
        assertTrue(requests.drop(1).none { it.second == "bytes=0-" }, requests.toString())
    }

    @Test
    fun anExpiredLinkCarriesOnUnderANewOneUnlessTheVideoIsAnother() {
        answer = { if (requests.size == 1) it.sendRange(video, limit = 200_000) else it.send(ByteArray(0), status = 403) }
        val error = assertFailsWith<DirectDownloadException> { download("/old.mp4") }
        assertTrue("expired" in error.message!!)
        val had = File(dir, "video.part").length()
        assertTrue(had > 0)
        requests.clear()
        answer = { it.sendRange(video) }
        assertContentEquals(video, download("/new.mp4").readBytes())
        assertEquals(listOf<Pair<String, String?>>("/new.mp4" to "bytes=$had-"), requests.toList())

        File(dir, "video.part").writeBytes(ByteArray(1_000))
        File(dir, "video.size").writeText("999999")
        assertContentEquals(video, download("/other.mp4").readBytes())
    }

    @Test
    fun aServerWithoutRangesStartsOver() {
        File(dir, "video.part").writeBytes(ByteArray(1_000))
        File(dir, "video.size").writeText(video.size.toString())
        answer = { it.send(video) }
        assertContentEquals(video, download("/v.mp4").readBytes())
    }

    @Test
    fun whatIsNotAVideoIsRefused() {
        answer = { it.send("<html>removed</html>".repeat(50).encodeToByteArray(), "text/html") }
        assertFailsWith<DirectDownloadException> { download("/v.mp4") }
        answer = { it.send(ByteArray(50)) }
        assertFailsWith<DirectDownloadException> { download("/v.mp4") }
    }

    private val pieces = (0 until 12).associate { "/p/seg$it.jpg" to Random(it).nextBytes(5_000) }
    private var key = ByteArray(16) { 7 }
    private val media = buildString {
        appendLine("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-KEY:METHOD=AES-128,URI=\"/key?id=1\"")
        pieces.keys.forEach { appendLine("#EXTINF:4.0,\n${it.substringAfterLast('/')}?t=1") }
        appendLine("#EXT-X-ENDLIST")
    }

    private fun hls(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        when {
            path == "/master.m3u8" -> exchange.send(
                """
                #EXTM3U
                #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",URI="p/audio.m3u8"
                #EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=3840x2160,AUDIO="a"
                p/4k.m3u8
                #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x800,AUDIO="a"
                p/1080.m3u8
                """.trimIndent().encodeToByteArray(), "application/vnd.apple.mpegurl",
            )
            path.endsWith(".m3u8") -> exchange.send(media.encodeToByteArray(), "text/plain")
            path == "/key" -> exchange.send(key)
            else -> pieces[path]?.let { exchange.send(it, "image/jpeg") } ?: exchange.send(ByteArray(0), status = 404)
        }
    }

    @Test
    fun hlsIsSavedAsPiecesWithAPlaylistInTheWantedQuality() {
        answer = ::hls
        val file = download("/master.m3u8", height = 1080)
        assertEquals("Film.m3u8", file.name)
        assertTrue(requests.none { "4k" in it.first })
        val master = file.readText()
        assertTrue("URI=\"audio0.m3u8\"" in master && "http" !in master, master)
        val list = File(dir, "video.m3u8").readLines()
        val files = list.filter { !it.startsWith("#") }.map { File(dir, it) }
        assertEquals(pieces.values.map { it.toList() }, files.map { it.readBytes().toList() })
        assertTrue("#EXT-X-KEY:METHOD=AES-128,URI=\"video/r0.ts\"" in list)
        assertEquals(1f, progress.fraction)
        assertEquals(2 * 60_000L, progress.totalBytes)
    }

    @Test
    fun hlsOnlyFetchesTheMissingPieces() {
        answer = ::hls
        val file = download("/p/1080.m3u8")
        File(dir, "video/3.ts").delete()
        requests.clear()
        download("/p/1080.m3u8?new=token")
        assertEquals(listOf("/p/seg3.jpg?t=1"), requests.map { it.first }.filter { "seg" in it })
        // A new key: the old pieces don't go with it.
        key = ByteArray(16) { 8 }
        requests.clear()
        download("/p/1080.m3u8")
        assertEquals(12, requests.count { "seg" in it.first })
        assertTrue(file.isFile)
    }

    @Test
    fun partsOfOneFileAreSavedApart() {
        val whole = Random(5).nextBytes(3_000)
        answer = {
            if (it.requestURI.path == "/v.m3u8") {
                it.send(
                    """
                    #EXTM3U
                    #EXT-X-PLAYLIST-TYPE:VOD
                    #EXT-X-MAP:URI="all.mp4",BYTERANGE="100@0"
                    #EXTINF:4,
                    #EXT-X-BYTERANGE:1900@100
                    all.mp4
                    #EXTINF:4,
                    #EXT-X-BYTERANGE:1000
                    all.mp4
                    """.trimIndent().encodeToByteArray(),
                )
            } else it.sendRange(whole)
        }
        val text = download("/v.m3u8").readText()
        val saved = listOf("video/r0.mp4", "video/0.mp4", "video/1.mp4").map { File(dir, it).readBytes() }
        assertContentEquals(whole, saved.reduce { a, b -> a + b })
        assertFalse("BYTERANGE" in text, text)
        assertTrue(text.trimEnd().endsWith("#EXT-X-ENDLIST"))
    }

    @Test
    fun liveAndProtectedStreamsAreRefused() {
        answer = { it.send("#EXTM3U\n#EXTINF:4,\na.ts\n".encodeToByteArray()) }
        assertTrue("Live" in assertFailsWith<DirectDownloadException> { download("/v.m3u8") }.message!!)
        answer = { it.send("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST".encodeToByteArray()) }
        assertTrue("protected" in assertFailsWith<DirectDownloadException> { download("/v.m3u8") }.message!!)
    }

    @Test
    fun namesAreSafe() {
        assertEquals("Mob Land S1E3", safeFileName("Mob/Land: S1E3?"))
        assertEquals("video", safeFileName("../.."))
        assertEquals("مسلسل 1", safeFileName("مسلسل 1"))
    }
}
