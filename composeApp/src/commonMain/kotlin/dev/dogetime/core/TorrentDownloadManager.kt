package dev.dogetime.core

import dev.dogetime.data.DownloadRepository
import dev.dogetime.data.SubtitleDownloader
import dev.dogetime.domain.DownloadItem
import dev.dogetime.domain.Subtitle
import io.ktor.client.HttpClient

/** Downloads torrents, and direct links where there is an [HttpClient] for them. */
expect class TorrentDownloadManager(
    repository: DownloadRepository,
    subtitleDownloader: SubtitleDownloader,
    httpClient: HttpClient? = null,
) {
    val isSupported: Boolean

    /** Free space, in bytes, where downloads are saved, or null if unknown. */
    fun freeSpaceBytes(): Long?
    val repository: DownloadRepository

    fun startDownload(
        item: DownloadItem,
        selectedSubtitle: Subtitle? = null,
    )

    fun pauseDownload(id: String)
    fun resumeDownload(id: String)
    fun cancelDownload(id: String, deleteFiles: Boolean = true)

    /**
     * Returns [item] with its video and subtitle paths checked against the disk, finding the
     * files again if they moved. Does file I/O, so it suspends and runs off the main thread.
     */
    suspend fun resolveOfflinePlayback(item: DownloadItem): DownloadItem
}
