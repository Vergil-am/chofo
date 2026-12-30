package dev.dogetime.domain

/** The qualities the user can prefer, by height, best first. */
val PREFERRED_QUALITIES = listOf(2160, 1080, 720, 480)

const val DEFAULT_PREFERRED_QUALITY = 1080

fun qualityName(height: Int): String = if (height >= 2160) "4K" else "${height}p"

/**
 * Whether a video of [height] is no more than a screen of [screenHeight] can show. A screen slightly
 * short of it still counts: some lose a few rows to a notch or an odd panel.
 */
fun fitsScreen(height: Int, screenHeight: Int?): Boolean = screenHeight == null || height <= screenHeight * 1.1

/** The [PREFERRED_QUALITIES] a screen of [screenHeight] can show; never empty. */
fun qualitiesFor(screenHeight: Int?): List<Int> =
    PREFERRED_QUALITIES.filter { fitsScreen(it, screenHeight) }.ifEmpty { listOf(PREFERRED_QUALITIES.last()) }

/** The height in a quality label ("1080p", "4k HDR"), or null when it names none. */
internal fun qualityHeight(quality: String): Int? {
    val label = quality.trim().substringBefore(' ').lowercase()
    if (label == "4k") return 2160
    return Regex("""^(\d{3,4})p?$""").find(label)?.groupValues?.get(1)?.toIntOrNull()
}

internal val TorrentOption.videoHeight: Int? get() = qualityHeight(quality)
