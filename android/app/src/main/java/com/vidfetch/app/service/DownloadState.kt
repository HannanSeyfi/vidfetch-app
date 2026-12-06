package com.vidfetch.app.service

import android.content.Context
import android.util.AtomicFile
import com.vidfetch.app.data.storage.DownloadedMediaRepository
import com.vidfetch.app.domain.DownloadStatus
import com.vidfetch.app.domain.DownloadStatus.*
import com.vidfetch.app.domain.TransferReading
import com.vidfetch.app.domain.downloadSourceKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class DownloadItem(
    val id: String,
    val title: String,
    val quality: String,
    val status: DownloadStatus = QUEUED,
    val percent: Int? = null,
    val message: String? = null,
    val url: String = "",
    val height: Int? = null,
    val audioOnly: Boolean = false,
    val group: String = id,
    val restart: Boolean = false,
    val resume: Boolean = false,
    val exactHeight: Boolean = false,
    val bytesPerSecond: Double? = null,
    val secondsRemaining: Long? = null,
) {
    val active get() = status in setOf(QUEUED, DOWNLOADING, PAUSING, CANCELLING, MERGING, SAVING)
    val unfinished get() = active || status == PAUSED || status == RESTART_REQUIRED
    val canPause get() = status == QUEUED || status == DOWNLOADING
    val canCancel get() = unfinished && status != CANCELLING
    internal val sourceKey get() = downloadSourceKey(url)
    internal fun transferDetails() = TransferReading(percent, bytesPerSecond, secondsRemaining).details()
}

private data class DownloadKey(val source: String, val height: Int?, val audioOnly: Boolean, val exact: Boolean)

internal fun newDownloads(existing: List<DownloadItem>, requested: List<DownloadItem>): List<DownloadItem> {
    fun DownloadItem.key() = DownloadKey(sourceKey, height, audioOnly, exactHeight)
    val pending = existing.filter { it.unfinished }.mapTo(HashSet()) { it.key() }
    return requested.filter { pending.add(it.key()) }
}

data class DownloadFailure(val id: String, val title: String, val message: String)

data class DownloadProgress(
    val downloads: List<DownloadItem> = emptyList(),
    val message: String? = null,
    val completion: Long = 0,
    val failure: DownloadFailure? = null,
) {
    val active get() = downloads.any { it.active }
}

open class DownloadTracker {
    private val mutable = MutableStateFlow(DownloadProgress())
    val progress = mutable.asStateFlow()

    fun queued(id: String, title: String, quality: String) = enqueue(listOf(DownloadItem(id, title, quality)))

    fun enqueue(items: List<DownloadItem>) = mutable.update { state ->
        val existing = state.downloads.mapTo(HashSet()) { it.id }
        state.copy(downloads = state.downloads.filter { it.unfinished } +
            state.downloads.filterNot { it.unfinished }.takeLast(20) +
            items.filter { existing.add(it.id) })
    }

    fun item(id: String) = progress.value.downloads.firstOrNull { it.id == id }

    fun removeQueued(ids: Set<String>) = mutable.update { state ->
        state.copy(downloads = state.downloads.filterNot { it.id in ids && it.status == QUEUED })
    }

    private fun change(id: String, transform: (DownloadItem) -> DownloadItem) = mutable.update { state ->
        state.copy(downloads = state.downloads.map { if (it.id == id && it.unfinished) transform(it) else it })
    }

    fun status(id: String, status: DownloadStatus, message: String? = null) =
        change(id) { it.copy(status = status, message = message, bytesPerSecond = null, secondsRemaining = null) }

    fun advanced(id: String, percent: Int) = advanced(id, TransferReading(percent.coerceIn(0, 99), null, null))

    internal fun advanced(id: String, reading: TransferReading) = change(id) {
        if (it.status == DOWNLOADING) it.copy(percent = reading.percent ?: it.percent,
            bytesPerSecond = reading.bytesPerSecond, secondsRemaining = reading.secondsRemaining) else it
    }

    fun requeue(id: String, restart: Boolean) = mutable.update { state ->
        val item = state.downloads.firstOrNull { it.id == id } ?: return@update state
        if (item.status != PAUSED && item.status != RESTART_REQUIRED) return@update state
        if (item.status == RESTART_REQUIRED && !restart) return@update state
        state.copy(downloads = state.downloads.filterNot { it.id == id } +
            item.copy(status = QUEUED, message = null, restart = restart || item.restart, resume = !restart,
                percent = if (restart) null else item.percent))
    }

    fun restarted(id: String) = change(id) { it.copy(restart = false) }

    fun cancelled(id: String) = status(id, CANCELLED)
    fun failed(id: String, message: String) = mutable.update { state ->
        val item = state.downloads.firstOrNull { it.id == id && it.unfinished } ?: return@update state
        state.copy(downloads = state.downloads.map {
            if (it.id == id) it.copy(status = FAILED, message = message, bytesPerSecond = null, secondsRemaining = null) else it
        }, failure = DownloadFailure(id, item.title, message))
    }

    fun dismissFailure(id: String) = mutable.update { if (it.failure?.id == id) it.copy(failure = null) else it }

    fun finished(id: String, message: String) = mutable.update { state ->
        if (state.downloads.none { it.id == id && it.unfinished }) return@update state
        state.copy(
            downloads = state.downloads.map {
                if (it.id == id) it.copy(status = COMPLETED, percent = 100, message = message) else it
            },
            message = message,
            completion = state.completion + 1,
        )
    }
}

/** The service serializes queue commands on the main thread. Only unfinished jobs need disk history. */
object DownloadState : DownloadTracker() {
    private lateinit var file: AtomicFile

    fun initialize(context: Context) {
        file = AtomicFile(File(context.noBackupFilesDir, "downloads.json"))
        val saved = try {
            JSONArray(file.readFully().toString(Charsets.UTF_8))
        } catch (_: java.io.FileNotFoundException) {
            return
        } catch (error: Exception) {
            android.util.Log.w("VidFetch", "Could not restore download queue", error)
            return
        }
        val media = DownloadedMediaRepository(context)
        val restored = (0 until saved.length()).mapNotNull { index ->
            runCatching {
                val entry = saved.getJSONObject(index)
                val id = UUID.fromString(entry.getString("id")).toString()
                val previous = valueOf(entry.getString("status"))
                val recovered = if (previous == SAVING || previous == CANCELLING) {
                    runCatching {
                        val directory = media.jobDirectory(id)
                        media.recoverPublication(directory).also { committed ->
                            if (committed || previous == CANCELLING) directory.deleteRecursively()
                        }
                    }.getOrNull()
                } else null
                DownloadItem(
                    id, entry.getString("title"), entry.getString("quality"),
                    status = when {
                        recovered == true -> COMPLETED
                        previous == CANCELLING && recovered == false -> CANCELLED
                        previous == RESTART_REQUIRED -> RESTART_REQUIRED
                        else -> PAUSED
                    },
                    percent = if (recovered == true) 100 else entry.optInt("percent", -1).takeIf { it >= 0 },
                    message = when {
                        recovered == true -> "Saved to Downloads/VidFetch"
                        previous == SAVING || previous == DOWNLOADING || previous == MERGING ->
                            "Interrupted. Resume to recover this download."
                        previous == RESTART_REQUIRED -> "This source needs a fresh download."
                        else -> null
                    },
                    url = entry.getString("url"),
                    height = entry.optInt("height").takeIf { it > 0 },
                    audioOnly = entry.optBoolean("audio"),
                    group = entry.optString("group", id),
                    restart = entry.optBoolean("restart"),
                    exactHeight = entry.optBoolean("exactHeight"),
                )
            }.getOrNull()
        }
        enqueue(restored)
        if (restored.any { !it.unfinished }) runCatching { persist() }
    }

    fun persist() {
        val array = JSONArray()
        progress.value.downloads.filter { it.unfinished }.forEach { item ->
            array.put(JSONObject().put("id", item.id).put("title", item.title).put("quality", item.quality)
                .put("status", item.status.name).put("percent", item.percent).put("url", item.url)
                .put("height", item.height).put("audio", item.audioOnly).put("group", item.group)
                .put("restart", item.restart).put("exactHeight", item.exactHeight))
        }
        val stream = file.startWrite()
        try {
            stream.write(array.toString().toByteArray())
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }
}

/** Take one eligible item per submission before returning to a long playlist. */
internal class DownloadScheduler {
    private val turns = LinkedHashSet<String>()

    fun next(items: List<DownloadItem>): DownloadItem? {
        val waiting = items.filter { it.status == QUEUED }
        turns.retainAll(items.filter { it.unfinished }.mapTo(HashSet()) { it.group })
        val item = waiting.firstOrNull { it.group !in turns }
            ?: turns.firstNotNullOfOrNull { group -> waiting.firstOrNull { it.group == group } }
            ?: return null
        turns.remove(item.group)
        turns.add(item.group)
        return item
    }
}
