package dev.dogetime.data

import dev.dogetime.domain.TorrentOption
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DirectLinkSizeTest {
    private val asked = CopyOnWriteArrayList<String>()
    private val client = HttpClient(MockEngine) {
        expectSuccess = true
        install(HttpTimeout)
        engine {
            addHandler { request ->
                val path = request.url.encodedPath.removePrefix("/")
                asked += path
                assertEquals("https://site.example", request.headers["Referer"])
                val pieces = (0 until 100).joinToString("") { "#EXTINF:10.0,\ns$it.ts\n" }
                when {
                    path == "film.mp4" -> respond(
                        ByteArray(100_000), HttpStatusCode.PartialContent,
                        headersOf(HttpHeaders.ContentRange to listOf("bytes 0-99999/1503238553"), HttpHeaders.ContentType to listOf("video/mp4")),
                    )
                    path == "page" -> respond("<html>".repeat(500_000), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType to listOf("text/html"), HttpHeaders.ContentLength to listOf("3000000")))
                    path == "removed.mp4" -> respond(ByteArray(1000), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "1000"))
                    path == "master.m3u8" -> respond(
                        "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x800\nhd/index.m3u8\n" +
                            "#EXT-X-STREAM-INF:BANDWIDTH=1600000,RESOLUTION=1280x720\nsilent/index.m3u8\n",
                    )
                    path.endsWith("index.m3u8") -> respond("#EXTM3U\n$pieces#EXT-X-ENDLIST\n")
                    path == "live.m3u8" -> respond("#EXTM3U\n$pieces")
                    path == "ranges.m3u8" -> respond("#EXTM3U\n#EXTINF:6,\n#EXT-X-BYTERANGE:3000000@0\na.ts\n#EXTINF:6,\n#EXT-X-BYTERANGE:2000000\na.ts\n#EXT-X-ENDLIST\n")
                    // Real pieces are smaller than the playlist's (peak) bitrate says.
                    path.startsWith("hd/s") -> respond(ByteArray(5_000_000), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "5000000"))
                    else -> respond("gone", HttpStatusCode.NotFound)
                }
            }
        }
    }

    private fun size(path: String, quality: String = "1080p") = runBlocking {
        directLinkSize(
            client,
            TorrentOption(quality, "a", null, null, null, "", null, null, directUrl = "https://cdn.example/$path", headers = mapOf("Referer" to "https://site.example")),
        )
    }

    @Test
    fun aFilesServerSaysItsSize() {
        val size = size("film.mp4")
        assertEquals(LinkSize(1_503_238_553, isEstimate = false), size)
        assertEquals("1.39 GB", size?.label)
    }

    @Test
    fun aPlaylistsSizeIsEstimatedFromAFewPieces() {
        assertEquals(LinkSize(500_000_000, isEstimate = true), size("master.m3u8"))
        assertTrue(size("master.m3u8")!!.label.startsWith("~"))
        assertTrue(asked.count { it.startsWith("hd/s") } <= 8, "$asked")
    }

    @Test
    fun withoutPieceSizesTheBitrateIsUsed() {
        // The 720p version, as the label says.
        assertEquals(LinkSize(200_000_000, isEstimate = true), size("master.m3u8", "720p"))
    }

    @Test
    fun aPlaylistOfPartsOfOneFileAddsThemUp() {
        assertEquals(5_000_000, size("ranges.m3u8")?.bytes)
    }

    @Test
    fun whatHasNoSizeGivesNone() {
        listOf("live.m3u8", "page", "removed.mp4", "expired.mp4").forEach { assertNull(size(it), it) }
    }
}
