package dev.dogetime.core

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** The part of a local Mega address that tells it from a torrent's (see [streamKind]). */
internal const val MEGA_PATH = "mega"

private val MEGA_SITE = Regex("""^https?://(?:www\.)?mega(?:\.co)?\.(?:nz|io)/""", RegexOption.IGNORE_CASE)
private val MEGA_FILE = Regex("""^(?:(?:file|embed)/([\w-]{8})#|(?:embed)?/?#!([\w-]{8})!)([\w-]{43})(?![\w-])""")

/** Whether [url] is on Mega, whose files are encrypted: players can only read them through [playableUrl]. */
internal fun isMegaLink(url: String): Boolean = MEGA_SITE.containsMatchIn(url)

/** One file on Mega, and what decrypts it. */
internal class MegaLink(val id: String, val aesKey: ByteArray, val nonce: ByteArray) {
    companion object {
        /** Reads `/file/<id>#<key>`, `/embed/<id>#<key>` and the old `/#!<id>!<key>`. Null when it isn't one of those. */
        @OptIn(ExperimentalEncodingApi::class)
        fun parse(url: String): MegaLink? {
            val site = MEGA_SITE.find(url) ?: return null
            val match = MEGA_FILE.find(url.substring(site.range.last + 1)) ?: return null
            val (id, oldId, encodedKey) = match.destructured
            val key = try {
                Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(encodedKey)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (key.size != 32) return null
            // The AES key is folded together with the nonce and a checksum, which are its second half.
            return MegaLink(
                id = id.ifEmpty { oldId },
                aesKey = ByteArray(16) { (key[it].toInt() xor key[it + 16].toInt()).toByte() },
                nonce = key.copyOfRange(16, 24),
            )
        }
    }
}

/**
 * The address a player or a download can open for [url]: a local one for Mega links, [url] itself for all others.
 * It only works until the app is closed, so [url] is what's saved. Throws with a message for the user when a Mega
 * link doesn't work.
 */
expect suspend fun playableUrl(url: String): String
