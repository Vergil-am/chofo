package dev.dogetime.core

import dev.dogetime.torrent.torrentDataDir

actual fun streamingSpaceBytes(): Long? = runCatching {
    // The folder may not exist yet; its volume is the same as its parent's.
    generateSequence(torrentDataDir()) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace
}.getOrNull()?.takeIf { it > 0 }
