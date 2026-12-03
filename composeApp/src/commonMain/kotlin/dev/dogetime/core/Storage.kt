package dev.dogetime.core

/**
 * Free space, in bytes, where a streaming torrent is written while it plays, or null if unknown.
 * A TV box has little of it (8 GB in all on some), and a stream bigger than this fails part way.
 */
expect fun streamingSpaceBytes(): Long?

/** The bytes in a size as add-ons write it ("2.01 GB", "700MB", "1.4 GiB"), or null if it isn't one. */
fun parseSizeBytes(size: String): Long? {
    val match = SizePattern.find(size) ?: return null
    val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val power = "KMGT".indexOf(match.groupValues[2].uppercase()) + 1
    var bytes = number
    repeat(power) { bytes *= 1024 }
    return bytes.toLong()
}

private val SizePattern = Regex("""(\d+(?:[.,]\d+)?)\s*([KMGT])i?B\b""", RegexOption.IGNORE_CASE)
