package dev.dogetime.data

import dev.dogetime.core.playableUrl
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.qualityHeight
import dev.dogetime.ui.components.formatBytes
import dev.dogetime.ui.player.bestFor
import dev.dogetime.ui.player.parseHlsVariants
import dev.dogetime.ui.player.resolveUrl
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** How big a direct link's video is. [isEstimate] for HLS, whose pieces aren't all asked for theirs. */
data class LinkSize(val bytes: Long, val isEstimate: Boolean) {
    /** "1.45 GB", or "~1.45 GB" for an estimate. */
    val label: String get() = (if (isEstimate) "~" else "") + formatBytes(bytes)
}

private const val WHOLE_LOOKUP_MS = 10_000L
private const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024

/** Bitrates vary along a video, so a few pieces spread over it are asked for their size. */
private const val PIECES_ASKED = 4

/**
 * Asks [option]'s server how big its video is, without downloading it. For HLS it's about the version
 * a download would save. Null when the server doesn't say, or the link doesn't work.
 */
suspend fun directLinkSize(client: HttpClient, option: TorrentOption): LinkSize? {
    val url = option.directUrl ?: return null
    return try {
        withTimeoutOrNull(WHOLE_LOOKUP_MS) {
            val answer = client.ask(playableUrl(url), option.headers)
            val playlist = answer.playlist
            when {
                playlist != null -> hlsSize(client, option, playlist)
                answer.contentType.startsWith("text/") || answer.contentType.endsWith("/json") -> null
                else -> answer.totalBytes?.takeIf { it >= MIN_VIDEO_BYTES }?.let { LinkSize(it, isEstimate = false) }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private suspend fun hlsSize(client: HttpClient, option: TorrentOption, first: Playlist): LinkSize? {
    val variant = parseHlsVariants(first.text, first.url).bestFor(qualityHeight(option.quality))
    val media = if (variant == null) first else client.ask(variant.url, option.headers).playlist ?: return null
    val lines = media.text.lines().map { it.trim() }
    // A live stream has no size.
    if (lines.none { it == "#EXT-X-ENDLIST" || it == "#EXT-X-PLAYLIST-TYPE:VOD" }) return null

    class Piece(val url: String, val seconds: Double, val bytes: Long?)
    val pieces = mutableListOf<Piece>()
    var seconds = 0.0
    var bytes: Long? = null
    for (line in lines) when {
        line.startsWith("#EXTINF:") -> seconds = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
        line.startsWith("#EXT-X-BYTERANGE:") -> bytes = line.substringAfter(':').substringBefore('@').trim().toLongOrNull()
        line.isNotEmpty() && !line.startsWith("#") -> {
            pieces += Piece(resolveUrl(media.url, line), seconds, bytes)
            seconds = 0.0
            bytes = null
        }
    }
    // The pieces are parts of one file, and the playlist says how big each is.
    if (pieces.isNotEmpty() && pieces.all { it.bytes != null }) return LinkSize(pieces.sumOf { it.bytes!! }, isEstimate = true)

    val duration = pieces.sumOf { it.seconds }
    if (duration <= 0) return null
    // Not the first and last pieces, which are often black or shorter.
    val asked = (1..PIECES_ASKED).map { pieces[(pieces.size * it / (PIECES_ASKED + 1)).coerceAtMost(pieces.lastIndex)] }.distinct()
    val sizes = coroutineScope {
        asked.map { piece ->
            async {
                val size = try {
                    client.ask(piece.url, option.headers).totalBytes
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                size?.takeIf { it > 0 && piece.seconds > 0 }?.let { it to piece.seconds }
            }
        }.awaitAll().filterNotNull()
    }
    val bytesPerSecond = if (sizes.isNotEmpty()) sizes.sumOf { it.first } / sizes.sumOf { it.second } else (variant?.bitrate ?: 0) / 8.0
    return (bytesPerSecond * duration).toLong().takeIf { it >= MIN_VIDEO_BYTES }?.let { LinkSize(it, isEstimate = true) }
}

private class Playlist(val url: String, val text: String)

private class Answer(val totalBytes: Long?, val contentType: String, val playlist: Playlist?)

/** Reads the answer's headers and only its first bytes, unless it's a playlist. */
private suspend fun HttpClient.ask(url: String, headers: Map<String, String>): Answer =
    prepareGet(url) { videoHeaders(headers) }.execute { response ->
        val channel = response.bodyAsChannel()
        var kept = ByteArray(0)
        val buffer = ByteArray(16 * 1024)
        while (kept.size < MAX_PLAYLIST_BYTES) {
            val read = channel.readAvailable(buffer)
            if (read < 0) break
            kept += buffer.copyOf(read)
            if (kept.size >= 16 && !kept.isPlaylist()) break
        }
        Answer(
            totalBytes = response.totalBytes(),
            contentType = response.contentType()?.toString().orEmpty().substringBefore(';').lowercase(),
            // Its entries are relative to where a redirect led.
            playlist = if (kept.isPlaylist()) Playlist(response.call.request.url.toString(), kept.decodeToString()) else null,
        )
    }

private fun ByteArray.isPlaylist() = decodeToString(0, minOf(size, 16)).removePrefix("\uFEFF").startsWith("#EXTM3U")
