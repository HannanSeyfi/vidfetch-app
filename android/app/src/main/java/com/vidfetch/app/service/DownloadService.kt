package com.vidfetch.app.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.vidfetch.app.data.extractor.RestartRequired
import com.vidfetch.app.data.extractor.PlaylistResolutionUnavailable
import com.vidfetch.app.data.extractor.YtDlpRepositoryImpl
import com.vidfetch.app.data.storage.DownloadedMediaRepository
import com.vidfetch.app.domain.DownloadStatus.*
import com.vidfetch.app.friendlyError
import com.vidfetch.app.notification.DownloadNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val workers = mutableMapOf<String, Job>()
    private val scheduler = DownloadScheduler()
    private lateinit var notifier: DownloadNotifier
    private lateinit var media: DownloadedMediaRepository
    private var startId = 0
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        notifier = DownloadNotifier(this)
        media = DownloadedMediaRepository(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        this.startId = startId
        val action = intent?.action
        if (action in listOf(ENQUEUE, RESUME, RESTART)) {
            startForeground(DownloadNotifier.ID, notifier.summary())
            foreground = true
        }
        val item = intent?.getStringExtra(EXTRA_ID)?.let(DownloadState::item)
        if (item != null) when (action) {
            PAUSE -> if (item.canPause) {
                val worker = workers[item.id]
                transition(item.id, if (worker == null) PAUSED else PAUSING)
                worker?.cancel()
            }
            CANCEL -> if (item.canCancel) {
                transition(item.id, CANCELLING)
                workers[item.id]?.cancel()
            }
            RESUME, RESTART -> {
                DownloadState.requeue(item.id, action == RESTART)
                persist()
            }
        }
        pump()
        return START_NOT_STICKY
    }

    private fun transition(id: String, status: com.vidfetch.app.domain.DownloadStatus, message: String? = null) {
        DownloadState.status(id, status, message)
        persist()
        notify(id)
    }

    private fun persist() {
        try {
            DownloadState.persist()
        } catch (error: Exception) {
            Log.w("VidFetch", "Could not save download queue", error)
        }
    }

    private fun notify(id: String) {
        val item = DownloadState.item(id) ?: return
        when (item.status) {
            COMPLETED, FAILED, CANCELLED, PAUSED, RESTART_REQUIRED -> notifier.cancel(id)
            else -> notifier.task(item)
        }
    }

    private fun pump() {
        for (item in DownloadState.progress.value.downloads) {
            if (item.status == CANCELLING && item.id !in workers) {
                launch(item.id) { discard(item.id) }
            }
        }
        while (workers.size < 2) {
            val item = scheduler.next(DownloadState.progress.value.downloads) ?: break
            transition(item.id, DOWNLOADING)
            launch(item.id) { transfer(item) }
        }
        if (workers.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            stopSelfResult(startId)
        } else if (foreground) {
            notifier.refreshSummary()
        }
    }

    private fun launch(id: String, block: suspend () -> Unit) {
        val work = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                // Yield to queued commands before releasing the slot and choosing the next download.
                scope.launch {
                    workers.remove(id)
                    if (DownloadState.item(id)?.status == PAUSING) transition(id, PAUSED)
                    pump()
                }
            }
        }
        workers[id] = work
        work.start()
    }

    private suspend fun discard(id: String) {
        try {
            val committed = withContext(Dispatchers.IO) {
                val dir = media.jobDirectory(id)
                media.recoverPublication(dir).also { dir.deleteRecursively() }
            }
            if (committed) {
                DownloadState.finished(id, "Saved to Downloads/VidFetch")
                persist()
                notify(id)
            } else transition(id, CANCELLED)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            DownloadState.failed(id, friendlyError(error))
            persist()
            notify(id)
        }
    }

    private suspend fun transfer(item: DownloadItem) {
        val id = item.id
        val work = currentCoroutineContext()[Job]
        var directory: File? = null
        var committed = false
        var lastPercent = item.percent
        var lastReadingAt: Long? = null
        try {
            val dir = withContext(Dispatchers.IO) { media.jobDirectory(id, create = true) }
            directory = dir
            if (withContext(Dispatchers.IO) { media.recoverPublication(dir) }) {
                committed = true
                DownloadState.finished(id, "Saved to Downloads/VidFetch")
                return
            }
            if (item.restart) {
                withContext(Dispatchers.IO) { dir.listFiles().orEmpty().forEach { it.deleteRecursively() } }
                DownloadState.restarted(id)
                persist()
            }
            val extractor = YtDlpRepositoryImpl(applicationContext)
            val output = File(dir, "%(title).180B.%(ext)s").absolutePath
            val result = extractor.downloadManaged(item.url, item.height, output, item.audioOnly,
                resume = item.resume && !item.restart, hadProgress = item.percent != null && !item.restart,
                preparing = {
                    scope.launch {
                        if (workers[id] === work && DownloadState.item(id)?.status == DOWNLOADING) transition(id, MERGING)
                    }
                },
                exactHeight = item.exactHeight,
                onReading = { reading ->
                    val now = SystemClock.elapsedRealtime()
                    if (lastReadingAt?.let { now - it < 750L } != true) {
                        lastReadingAt = now
                        scope.launch {
                            if (workers[id] === work && DownloadState.item(id)?.status == DOWNLOADING) {
                                DownloadState.advanced(id, reading)
                                notify(id)
                                reading.percent?.let { percent ->
                                    if (lastPercent?.div(10) != percent / 10) persist()
                                    lastPercent = percent
                                }
                            }
                        }
                    }
                })
            currentCoroutineContext().ensureActive()
            transition(id, SAVING)
            withContext(Dispatchers.IO) {
                val download = currentCoroutineContext()
                media.publish(result.file, journalDirectory = dir) { download.ensureActive() }
                committed = true
            }
            val note = when {
                item.audioOnly -> " · Audio only"
                item.height != null && result.height != null && result.height != item.height -> " · Downloaded ${result.height}p (requested ${item.height}p)"
                else -> ""
            }
            DownloadState.finished(id, "Saved to Downloads/VidFetch$note")
        } catch (error: CancellationException) {
            if (committed) DownloadState.finished(id, "Saved to Downloads/VidFetch")
            throw error
        } catch (error: RestartRequired) {
            transition(id, RESTART_REQUIRED, "This source needs a fresh download.")
        } catch (error: PlaylistResolutionUnavailable) {
            DownloadState.failed(id, "${error.height}p is no longer available. Choose another quality for this video.")
        } catch (error: Exception) {
            if (DownloadState.item(id)?.status == CANCELLING) return
            if (DownloadState.item(id)?.status != PAUSING) {
                if (item.resume) transition(id, PAUSED, friendlyError(error))
                else DownloadState.failed(id, friendlyError(error))
            }
        } finally {
            val state = DownloadState.item(id)
            if (state?.unfinished == false) {
                persist()
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { directory?.deleteRecursively() }
                notify(id)
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        workers.values.forEach { it.cancel() }
        DownloadState.progress.value.downloads.filter { it.active && it.status != CANCELLING }.forEach {
            DownloadState.status(it.id, PAUSED, "Android paused this download. Resume to continue.")
            notifier.cancel(it.id)
        }
        persist()
        scope.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        workers.keys.forEach(notifier::cancel)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val PAUSE = "com.vidfetch.app.PAUSE_DOWNLOAD"
        const val CANCEL = "com.vidfetch.app.CANCEL_DOWNLOAD"
        const val RESUME = "com.vidfetch.app.RESUME_DOWNLOAD"
        const val RESTART = "com.vidfetch.app.RESTART_DOWNLOAD"
        private const val ENQUEUE = "com.vidfetch.app.ENQUEUE_DOWNLOADS"
        private const val EXTRA_ID = "download_id"

        fun enqueue(context: Context, items: List<DownloadItem>): Int {
            val fresh = newDownloads(DownloadState.progress.value.downloads, items)
            if (fresh.isEmpty()) return 0
            DownloadState.enqueue(fresh)
            try {
                DownloadState.persist()
                ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java).setAction(ENQUEUE))
            } catch (error: Exception) {
                DownloadState.removeQueued(fresh.mapTo(HashSet()) { it.id })
                runCatching { DownloadState.persist() }
                throw error
            }
            return fresh.size
        }

        fun command(context: Context, id: String, action: String) {
            val intent = commandIntent(context, id, action)
            if (action == RESUME || action == RESTART) ContextCompat.startForegroundService(context, intent)
            else context.startService(intent)
        }

        fun commandIntent(context: Context, id: String, action: String) =
            Intent(context, DownloadService::class.java).setAction(action).putExtra(EXTRA_ID, id)
    }
}
