package com.droiddeck.launcher.update

import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.core.Hashes
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SelfInstallerTest {
    @Test
    fun cachedValidApkIsReusedAndOldFilesArePruned() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val payload = "verified-apk-bytes".toByteArray()
        val cached = File(dir, "droiddeck-1.0.apk").apply { writeBytes(payload) }
        val resumeMarker = File(dir, "droiddeck-1.0.apk.resume.properties").apply { writeText("etag=abc\n") }
        val stale = File(dir, "droiddeck-0.9.apk").apply { writeText("old") }
        val apk = AppUpdates.Apk(
            name = cached.name,
            url = "http://127.0.0.1:1/should-not-be-fetched.apk",
            size = payload.size.toLong(),
            sha256 = Hashes.sha256(cached),
            packageName = context.packageName,
            versionCode = 1,
            signerSha256 = "unused",
        )
        val reported = ArrayList<Int>()
        var validated = false

        val result = SelfInstaller.download(context, apk, reported::add) { _, file, _ ->
            validated = (file == cached)
        }

        assertEquals(cached, result)
        assertTrue(validated)
        assertEquals(listOf(100), reported)
        assertFalse(stale.exists())
        assertTrue(resumeMarker.exists())
    }

    @Test
    fun cancelledDownloadPreservesPartialAndCanResume() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val payload = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val sha256 = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val progressReceived = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val ranges = CopyOnWriteArrayList<String?>()
        val server = ServerSocket(0)
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    runCatching { serve(socket, payload, ranges, releaseFirst) }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        try {
            val apk = AppUpdates.Apk(
                name = "droiddeck-resume.apk",
                url = "http://127.0.0.1:${server.localPort}/droiddeck-resume.apk",
                size = payload.size.toLong(),
                sha256 = sha256,
                packageName = context.packageName,
                versionCode = 2,
                signerSha256 = "unused",
            )
            val cancellation = Downloader.Cancellation()
            val error = AtomicReference<Throwable?>()
            val worker = Thread {
                try {
                    SelfInstaller.download(context, apk, cancellation, { pct ->
                        if (pct > 0) progressReceived.countDown()
                    }, { _, _, _ -> })
                } catch (t: Throwable) {
                    error.set(t)
                }
            }.apply { start() }

            assertTrue(progressReceived.await(5, TimeUnit.SECONDS))
            cancellation.cancel()
            releaseFirst.countDown()
            worker.join(5_000)
            assertFalse(worker.isAlive)
            assertTrue("Expected CancellationException, got ${error.get()}", error.get() is CancellationException)

            val partial = File(dir, apk.name)
            val marker = File(dir, "${apk.name}.resume.properties")
            assertTrue(partial.isFile)
            assertTrue(partial.length() in 1 until payload.size.toLong())
            assertTrue(marker.isFile)

            var validated = false
            val finished = SelfInstaller.download(context, apk, Downloader.Cancellation(), {}, { _, file, _ -> validated = (file == partial) })
            assertEquals(partial, finished)
            assertTrue(validated)
            assertArrayEquals(payload, finished.readBytes())
            assertFalse(marker.exists())
            assertEquals(2, ranges.size)
            assertEquals(null, ranges[0])
            assertTrue("Expected Range header on resume, got ${ranges[1]}", ranges[1]?.startsWith("bytes=") == true)
        } finally {
            releaseFirst.countDown()
            server.close()
            serverThread.join(2_000)
        }
    }

    @Test
    fun clearDownloadDeletesApkAndResumeSidecars() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val apk = AppUpdates.Apk(
            name = "droiddeck-cancel.apk",
            url = "http://127.0.0.1:1/droiddeck-cancel.apk",
            size = 100L,
            sha256 = "0".repeat(64),
            packageName = context.packageName,
            versionCode = 2,
            signerSha256 = "unused",
        )
        val target = File(dir, apk.name).apply { writeText("partial") }
        val marker = File(dir, "${apk.name}.resume.properties").apply { writeText("etag=\"v1\"\n") }
        val tmp = File(dir, "${apk.name}.resume.properties.tmp").apply { writeText("tmp") }
        val other = File(dir, "other.apk").apply { writeText("keep") }

        SelfInstaller.clearDownload(context, apk)

        assertFalse(target.exists())
        assertFalse(marker.exists())
        assertFalse(tmp.exists())
        assertTrue(other.exists())
    }

    @Test
    fun alreadyCancelledDownloadThrowsWithoutFetching() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val apk = AppUpdates.Apk(
            name = "droiddeck-aborted.apk",
            url = "http://127.0.0.1:1/unreachable.apk",
            size = 100L,
            sha256 = "0".repeat(64),
            packageName = context.packageName,
            versionCode = 2,
            signerSha256 = "unused",
        )
        val cancellation = Downloader.Cancellation().apply { cancel() }
        try {
            SelfInstaller.download(context, apk, cancellation, {}, { _, _, _ -> })
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
        }
    }

    @Test
    fun pruningAndClearDownloadPreserveProtectedPausedApkAndSidecars() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val pausedApk = AppUpdates.Apk(
            name = "droiddeck-paused.apk",
            url = "http://127.0.0.1:1/droiddeck-paused.apk",
            size = 100L,
            sha256 = "0".repeat(64),
            packageName = context.packageName,
            versionCode = 2,
            signerSha256 = "unused",
        )
        val pausedFile = File(dir, pausedApk.name).apply { writeText("partial-a") }
        val pausedMarker = File(dir, "${pausedApk.name}.resume.properties").apply { writeText("etag=\"a\"\n") }
        val pausedTmp = File(dir, "${pausedApk.name}.resume.properties.tmp").apply { writeText("tmp-a") }
        val staleFile = File(dir, "droiddeck-stale.apk").apply { writeText("old") }
        val payloadB = "verified-b".toByteArray()
        val cachedB = File(dir, "droiddeck-b.apk").apply { writeBytes(payloadB) }
        val apkB = AppUpdates.Apk(
            name = cachedB.name,
            url = "http://127.0.0.1:1/droiddeck-b.apk",
            size = payloadB.size.toLong(),
            sha256 = Hashes.sha256(cachedB),
            packageName = context.packageName,
            versionCode = 3,
            signerSha256 = "unused",
        )

        SelfInstaller.retainApk(pausedApk.name)
        try {
            SelfInstaller.download(context, apkB, {}) { _, _, _ -> }
            assertTrue(pausedFile.exists())
            assertTrue(pausedMarker.exists())
            assertTrue(pausedTmp.exists())
            assertFalse(staleFile.exists())

            SelfInstaller.clearDownload(context, pausedApk)
            assertTrue(pausedFile.exists())
            assertTrue(pausedMarker.exists())
            assertTrue(pausedTmp.exists())
        } finally {
            SelfInstaller.releaseApk(pausedApk.name)
        }

        SelfInstaller.clearDownload(context, pausedApk)
        assertFalse(pausedFile.exists())
        assertFalse(pausedMarker.exists())
        assertFalse(pausedTmp.exists())
    }

    @Test
    fun clearDownloadRejectsPathTraversalAndDirectories() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val outside = File(context.cacheDir, "unrelated.txt").apply { writeText("keep") }
        val nestedDir = File(dir, "nested-dir").apply { mkdirs() }
        val nestedChild = File(nestedDir, "child.txt").apply { writeText("keep") }

        for (badName in listOf("../unrelated.txt", "nested-dir/child.txt", ".", "..", "", "nested-dir")) {
            val apk = AppUpdates.Apk(
                name = badName,
                url = "http://127.0.0.1:1/bad.apk",
                size = 10L,
                sha256 = "0".repeat(64),
                packageName = context.packageName,
                versionCode = 2,
                signerSha256 = "unused",
            )
            SelfInstaller.clearDownload(context, apk)
        }

        assertTrue(outside.exists())
        assertTrue(nestedDir.isDirectory)
        assertTrue(nestedChild.exists())
        outside.delete()
    }

    private fun serve(
        socket: Socket,
        payload: ByteArray,
        ranges: CopyOnWriteArrayList<String?>,
        releaseFirst: CountDownLatch,
    ) = socket.use {
        val reader = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        reader.readLine() ?: return@use
        var range: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
        }
        ranges.add(range)
        val out = it.getOutputStream()
        val from = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()
        if (from == null) {
            out.write(
                ("HTTP/1.1 200 OK\r\n" +
                    "ETag: \"v1\"\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "Content-Length: ${payload.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(),
            )
            out.write(payload, 0, 600 * 1024)
            out.flush()
            releaseFirst.await(5, TimeUnit.SECONDS)
        } else {
            val remaining = payload.size - from
            out.write(
                ("HTTP/1.1 206 Partial Content\r\n" +
                    "ETag: \"v1\"\r\n" +
                    "Content-Range: bytes $from-${payload.size - 1}/${payload.size}\r\n" +
                    "Content-Length: $remaining\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(),
            )
            out.write(payload, from, remaining)
            out.flush()
        }
    }
}
