package com.vidfetch.app.service

import com.vidfetch.app.domain.DownloadStatus
import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

class DownloadStateTest {
    @Test fun repeatedYouTubeLinksReuseTheSameUnfinishedTransferWithoutBlockingRetries() {
        val first = DownloadItem("1", "Video", "720p", url = "https://youtu.be/abcdefghijk?t=8", height = 720)
        val alias = first.copy(id = "2", url = "https://www.youtube.com/watch?v=abcdefghijk&list=PL123")
        val otherQuality = alias.copy(id = "3", height = 1080)
        val audio = alias.copy(id = "4", height = null, audioOnly = true)
        assertEquals(listOf(otherQuality, audio), newDownloads(listOf(first.copy(status = DownloadStatus.PAUSED)),
            listOf(alias, otherQuality, audio)))
        assertEquals(listOf(alias), newDownloads(listOf(first.copy(status = DownloadStatus.FAILED)), listOf(alias, first)))
        assertEquals(listOf(alias), newDownloads(listOf(first.copy(status = DownloadStatus.COMPLETED)), listOf(alias)))
    }
    @Test fun newSingleSubmissionTakesATurnAheadOfPlaylistAndPausedRowsStayHeld() {
        val tracker = DownloadTracker()
        val scheduler = DownloadScheduler()
        tracker.enqueue((1..4).map { DownloadItem("p$it", "Video $it", "Best", group = "playlist") })
        val first = requireNotNull(scheduler.next(tracker.progress.value.downloads))
        tracker.status(first.id, DownloadStatus.DOWNLOADING)
        val second = requireNotNull(scheduler.next(tracker.progress.value.downloads))
        tracker.status(second.id, DownloadStatus.DOWNLOADING)
        tracker.status(first.id, DownloadStatus.PAUSED)
        tracker.status("p3", DownloadStatus.PAUSED)
        tracker.queued("single", "Standalone", "720p")
        assertEquals("single", scheduler.next(tracker.progress.value.downloads)?.id)
        tracker.status("single", DownloadStatus.DOWNLOADING)
        assertEquals("p4", scheduler.next(tracker.progress.value.downloads)?.id)
        tracker.requeue(first.id, restart = false)
        assertEquals(true, tracker.item(first.id)?.resume)
        assertEquals(DownloadStatus.PAUSED, tracker.item("p3")?.status)
    }

    @Test fun restartRequiredNeedsExplicitRestartAndPauseIgnoresLateProgress() {
        val tracker = DownloadTracker()
        tracker.queued("video", "Video", "Best")
        tracker.status("video", DownloadStatus.DOWNLOADING)
        tracker.advanced("video", 52)
        tracker.status("video", DownloadStatus.PAUSING)
        tracker.advanced("video", 53)
        assertEquals(52, tracker.item("video")?.percent)
        tracker.status("video", DownloadStatus.RESTART_REQUIRED)
        tracker.requeue("video", restart = false)
        assertEquals(DownloadStatus.RESTART_REQUIRED, tracker.item("video")?.status)
        tracker.requeue("video", restart = true)
        assertEquals(DownloadStatus.QUEUED, tracker.item("video")?.status)
        assertEquals(true, tracker.item("video")?.restart)
        assertNull(tracker.item("video")?.percent)
    }
    @Test fun cancellingOneTransferLeavesTheOthersActive() {
        val tracker = DownloadTracker()
        tracker.queued("a", "First", "720p")
        tracker.queued("b", "Second", "Audio only")
        tracker.status("a", DownloadStatus.DOWNLOADING)
        tracker.advanced("a", 46)
        tracker.cancelled("a")
        tracker.advanced("a", 90)
        tracker.finished("a", "Should not be published")
        val state = tracker.progress.value
        assertEquals(DownloadStatus.CANCELLED, state.downloads[0].status)
        assertEquals(46, state.downloads[0].percent)
        assertEquals(DownloadStatus.QUEUED, state.downloads[1].status)
        assertTrue(state.active)
        assertEquals(0L, state.completion)
    }

    @Test fun concurrentProgressAndCompletionDoNotLoseOtherTransfers() {
        val tracker = DownloadTracker()
        repeat(8) { tracker.queued("$it", "Video $it", "360p") }
        (0 until 8).map { index -> thread {
            tracker.status("$index", DownloadStatus.DOWNLOADING)
            repeat(100) { tracker.advanced("$index", it) }
            tracker.finished("$index", "Saved $index")
            tracker.finished("$index", "Duplicate completion")
        } }.forEach { it.join() }
        val state = tracker.progress.value
        assertEquals(8L, state.completion)
        assertFalse(state.active)
        assertTrue(state.downloads.all { it.percent == 100 && it.status == DownloadStatus.COMPLETED })
    }
}
