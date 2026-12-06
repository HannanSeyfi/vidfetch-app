package com.vidfetch.app.data.extractor

import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import java.io.File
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
            "-c:v", "mpeg4", source.absolutePath))
        source.appendBytes(ByteArray(1024 * 1024))
        val work = File(root, "work").apply { mkdirs() }
        val output = File(work, "media.%(ext)s").absolutePath
        val repository = YtDlpRepositoryImpl(context)
        FixtureServer(root, slow = true).use { server ->
            val url = "http://127.0.0.1:${server.port}/video.mp4"
            val receiving = CompletableDeferred<Unit>()
            val downloading = async {
                repository.downloadManaged(url, null, output, false, resume = false, hadProgress = false,
                    preparing = {}) { if (it in 10..80) receiving.complete(Unit) }
            }
            try {
                withTimeout(30_000) { receiving.await() }
            } finally {
                downloading.cancelAndJoin()
            }
            val partial = work.listFiles().orEmpty().single { it.name.endsWith(".part") }
            val before = partial.readBytes()
            assertTrue(before.size in 1 until source.length().toInt())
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
