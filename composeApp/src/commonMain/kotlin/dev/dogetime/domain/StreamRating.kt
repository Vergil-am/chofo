package dev.dogetime.domain

import dev.dogetime.core.parseSizeBytes

/** How well a torrent should play while it downloads, as far as can be told without connecting to it. Best first. */
enum class StreamRating {
    Smooth,
    MayBuffer,

    /** Its seeders likely can't keep up with the video. */
    WillBuffer,

    /** The connection can't keep up with the video. */
    TooHeavy,

    /** Nobody is listed as having all of it. (That can be out of date, so it can still be tried.) */
    WontPlay,
}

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
 * Rates [option]: without seeders it won't play, and otherwise by the speed its video needs (size
 * over running time), against [connection] and its seeders. Null when that can't be told: a direct
 * link, or the size, the running time or (when they decide it) the connection's speed or the
 * seeders are unknown.
 */
fun rateStream(option: TorrentOption, target: WatchTarget, runtimeMinutes: Int?, connection: ConnectionSpeed?): StreamRating? {
    if (!option.isTorrent) return null
    if (option.seeders == 0) return StreamRating.WontPlay
    if (runtimeMinutes == null || runtimeMinutes <= 0 || !option.sizeIsOfOneVideo(target)) return null
    val size = option.size?.let(::parseSizeBytes)?.takeIf { it > 0 } ?: return null
    val average = size / (runtimeMinutes * 60.0)
    val comfortable = average * HEADROOM
    val fromSeeders = option.seeders?.let { it * BYTES_PER_SECOND_PER_SEEDER }
    return when {
        connection != null && connection.isCertain && connection.bytesPerSecond < average -> StreamRating.TooHeavy
        fromSeeders != null && fromSeeders < average -> StreamRating.WillBuffer
        connection == null -> null
        connection.bytesPerSecond < comfortable -> StreamRating.MayBuffer
        fromSeeders == null -> null
        fromSeeders < comfortable -> StreamRating.MayBuffer
        else -> StreamRating.Smooth
    }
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

/**
 * Best rating first; within one, most seeders first (no count last). Unrated ones go with [StreamRating.MayBuffer].
 * With a [language] chosen, the streams in it go before the rest, then the ones that don't say; but what
 * won't play stays at the end.
 */
internal fun List<TorrentOption>.bestFirst(language: SubtitleLanguage? = null, rate: (TorrentOption) -> StreamRating?): List<TorrentOption> =
    map { it to (rate(it) ?: StreamRating.MayBuffer) }
        .sortedWith(
            compareBy<Pair<TorrentOption, StreamRating>> { it.second >= StreamRating.TooHeavy }
                .thenBy { it.first.languageMatch(language) }
                .thenBy { it.second }
                .thenByDescending { it.first.seeders ?: -1 },
        )
        .map { it.first }
