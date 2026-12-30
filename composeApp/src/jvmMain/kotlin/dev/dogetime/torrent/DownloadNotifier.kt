package dev.dogetime.torrent

/** The number of peers of a download that isn't a torrent. */
internal const val NO_PEERS = -1

internal expect object DownloadNotifier {
    fun notifyProgress(
        id: String,
        title: String,
        progress: Float,
        downloadRate: Long,
        peers: Int,
    )

    fun notifyCompleted(id: String, title: String)

    fun notifyFailed(id: String, title: String, error: String?)

    fun cancel(id: String)
}
