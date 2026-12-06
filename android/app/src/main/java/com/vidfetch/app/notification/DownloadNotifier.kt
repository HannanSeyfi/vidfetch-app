package com.vidfetch.app.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.vidfetch.app.MainActivity
import com.vidfetch.app.R
import com.vidfetch.app.service.DownloadService
import com.vidfetch.app.service.DownloadState
import com.vidfetch.app.service.DownloadItem
import com.vidfetch.app.domain.DownloadStatus.*

class DownloadNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private fun open() = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).setAction(MainActivity.OPEN_DOWNLOADS),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun summary(): Notification {
        ensureChannel()
        val transfers = DownloadState.progress.value.downloads
        val queued = transfers.count { it.status == QUEUED }
        val active = transfers.count { it.active && it.status != QUEUED }
        val summary = if (queued > 0) "$active active · $queued queued" else "$active active"
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("VidFetch downloads")
            .setContentText(summary)
            .setContentIntent(open()).setOngoing(true).setOnlyAlertOnce(true)
            .setGroup(GROUP).setGroupSummary(true).build()
    }

    fun refreshSummary() = manager.notify(ID, summary())

    fun task(item: DownloadItem) {
        ensureChannel()
        val id = item.id
        fun command(action: String) = PendingIntent.getService(context, 0,
            DownloadService.commandIntent(context, id, action).setData(Uri.parse("vidfetch://download/$id/$action")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = when (item.status) {
            QUEUED -> "Waiting for a download slot"
            DOWNLOADING -> item.percent?.let { "Downloading · $it%" } ?: "Downloading"
            PAUSING -> "Pausing…"
            MERGING -> "Preparing…"
            SAVING -> "Saving to Downloads/VidFetch…"
            CANCELLING -> "Cancelling…"
            else -> ""
        }
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(item.title).setContentText(text).setContentIntent(open())
            .setGroup(GROUP).setOngoing(item.active).setOnlyAlertOnce(true)
        if (item.status == DOWNLOADING) {
            builder.setProgress(100, item.percent ?: 0, item.percent == null)
            val reading = item.transferDetails()
            if (reading.isNotBlank()) builder.setContentText("$text · $reading")
        }
        if (item.canPause) builder.addAction(R.drawable.ic_pause, "Pause", command(DownloadService.PAUSE))
        if (item.canCancel) builder.addAction(R.drawable.ic_cancel, "Cancel", command(DownloadService.CANCEL))
        manager.notify(id, TASK_ID, builder.build())
    }

    fun cancel(id: String) = manager.cancel(id, TASK_ID)

    fun clearStale() {
        manager.activeNotifications.filter { it.id == ID || it.id == TASK_ID }.forEach { manager.cancel(it.tag, it.id) }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "VidFetch downloads", NotificationManager.IMPORTANCE_LOW))
    }

    companion object {
        const val ID = 7001
        private const val TASK_ID = 7002
        private const val CHANNEL = "downloads"
        private const val GROUP = "vidfetch.downloads"
    }
}
