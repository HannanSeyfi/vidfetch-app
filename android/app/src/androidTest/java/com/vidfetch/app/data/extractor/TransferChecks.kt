package com.vidfetch.app.data.extractor

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import com.vidfetch.app.MainActivity
import com.vidfetch.app.data.storage.DownloadedMediaRepository
import com.vidfetch.app.domain.DownloadStatus.*
import com.vidfetch.app.service.DownloadItem
import com.vidfetch.app.service.DownloadService
import com.vidfetch.app.service.DownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred

/** Real interpreter processes: cancellation must include descendants, not another job. */
internal fun checkParallelProcessesAndCancellation() = runBlocking {
    val context = ExtractorInstrumentationRunner.active.targetContext
    for (backend in ExtractorBackend.entries) {
        val folder = File(context.cacheDir, "parallel-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val pidFile = File(folder, "child.pid")
        val ready = File(folder, "second.ready")
        val first = async(Dispatchers.IO) {
            ExtractorRuntime.python(context, listOf("-c", """
                import subprocess, time
                child = subprocess.Popen(['/system/bin/sh', '-c', 'sleep 120'])
                with open('${pidFile.absolutePath}', 'w') as stream:
                    stream.write(str(child.pid))
                time.sleep(120)
            """.trimIndent()), backend)
        }
        var second: kotlinx.coroutines.Deferred<String>? = null
        try {
            withTimeout(30_000) { while (!pidFile.exists() || pidFile.length() == 0L) delay(50) }
            val child = pidFile.readText().toInt()
            val survivor = async(Dispatchers.IO) {
                ExtractorRuntime.python(context, listOf("-c", """
                    import time
                    open('${ready.absolutePath}', 'w').close()
                    time.sleep(2)
                    print('SECOND_DOWNLOAD_SURVIVED')
                """.trimIndent()), backend)
            }
            second = survivor
            // A global extraction mutex would prevent the second request from starting.
            withTimeout(15_000) { while (!ready.exists()) delay(50) }
            withTimeout(10_000) { first.cancelAndJoin() }
            assertTrue(withTimeout(15_000) { survivor.await() }.contains("SECOND_DOWNLOAD_SURVIVED"))
            withTimeout(10_000) {
                while (runCatching { Os.kill(child, 0) }.isSuccess &&
                    runCatching { File("/proc/$child/stat").readText().substringAfter(") ").first() != 'Z' }.getOrDefault(true)) delay(50)
            }
        } finally {
            first.cancelAndJoin()
            second?.cancelAndJoin()
            folder.deleteRecursively()
        }
    }
}

internal fun checkManagedResume() = runBlocking {
    val context = ExtractorInstrumentationRunner.active.targetContext
    val root = File(context.cacheDir, "resume-${java.util.UUID.randomUUID()}").apply { mkdirs() }
    try {
        val source = File(root, "video.mp4")
        ExtractorRuntime.media(context, "ffmpeg", listOf("-f", "lavfi", "-i", "color=s=160x120:d=1",
            "-c:v", "libx264", source.absolutePath))
        source.appendBytes(ByteArray(1024 * 1024))
        val work = File(root, "work").apply { mkdirs() }
        val output = File(work, "media.%(ext)s").absolutePath
        val repository = YtDlpRepositoryImpl(context)
        FixtureServer(root, slow = true).use { server ->
            val url = "http://127.0.0.1:${server.port}/video.mp4"
            val receiving = CompletableDeferred<Unit>()
            val downloading = async {
                repository.downloadManaged(url, null, output, false, resume = false, hadProgress = false,
                    preparing = {}, onReading = { reading ->
                        if (reading.percent?.let { it in 10..80 } == true &&
                            reading.bytesPerSecond != null && reading.secondsRemaining != null) {
                            receiving.complete(Unit)
                        }
                    })
            }
            try {
                withTimeout(30_000) { receiving.await() }
            } finally {
                downloading.cancelAndJoin()
            }
            val partial = work.listFiles().orEmpty().single { it.name.endsWith(".part") }
            val before = partial.readBytes()
            assertTrue("Paused file has ${before.size} of ${source.length()} bytes",
                before.size in 1 until source.length().toInt())
            server.rangesAllowed = false
            val rejected = runCatching {
                repository.downloadManaged(url, null, output, false, resume = true, hadProgress = true, preparing = {}) {}
            }.exceptionOrNull()
            assertTrue("Expected restart prompt, received $rejected", rejected is RestartRequired)
            assertArrayEquals(before, partial.readBytes())
            server.rangeStarts.clear()
            server.rangesAllowed = true
            val completed = withTimeout(45_000) {
                repository.downloadManaged(url, null, output, false, resume = true, hadProgress = true, preparing = {}) {}
            }
            assertTrue("The server never received a nonzero range", server.rangeStarts.any { it > 0 })
            assertArrayEquals(source.readBytes(), completed.file.readBytes())
        }
    } finally {
        root.deleteRecursively()
    }
}

internal fun checkDownloadQueueControls() = runBlocking {
    val runner = ExtractorInstrumentationRunner.active
    val context = runner.targetContext
    if (Build.VERSION.SDK_INT <= 28) {
        listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE).forEach { permission ->
            ParcelFileDescriptor.AutoCloseInputStream(
                runner.uiAutomation.executeShellCommand("pm grant ${context.packageName} $permission"),
            ).use { it.readBytes() }
        }
    }
    val root = File(context.cacheDir, "queue-${UUID.randomUUID()}").apply { mkdirs() }
    val videos = (1..3).map { File(root, "${root.name}-$it.mp4") }
    val ids = videos.map { UUID.randomUUID().toString() }
    val media = DownloadedMediaRepository(context)
    val servers = mutableListOf<FixtureServer>()
    var activity: android.app.Activity? = null
    try {
        ExtractorRuntime.media(context, "ffmpeg", listOf("-f", "lavfi", "-i", "color=s=160x120:d=1",
            "-c:v", "libx264", videos[0].absolutePath))
        videos[0].appendBytes(ByteArray(2 * 1024 * 1024))
        videos.drop(1).forEach { videos[0].copyTo(it) }
        repeat(3) { servers += FixtureServer(root, slow = true) }
        val screen = runner.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        activity = screen
        fun send(index: Int, action: String) =
            runner.runOnMainSync { DownloadService.command(screen, ids[index], action) }
        suspend fun await(predicate: () -> Boolean) = withTimeout(45_000) {
            while (!predicate()) delay(30)
        }

        runner.runOnMainSync {
            DownloadService.enqueue(screen, videos.mapIndexed { index, video ->
                DownloadItem(ids[index], video.nameWithoutExtension, "Best available video",
                    url = "http://127.0.0.1:${servers[index].port}/${video.name}", group = ids[0])
            })
        }
        await {
            (DownloadState.item(ids[0])?.percent ?: 0) >= 5 &&
                DownloadState.item(ids[1])?.status == DOWNLOADING &&
                DownloadState.item(ids[2])?.status == QUEUED
        }
        send(0, DownloadService.PAUSE)
        await { DownloadState.item(ids[0])?.status == PAUSED && DownloadState.item(ids[2])?.status == DOWNLOADING }
        val partial = media.jobDirectory(ids[0]).listFiles().orEmpty().single { it.name.endsWith(".part") }
        val offset = partial.length()
        assertTrue("Paused queue item has no saved bytes: ${DownloadState.item(ids[0])}", offset > 0)

        send(1, DownloadService.CANCEL)
        await { DownloadState.item(ids[1])?.status == CANCELLED }
        assertTrue(partial.isFile)
        assertFalse(media.jobDirectory(ids[1]).exists())
        send(0, DownloadService.RESUME)
        await { DownloadState.item(ids[0])?.status == COMPLETED && DownloadState.item(ids[2])?.status == COMPLETED }
        assertTrue(servers[0].rangeStarts.any { it.toLong() == offset })
        assertEquals(setOf(videos[0].name, videos[2].name), media.list().filter { it.title.startsWith(root.name) }.map { it.title }.toSet())
    } finally {
        activity?.let { screen ->
            runner.runOnMainSync {
                ids.filter { DownloadState.item(it)?.canCancel == true }.forEach { DownloadService.command(screen, it, DownloadService.CANCEL) }
                screen.finish()
            }
        }
        withTimeout(10_000) { while (ids.any { DownloadState.item(it)?.active == true }) delay(30) }
        servers.forEach { it.close() }
        media.list().filter { it.title.startsWith(root.name) }.forEach { media.delete(it) }
        root.deleteRecursively()
    }
}
