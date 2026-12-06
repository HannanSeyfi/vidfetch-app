package com.vidfetch.app.domain

data class VideoInfo(val id: String?, val title: String, val uploader: String?, val webpageUrl: String, val thumbnailUrl: String?, val durationSeconds: Long?, val formats: List<VideoFormat>)
data class VideoFormat(val formatId: String, val height: Int?, val width: Int?, val fps: Double?, val extension: String?, val videoCodec: String?, val audioCodec: String?, val filesize: Long?, val approximateFilesize: Long?, val bitrate: Double?, val hasVideo: Boolean, val hasAudio: Boolean)
data class VideoQuality(val height: Int?, val label: String, val estimatedBytes: Long?, val audioOnly: Boolean = false)
data class PlaylistEntry(val index: Int, val title: String, val url: String?, val thumbnailUrl: String? = null)
data class PlaylistInfo(val title: String, val entries: List<PlaylistEntry>, val incomplete: Boolean = false)
data class PlaylistDownload(val title: String, val url: String, val quality: VideoQuality, val exactHeight: Boolean)

internal fun PlaylistInfo.downloads(
    selected: Set<Int>, overrides: Map<Int, VideoQuality>, default: VideoQuality,
): List<PlaylistDownload> = entries.mapNotNull { entry ->
    val url = entry.url ?: return@mapNotNull null
    if (entry.index !in selected) return@mapNotNull null
    val override = overrides[entry.index]
    PlaylistDownload(entry.title, url, override ?: default, override?.height != null)
}
enum class DownloadStatus { QUEUED, DOWNLOADING, MERGING, SAVING, PAUSING, PAUSED, CANCELLING, RESTART_REQUIRED, COMPLETED, FAILED, CANCELLED, WAITING_FOR_WIFI }
data class DownloadRecord(val id: String, val sourceUrl: String, val title: String, val thumbnailUrl: String?, val selectedHeight: Int?, val outputUri: String? = null, val filename: String? = null, val status: DownloadStatus = DownloadStatus.QUEUED, val progress: Int? = null, val errorMessage: String? = null, val createdAt: Long = System.currentTimeMillis())
