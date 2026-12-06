package com.vidfetch.app.domain

import java.util.Locale

internal val videoFileExtensions = setOf("mp4", "mkv", "webm", "mov", "m4v", "avi", "ts", "3gp", "3g2", "mpeg", "mpg", "m2ts", "mts", "wmv", "flv", "ogv", "asf")
internal val audioFileExtensions = setOf("m4a", "mp3", "aac", "flac", "wav", "ogg", "oga", "opus")
internal val mediaFileExtensions = videoFileExtensions + audioFileExtensions

fun formatDuration(seconds: Long?): String = seconds?.let { s -> if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60) } ?: "Duration unknown"
fun formatBytes(bytes: Long?): String = bytes?.takeIf { it > 0 }?.let { b -> if (b < 1024 * 1024) "${b / 1024} KB" else String.format(Locale.US, "%.1f MB", b / 1024.0 / 1024.0) } ?: "Size unknown"
internal data class TransferReading(val percent: Int?, val bytesPerSecond: Double?, val secondsRemaining: Long?) {
    fun details(): String = listOfNotNull(
        bytesPerSecond?.let { speed ->
            when {
                speed >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB/s", speed / (1024 * 1024))
                speed >= 1024 -> String.format(Locale.US, "%.0f KB/s", speed / 1024)
                else -> String.format(Locale.US, "%.0f B/s", speed)
            }
        },
        secondsRemaining?.let { "${formatDuration(it)} left" },
    ).joinToString(" · ")
}

internal fun parseTransferReading(value: String): TransferReading {
    val fields = value.split('|', limit = 3)
    val percent = fields[0].trim().removeSuffix("%").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
    val speed = fields.getOrNull(1)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
    val eta = fields.getOrNull(2)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.toLong()
    return TransferReading(percent?.toInt()?.coerceIn(0, 99), speed, eta)
}
fun qualityLabel(height: Int?) = when (height) { null -> "Best available"; 720 -> "720p · HD"; 1080 -> "1080p · Full HD"; 1440 -> "1440p · QHD"; 2160 -> "2160p · 4K"; 4320 -> "4320p · 8K"; else -> "${height}p" }
fun qualities(formats: List<VideoFormat>): List<VideoQuality> = buildList {
    if (formats.any { it.hasVideo }) {
        add(VideoQuality(null, "Best available", null))
        addAll(formats.filter { it.hasVideo && (it.height ?: 0) > 0 }.groupBy { it.height!! }.map { (height, same) ->
            VideoQuality(height, qualityLabel(height), same.mapNotNull { it.filesize ?: it.approximateFilesize }.maxOrNull())
        }.sortedByDescending { it.height })
    }
    if (formats.any { it.hasAudio }) add(VideoQuality(null, "Audio only · M4A", null, audioOnly = true))
}
fun selectorFor(height: Int?, url: String = "", audioOnly: Boolean = false, exactHeight: Boolean = false): String {
    // '?' keeps direct media with unspecified audio metadata eligible for extraction.
    // Explicitly silent streams remain excluded; ffprobe validates the final output.
    if (audioOnly) return "bestaudio/best[acodec!=?none]"
    if (siteForUrl(url) == "youtube.com") {
        val exact = height?.let { "[height=$it]" }.orEmpty()
        val preferred = listOf("bestvideo*$exact+bestaudio[ext=m4a]", "bestvideo*$exact+bestaudio", "best$exact")
        if (exactHeight && height != null) return (preferred + "bestvideo$exact").joinToString("/")
        return (if (height == null) preferred else preferred + listOf(
            "bestvideo*[height<=$height]+bestaudio[ext=m4a]", "bestvideo*[height<=$height]+bestaudio", "best[height<=$height]",
        )).joinToString("/")
    }
    if (siteForUrl(url) == "pornhub.com") {
        val exact = height?.let { "[height=$it]" }.orEmpty()
        val direct = listOf("https", "http").map { "best$exact[protocol=$it][ext=mp4]" }
        val choices = direct + "best$exact[ext=mp4]"
        return (if (height == null) choices + "best" else choices + listOf(
            "best[height<=$height][protocol=https][ext=mp4]",
            "best[height<=$height][protocol=http][ext=mp4]",
            "best[height<=$height]",
        )).joinToString("/")
    }
    return if (height == null) "bestvideo*+bestaudio/best" else listOf(
        "bestvideo*[height=$height]+bestaudio",
        "best[height=$height]",
        "bestvideo*[height<=$height]+bestaudio",
        "best[height<=$height]",
    ).joinToString("/")
}
fun safeFilename(title: String, extension: String = "mp4"): String = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(140).ifBlank { "VidFetch video" } + "." + extension
