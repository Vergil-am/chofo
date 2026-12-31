package dev.dogetime.core

actual suspend fun playableUrl(url: String): String =
    if (isMegaLink(url)) throw IllegalStateException("Mega links can't be played here.") else url
