package dev.dogetime.domain

import kotlinx.serialization.Serializable

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    ERROR,
}

@Serializable
data class DownloadItem(
    val id: String,
    val title: String,
    val mediaType: MediaType? = null,
    val mediaId: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val magnet: String,
    val infoHash: String,
    val fileName: String? = null,
    val fileIndex: Int? = null,
    val quality: String = "Unknown",
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val progress: Float = 0f,
    val downloadRate: Long = 0L,
    val peers: Int = 0,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val videoFilePath: String? = null,
    val subtitleFilePath: String? = null,
    val subtitleLanguage: String? = null,
    val createdAt: Long = 0L,
    /** Set for a direct link instead of a torrent; [magnet] is then empty, and [infoHash] names its folder. */
    val directUrl: String? = null,
    /** Headers [directUrl] needs. */
    val headers: Map<String, String> = emptyMap(),
)
