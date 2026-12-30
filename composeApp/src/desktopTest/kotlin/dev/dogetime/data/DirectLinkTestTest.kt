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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DirectLinkTestTest {
    private val asked = mutableListOf<String>()
    private val client = HttpClient(MockEngine) {
        expectSuccess = true
        install(HttpTimeout)
        engine {
            addHandler { request ->
                val url = request.url.toString()
                asked += "$url ${request.headers["Referer"]}"
                when {
                    url.endsWith("film.mp4") -> respond(
                        ByteArray(500_000), HttpStatusCode.PartialContent,
                        headersOf(HttpHeaders.ContentRange to listOf("bytes 0-499999/7200000000"), HttpHeaders.ContentType to listOf("video/mp4")),
                    )
                    url.endsWith("removed.mp4") -> respond(ByteArray(1000), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, "1000"))
                    url.endsWith("page") -> respond("<html>", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/html"))
                    url.endsWith("master.m3u8") -> respond(
                        "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x800\nhd/index.m3u8\n" +
                            "#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=640x360\nsd/index.m3u8\n",
                    )
                    url.endsWith("hd/index.m3u8") -> respond("#EXTM3U\n#EXTINF:6.0,\nseg1.ts\n#EXTINF:6.0,\nseg2.ts\n")
                    url.endsWith("seg1.ts") -> respond(ByteArray(300_000), HttpStatusCode.OK)
                    else -> respond("gone", HttpStatusCode.NotFound)
                }
            }
        }
    }

    private fun test(path: String) = runBlocking {
        testDirectLink(
            client,
            TorrentOption("1080p", "a", null, null, null, "", null, null, directUrl = "https://cdn.example/$path", headers = mapOf("Referer" to "https://site.example")),
        )
    }

    @Test
    fun aFileSaysHowBigItIs() {
        val result = assertNotNull(test("film.mp4"))
        assertTrue(result.bytesPerSecond > 0)
        assertEquals(7_200_000_000, result.totalBytes)
        assertEquals(1_000_000, result.neededBytesPerSecond(120))
        assertNull(result.neededBytesPerSecond(null))
    }

    @Test
    fun aPlaylistLeadsToAPieceOfItsBestVideo() {
        val result = assertNotNull(test("v/master.m3u8"))
        assertEquals(1_000_000, result.streamBytesPerSecond)
        assertEquals(1080, result.height, "1920x800 is 1080p without its black bars")
        // Every request carries the link's headers.
        assertEquals(
            listOf("v/master.m3u8", "v/hd/index.m3u8", "v/hd/seg1.ts").map { "https://cdn.example/$it https://site.example" }, asked,
        )
    }

    @Test
    fun whatIsNotAVideoFails() {
        assertNull(test("expired.mp4"))
        assertNull(test("page"))
        assertNull(test("removed.mp4"))
    }
}
