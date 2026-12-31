package dev.dogetime.data

import dev.dogetime.core.playableUrl
import dev.dogetime.domain.TorrentOption
import dev.dogetime.ui.player.HlsVariant
import dev.dogetime.ui.player.parseHlsVariants
import dev.dogetime.ui.player.resolveUrl
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** What a direct link's server did when asked for the video. */
data class LinkTest(
    val bytesPerSecond: Long,
    /** The video file's size, when the server says. */
    val totalBytes: Long? = null,
    /** The speed its playlist says the video needs, for HLS. */
    val streamBytesPerSecond: Long? = null,
    /** The video's real height, when its playlist says. */
    val height: Int? = null,
) {
    /** The speed the video needs to play without stopping, or null if unknown. */
    fun neededBytesPerSecond(runtimeMinutes: Int?): Long? =
        streamBytesPerSecond ?: totalBytes?.let { total -> runtimeMinutes?.takeIf { it > 0 }?.let { total / (it * 60L) } }
}

/** Enough to tell the speed, without using up much of anyone's data. */
private const val MAX_BYTES = 2_000_000
private const val MAX_MS = 1_500L
private const val WHOLE_TEST_MS = 6_000L

/** Smaller than any episode: a "this video was removed" clip, or an error page. */
internal const val MIN_VIDEO_BYTES = 1_000_000L

/** They'd contradict the test's own request. */
private val SKIPPED_HEADERS = setOf("range", "host", "content-length", "content-type", "accept-encoding")

/**
 * Downloads the first moments of [option]'s video, with the headers the player would send. Null when
 * the link doesn't work: it's refused, takes too long, or isn't a video.
 */
suspend fun testDirectLink(client: HttpClient, option: TorrentOption): LinkTest? {
    val link = option.directUrl ?: return null
    return try {
        withTimeoutOrNull(WHOLE_TEST_MS) {
            val url = playableUrl(link)
            val first = client.fetchStart(url, option.headers)
            when {
                first.isPlaylist -> testHls(client, url, option.headers, first.bytes.decodeToString())
                first.contentType.startsWith("text/") || first.contentType.endsWith("/json") -> null
                first.totalBytes != null && first.totalBytes < MIN_VIDEO_BYTES -> null
                else -> first.bytesPerSecond?.let { LinkTest(it, totalBytes = first.totalBytes) }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** A playlist itself is tiny, so a piece of the video it leads to is what's timed. */
private suspend fun testHls(client: HttpClient, url: String, headers: Map<String, String>, playlist: String): LinkTest? {
    // The player picks the best bitrate.
    val best: HlsVariant? = parseHlsVariants(playlist, url).maxByOrNull { it.bitrate }
    val mediaUrl = best?.url ?: url
    val media = if (best == null) playlist else client.fetchStart(mediaUrl, headers).bytes.decodeToString()
    val lines = media.lines().map { it.trim() }
    val index = lines.indexOfFirst { it.isNotEmpty() && !it.startsWith("#") }
    if (index < 0) return null
    val segment = client.fetchStart(resolveUrl(mediaUrl, lines[index]), headers)
    val speed = segment.bytesPerSecond ?: return null
    val seconds = lines.take(index).lastOrNull { it.startsWith("#EXTINF:") }
        ?.substringAfter(':')?.substringBefore(',')?.toDoubleOrNull()?.takeIf { it > 0 }
    return LinkTest(
        bytesPerSecond = speed,
        streamBytesPerSecond = best?.bitrate?.takeIf { it > 0 }?.let { it / 8 }
            ?: segment.totalBytes?.let { total -> seconds?.let { (total / it).toLong() } },
        height = best?.qualityHeight?.takeIf { it > 0 },
    )
}

private class Start(val bytes: ByteArray, val bytesPerSecond: Long?, val totalBytes: Long?, val contentType: String) {
    val isPlaylist: Boolean = bytes.decodeToString(0, minOf(bytes.size, 16)).removePrefix("\uFEFF").startsWith("#EXTM3U")
}

private suspend fun HttpClient.fetchStart(url: String, headers: Map<String, String>): Start {
    val asked = TimeSource.Monotonic.markNow()
    return prepareGet(url) { videoHeaders(headers) }.execute { response ->
        val channel = response.bodyAsChannel()
        val arrived = mutableListOf<Arrived>()
        // Only the beginning is kept: a playlist fits in it, and a video isn't needed.
        val kept = ByteArray(256 * 1024)
        var total = 0
        withTimeoutOrNull(MAX_MS) {
            val buffer = ByteArray(64 * 1024)
            while (total < MAX_BYTES) {
                val read = channel.readAvailable(buffer)
                if (read < 0) break
                if (total < kept.size) buffer.copyInto(kept, total, 0, minOf(read, kept.size - total))
                total += read
                arrived += Arrived(asked.elapsedNow().inWholeMicroseconds, total.toLong())
            }
        }
        // It may all come at once, with no time in between to measure: then since it was asked for.
        val speed = speedOf(arrived) ?: arrived.lastOrNull()?.takeIf { it.total > 0 }?.let { it.total * 1_000_000 / maxOf(it.micros, 1) }
        Start(kept.copyOf(minOf(total, kept.size)), speed, response.totalBytes(), response.contentType()?.toString().orEmpty().substringBefore(';').lowercase())
    }
}

internal fun HttpRequestBuilder.videoHeaders(headers: Map<String, String>) {
    headers.forEach { (name, value) -> if (name.lowercase() !in SKIPPED_HEADERS) header(name, value) }
    header(HttpHeaders.Range, "bytes=0-")
    header(HttpHeaders.AcceptEncoding, "identity")
    timeout { connectTimeoutMillis = 4_000; socketTimeoutMillis = 4_000 }
}

/** "bytes 0-99/1234" names the whole file's size; without ranges, it's the response's own. */
internal fun HttpResponse.totalBytes(): Long? =
    headers[HttpHeaders.ContentRange]?.substringAfterLast('/')?.toLongOrNull() ?: contentLength()?.takeIf { headers[HttpHeaders.ContentRange] == null }
