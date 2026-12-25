package dev.dogetime.domain

import dev.dogetime.core.parseSizeBytes

/** How well a torrent should play while it downloads, as far as can be told without connecting to it. */
enum class StreamRating { Smooth, MayBuffer, TooHeavy }

/** How fast torrents can be expected to run on this device's connection. */
data class ConnectionSpeed(
    val bytesPerSecond: Long,
    /** False while it only comes from a torrent or two: the connection may well be faster than they were. */
    val isCertain: Boolean,
)

/** Bitrates vary around the average, so smooth playback needs this much more than it. */
private const val HEADROOM = 1.5

/** What one seeder is taken to upload: about 1.5 Mbit/s. A guess, as nothing says it beforehand. */
private const val BYTES_PER_SECOND_PER_SEEDER = 190_000L

/**
 * Rates [option] by the speed its video needs (size over running time), against [connection] and
 * its seeders. Null when that can't be told: a direct link, or the size, the running time, the
 * connection's speed or (when they decide it) the seeders are unknown.
 */
fun rateStream(option: TorrentOption, target: WatchTarget, runtimeMinutes: Int?, connection: ConnectionSpeed?): StreamRating? {
    if (!option.isTorrent || connection == null || runtimeMinutes == null || runtimeMinutes <= 0) return null
    if (!option.sizeIsOfOneVideo(target)) return null
    val size = option.size?.let(::parseSizeBytes)?.takeIf { it > 0 } ?: return null
    val average = size / (runtimeMinutes * 60.0)
    val comfortable = average * HEADROOM
    if (connection.bytesPerSecond < average && connection.isCertain) return StreamRating.TooHeavy
    if (connection.bytesPerSecond < comfortable) return StreamRating.MayBuffer
    val seeders = option.seeders ?: return null
    return if (seeders * BYTES_PER_SECOND_PER_SEEDER >= comfortable) StreamRating.Smooth else StreamRating.MayBuffer
}

/**
 * Whether the size is the video's own. An add-on that names the file gives that file's size;
 * others (anime torrent searches) give the whole torrent's, which for an episode may be a pack's,
 * unless the release's name is for that one episode.
 */
private fun TorrentOption.sizeIsOfOneVideo(target: WatchTarget): Boolean =
    fileName != null || fileIndex != null || target !is WatchTarget.Episode || isNamedForEpisode(release, target.episode)

/** "Show - 05 (1080p)" or "Show S01E05" for episode 5, but not "Show 01-12", "Show - 05 ~ 08" or a batch. */
internal fun isNamedForEpisode(release: String, episode: Int): Boolean {
    if (Regex("""(?i)\b(batch|complete)\b""").containsMatchIn(release)) return false
    return Regex("""(?i)(?:\bs\d{1,2}[ ._-]?e|\be|\bep[ ._-]?|\bepisode[ ._-]?|\s-\s)0*$episode(?:v\d)?(?![0-9a-z]|\.\d|\s*[-~]\s*e?\d)""")
        .containsMatchIn(release)
}

/** The ones likely to play smoothly first and the too heavy ones last; within those, most seeders first (no count last). */
internal fun List<TorrentOption>.bestFirst(rate: (TorrentOption) -> StreamRating?): List<TorrentOption> =
    map { it to rate(it) }
        .sortedWith(compareBy<Pair<TorrentOption, StreamRating?>> { it.second.order }.thenByDescending { it.first.seeders ?: -1 })
        .map { it.first }

/** Unrated ones go with [StreamRating.MayBuffer]: neither known to be good nor bad. */
private val StreamRating?.order: Int
    get() = when (this) {
        StreamRating.Smooth -> 0
        StreamRating.MayBuffer, null -> 1
        StreamRating.TooHeavy -> 2
    }
