package dev.dogetime.core

import dev.dogetime.data.createHttpClient

/** Serves every Mega link opened while the app runs. */
internal object Mega {
    private var current: MegaStreamServer? = null

    var server: MegaStreamServer
        @Synchronized get() = current ?: MegaStreamServer(createHttpClient()).also { current = it }
        @Synchronized set(value) {
            current = value
        }
}

actual suspend fun playableUrl(url: String): String = if (isMegaLink(url)) Mega.server.addressOf(url) else url
