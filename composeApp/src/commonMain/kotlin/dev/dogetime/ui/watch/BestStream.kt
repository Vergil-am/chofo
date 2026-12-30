package dev.dogetime.ui.watch

import dev.dogetime.core.parseSizeBytes
import dev.dogetime.data.LinkTest
import dev.dogetime.domain.PREFERRED_QUALITIES
import dev.dogetime.domain.LanguageMatch
import dev.dogetime.domain.StreamRating
import dev.dogetime.domain.SubtitleLanguage
import dev.dogetime.domain.TorrentOption
import dev.dogetime.domain.fitsScreen
import dev.dogetime.domain.languageMatch
import dev.dogetime.domain.extractInfoHash
import dev.dogetime.domain.videoHeight
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** What Play needs to pick a stream by itself. */
class AutoPlaySetup(
    val enabled: Flow<Boolean>,
    /** The height of the quality looked for first. */
    val preferredQuality: Flow<Int>,
    /** Videos bigger than the screen are left out. Null when unknown: none are. */
    val screenHeight: Int?,
    /** Times a direct link, or returns null when it doesn't work. */
    val testLink: suspend (TorrentOption) -> LinkTest?,
    /** How many direct links may be tested, as each downloads up to 2 MB. */
    val maxLinkTests: () -> Int = { 8 },
)

/** A stream and the provider whose list it's from. */
internal data class FoundStream(val option: TorrentOption, val addonId: String) {
    /** The same for a stream found twice. */
    val key: String get() = streamKey(option.directUrl, option.magnet, option.fileIndex, option.fileName)
}

internal fun streamKey(directUrl: String?, magnet: String, fileIndex: Int?, fileName: String?): String =
    directUrl ?: "${extractInfoHash(magnet).lowercase()}/${fileIndex ?: fileName}"

/** Every provider's streams so far. [finished] once they've all answered. */
internal data class StreamSearch(val streams: List<FoundStream> = emptyList(), val finished: Boolean = false)

/** Which video sizes to pick: none above the screen's, [preferred] first. */
internal class QualityWish(preferred: Int, private val screenHeight: Int?) {
    private val preferred = if (fitsScreen(preferred, screenHeight)) preferred else PREFERRED_QUALITIES.firstOrNull { fitsScreen(it, screenHeight) } ?: PREFERRED_QUALITIES.last()

    fun allows(height: Int?): Boolean = height == null || fitsScreen(height, screenHeight)

    fun isPreferred(height: Int?): Boolean = rank(height) == 0

    /** Lower is better: the preferred quality, then the ones below it, nearest first, then the ones above. */
    fun rank(height: Int?): Int {
        // Unknown is as likely good as bad: after 720p, before 480p.
        if (height == null) return if (preferred >= 720) step(720) * 2 - step(preferred) * 2 + 1 else 1
        val below = step(height) - step(preferred)
        return if (below >= 0) below * 2 else ABOVE - below
    }

    fun isAbovePreferred(height: Int?): Boolean = rank(height) >= ABOVE

    /** 0 for 4K, 1 for 1440p, 2 for 1080p… */
    private fun step(height: Int): Int = STEPS.indexOfFirst { height >= it }.takeIf { it >= 0 } ?: STEPS.size

    private companion object {
        const val ABOVE = 100
        val STEPS = listOf(2160, 1440, 1080, 720, 480, 360)
    }
}

/** A direct link that answered. */
internal data class TestedLink(val stream: FoundStream, val test: LinkTest) {
    /** What the playlist says goes before what the list says. */
    val height: Int? get() = test.height ?: stream.option.videoHeight

    /** Whether it keeps up with the video. When that can't be told it's given a chance. */
    fun keepsUp(runtimeMinutes: Int?, headroom: Double = 1.0): Boolean =
        test.neededBytesPerSecond(runtimeMinutes)?.let { test.bytesPerSecond >= it * headroom } ?: true
}

private const val COMFORTABLE = 1.5

/** Links tested at once. More would slow each other down, and the test with them. */
private const val TESTS_AT_ONCE = 2

/**
 * Tests the direct links of [search] as they come in, the best-looking first, and returns the ones that work:
 * by quality as [wish] has it, and the fastest first within one. Stops after [waitMs], or [settleMs]
 * after a link in the preferred quality turned out comfortably fast, or once [maxTests] are done.
 * With a [language] chosen, links in it are tested first and go first, and get a bit longer to turn up.
 */
internal suspend fun fastestDirectLinks(
    search: MutableStateFlow<StreamSearch>,
    wish: QualityWish,
    maxTests: Int,
    runtimeMinutes: () -> Int?,
    test: suspend (TorrentOption) -> LinkTest?,
    waitMs: Long,
    settleMs: Long,
    language: SubtitleLanguage? = null,
): List<TestedLink> {
    val tested = MutableStateFlow(emptyList<TestedLink>())
    val started = mutableSetOf<String>()
    val lock = Mutex() // guards [started]

    suspend fun testLinks() {
        while (true) {
            val seen = search.value
            val (next, isFull) = lock.withLock {
                val next = if (started.size >= maxTests) null else {
                    seen.streams.filter { it.key !in started && it.option.isAutoPlayableLink(wish) }
                        .minWithOrNull(compareBy({ it.option.languageMatch(language) }, { wish.rank(it.option.videoHeight) }))
                }
                if (next != null) started += next.key
                next to (started.size >= maxTests)
            }
            when {
                next != null -> test(next.option)?.let { result -> tested.update { it + TestedLink(next, result) } }
                isFull || seen.finished -> return
                else -> search.first { it != seen }
            }
        }
    }

    withTimeoutOrNull(waitMs) {
        coroutineScope {
            val testing = launch { repeat(TESTS_AT_ONCE) { launch { testLinks() } } }
            val goodEnough = launch {
                fun TestedLink.isGood() = wish.isPreferred(height) && keepsUp(runtimeMinutes(), COMFORTABLE)
                tested.first { links -> links.any { it.isGood() } }
                withTimeoutOrNull(settleMs) {
                    tested.first { links -> links.any { it.isGood() && it.stream.option.languageMatch(language) == LanguageMatch.Same } }
                }
                delay(settleMs)
                testing.cancel()
            }
            testing.join()
            goodEnough.cancel()
        }
    }
    return tested.value.filter { wish.allows(it.height) }
        .sortedWith(compareBy<TestedLink> { it.stream.option.languageMatch(language) }.thenBy { wish.rank(it.height) }.thenByDescending { it.test.bytesPerSecond })
}

private fun TorrentOption.isAutoPlayableLink(wish: QualityWish) = !isTorrent && wish.allows(videoHeight) && !isCinemaRecording

/** A torrent worth trying unasked, and how well it should play. */
internal data class RatedTorrent(val stream: FoundStream, val rating: StreamRating)

/**
 * The torrents worth trying unasked: without the ones that won't play here (nobody has them, too much for the
 * connection, the screen or [freeSpace]) or were filmed in a cinema. The smoothest first, then by quality as
 * [wish] has it, then by seeders; anything above the preferred quality comes last. With a [language] chosen,
 * the ones in it go before all that, unless their seeders can't keep up.
 */
internal fun List<FoundStream>.bestTorrents(
    wish: QualityWish,
    freeSpace: Long?,
    language: SubtitleLanguage? = null,
    rate: (TorrentOption) -> StreamRating?,
): List<RatedTorrent> =
    filter { (option) ->
        option.isTorrent && wish.allows(option.videoHeight) && !option.isCinemaRecording &&
            (freeSpace == null || (option.size?.let(::parseSizeBytes) ?: 0L) <= freeSpace)
    }
        .distinctBy { it.key }
        .map { RatedTorrent(it, rate(it.option) ?: StreamRating.MayBuffer) }
        .filter { it.rating != StreamRating.WontPlay && it.rating != StreamRating.TooHeavy }
        .sortedWith(
            compareBy<RatedTorrent> { language != null && it.rating == StreamRating.WillBuffer }
                .thenBy { it.stream.option.languageMatch(language) }
                .thenBy { wish.isAbovePreferred(it.stream.option.videoHeight) }
                .thenBy { it.rating }
                .thenBy { wish.rank(it.stream.option.videoHeight) }
                .thenByDescending { it.stream.option.seeders ?: -1 },
        )

private val YEAR = Regex("""\b(?:19|20)\d{2}\b""")
private val CINEMA = Regex("""(?i)\b(?:hd-?cam|cam-?rip|hd-?ts|ts-?rip|tele-?sync|tele-?cine|hd-?tc|pre-?dvd(?:rip)?)\b""")
private val CINEMA_SHORT = Regex("""\b(?:CAM|TS|TC)\b""")

/** Filmed in a cinema, by its name. "CAM" alone only counts after the year: it may be the film's title. */
internal val TorrentOption.isCinemaRecording: Boolean
    get() = CINEMA.containsMatchIn(release) || quality.contains("cam", ignoreCase = true) ||
        YEAR.find(release)?.let { CINEMA_SHORT.containsMatchIn(release.substring(it.range.last + 1)) } == true
