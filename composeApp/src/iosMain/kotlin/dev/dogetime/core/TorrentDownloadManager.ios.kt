package dev.dogetime.core

import dev.dogetime.data.DownloadRepository
import dev.dogetime.data.SubtitleDownloader
import dev.dogetime.domain.DownloadItem
import dev.dogetime.domain.Subtitle
import io.ktor.client.HttpClient

actual class TorrentDownloadManager actual constructor(
    actual val repository: DownloadRepository,
    val subtitleDownloader: SubtitleDownloader,
    httpClient: HttpClient?,
) {
    actual val isSupported: Boolean = false

    actual fun freeSpaceBytes(): Long? = null

    actual fun startDownload(item: DownloadItem, selectedSubtitle: Subtitle?) = Unit
    actual fun pauseDownload(id: String) = Unit
    actual fun resumeDownload(id: String) = Unit
    actual fun cancelDownload(id: String, deleteFiles: Boolean) = Unit
    actual suspend fun resolveOfflinePlayback(item: DownloadItem): DownloadItem = item
}
