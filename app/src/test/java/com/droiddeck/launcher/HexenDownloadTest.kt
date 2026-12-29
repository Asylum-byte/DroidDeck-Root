package com.droiddeck.launcher

import com.droiddeck.launcher.core.DownloadSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HexenDownloadTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun setupPartIsTakenFromTheNextSourceWhenOneIsMissingOrWrong() {
        val archive = archive("tool")
        serve(mapOf("/wrong" to ByteArray(archive.size), "/good" to archive)) { base, asked ->
            val work = temp.newFolder("work")
            HexenInstaller.fetch(work, part("$base/missing", archive), listOf("$base/missing", "$base/wrong", "$base/good")) {}
            assertEquals("tool", File(work, "bin/tool").readText())
            assertEquals(listOf("/missing", "/wrong", "/good"), asked.toList())
            assertFalse(File(work, "download.tmp").exists())
        }
    }

    @Test fun progressNeverGoesBackWhenAnotherSourceTakesOver() {
        val archive = archive("tool")
        serve(mapOf("/wrong" to ByteArray(archive.size), "/good" to archive)) { base, _ ->
            val counts = mutableListOf<Long>()
            HexenInstaller.fetch(temp.newFolder("work"), part("$base/wrong", archive), listOf("$base/wrong", "$base/good")) { counts += it }
            assertEquals(archive.size.toLong(), counts.last())
            assertEquals(counts.distinct().sorted(), counts)
        }
    }

    @Test fun setupPartFailsWhenNoSourceHasTheRightFile() {
        val archive = archive("tool")
        serve(mapOf("/wrong" to ByteArray(archive.size))) { base, _ ->
            val work = temp.newFolder("work")
            assertTrue(runCatching {
                HexenInstaller.fetch(work, part("$base/missing", archive), listOf("$base/missing", "$base/wrong")) {}
            }.isFailure)
            assertFalse(File(work, "bin/tool").exists())
        }
    }

    @Test fun projectPartsHaveABackupSource() {
        DownloadSource.useDefaultBackups()
        val parts = JSONArray(File("src/main/assets/hexen.json").readText())
        val own = (0 until parts.length()).map { parts.getJSONObject(it).getString("url") }
            .filter { it.startsWith("https://github.com/Droid-Deck/") }
        assertTrue(own.isNotEmpty())
        own.forEach { assertTrue(it, DownloadSource.candidates(it).any(DownloadSource::isBackup)) }
    }

    private fun archive(text: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { it.putNextEntry(ZipEntry("bin/tool")); it.write(text.toByteArray()); it.closeEntry() }
    }.toByteArray()

    private fun part(url: String, bytes: ByteArray) = JSONObject().put("url", url).put("size", bytes.size)
        .put("hash", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })

    private fun serve(files: Map<String, ByteArray>, use: (String, List<String>) -> Unit) {
        val asked = CopyOnWriteArrayList<String>()
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine().split(" ")[1]
                        while (reader.readLine().isNotEmpty()) Unit
                        asked += path
                        val body = files[path]
                        val status = if (body == null) "404 Not Found" else "200 OK"
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status\r\nContent-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray())
                            body?.let(::write)
                            flush()
                        }
                    }
                }
            }
            use("http://127.0.0.1:${server.localPort}", asked)
        }
    }
}
