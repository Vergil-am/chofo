package dev.dogetime.ui.player

import dev.dogetime.core.CapturedStream
import dev.dogetime.data.createHttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText

/**
 * Reads the qualities listed in [stream]'s HLS master playlist, with the stream's headers.
 * Each quality's [VideoQuality.key] is its variant playlist URL. Returns an empty list when the
 * playlist has a single quality or can't be read.
 */
internal suspend fun fetchHlsQualities(stream: CapturedStream): List<VideoQuality> {
    val client = createHttpClient()
    return try {
        val text = client.get(stream.url) {
            stream.headers.forEach { (name, value) -> header(name, value) }
        }.bodyAsText()
        parseHlsQualities(text, stream.url)
    } catch (e: Exception) {
        emptyList()
    } finally {
        client.close()
    }
}

/** One version of the video in a master playlist; the numbers (bitrate in bits per second) are 0 when it doesn't say. */
internal data class HlsVariant(val width: Int, val height: Int, val bitrate: Long, val url: String) {
    /** The quality it's sold as: a 1920x800 film is 1080p, with its black bars cut off. */
    val qualityHeight: Int get() = maxOf(height, width * 9 / 16)
}

/** The `#EXT-X-STREAM-INF` entries of a master playlist, as listed. Empty for a playlist of segments. */
internal fun parseHlsVariants(playlist: String, playlistUrl: String): List<HlsVariant> {
    val lines = playlist.lines().map { it.trim() }
    val variants = mutableListOf<HlsVariant>()
    for ((index, line) in lines.withIndex()) {
        if (!line.startsWith("#EXT-X-STREAM-INF:")) continue
        val uri = lines.drop(index + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
        val attributes = line.substringAfter(':')
        val resolution = RESOLUTION.find(attributes)?.groupValues
        val width = resolution?.get(1)?.toIntOrNull() ?: 0
        val height = resolution?.get(2)?.toIntOrNull() ?: 0
        val bitrate = BANDWIDTH.find(attributes)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        variants += HlsVariant(width = width, height = height, bitrate = bitrate, url = resolveUrl(playlistUrl, uri))
    }
    return variants
}

/** The one to save for a stream labelled [height]: the best that isn't bigger than it, else the best. */
internal fun List<HlsVariant>.bestFor(height: Int?): HlsVariant? {
    val best = compareBy<HlsVariant>({ it.qualityHeight }, { it.bitrate })
    return filter { height != null && it.qualityHeight in 1..height }.maxWithOrNull(best) ?: maxWithOrNull(best)
}

/** A master playlist's qualities: one entry per height, best bitrate first. */
internal fun parseHlsQualities(playlist: String, playlistUrl: String): List<VideoQuality> =
    parseHlsVariants(playlist, playlistUrl).map { VideoQuality(it.height, it.bitrate, key = it.url) }.bestPerHeight()

/** One quality per height (the best bitrate), best first; empty when there is no choice to make. */
internal fun List<VideoQuality>.bestPerHeight(): List<VideoQuality> =
    groupBy { it.height }
        .map { (_, sameHeight) -> sameHeight.maxBy { it.bitrate } }
        .sortedWith(compareByDescending<VideoQuality> { it.height }.thenByDescending { it.bitrate })
        .takeIf { it.size > 1 }
        .orEmpty()

private val RESOLUTION = Regex("""(?:^|,)RESOLUTION=(\d+)x(\d+)""")
private val BANDWIDTH = Regex("""(?:^|,)BANDWIDTH=(\d+)""")

/** Resolves a playlist entry against the playlist's own URL, as browsers resolve links. */
internal fun resolveUrl(base: String, reference: String): String {
    if (reference.startsWith("http://") || reference.startsWith("https://")) return reference
    val scheme = base.substringBefore("://")
    if (reference.startsWith("//")) return "$scheme:$reference"
    val origin = scheme + "://" + base.substringAfter("://").substringBefore('/')
    if (reference.startsWith("/")) return origin + reference
    val directory = base.substringBefore('?').substringBefore('#').substringBeforeLast('/')
    return "$directory/$reference"
}
