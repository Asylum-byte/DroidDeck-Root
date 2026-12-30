package com.droiddeck.launcher.mods

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModDownloadsTest {
    @Test fun eachSiteAndGameGetsItsOwnFolder() {
        val dir = ModDownloads.folder(File("/sdcard/Download/DroidDeck/Mods"), GameBananaSite, SiteGame("1", "Sample: Game / Two"))
        assertEquals("/sdcard/Download/DroidDeck/Mods/GameBanana/Sample Game Two", dir.path)
    }

    @Test fun namesLoseCharactersFoldersCannotHold() {
        assertEquals("a b", ModDownloads.safe("a\u0000/b"))
        assertEquals("Mod", ModDownloads.safe("..."))
        assertEquals("file.zip", ModDownloads.safe("file.zip"))
    }

    @Test fun aTakenNameGetsANumberInsteadOfReplacingTheFile() {
        val dir = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        assertEquals("pack.zip", ModDownloads.free(dir, "pack.zip").name)
        File(dir, "pack.zip").writeText("first")
        assertEquals("pack (2).zip", ModDownloads.free(dir, "pack.zip").name)
        File(dir, "pack (2).zip").writeText("second")
        assertEquals("pack (3).zip", ModDownloads.free(dir, "pack.zip").name)
        assertEquals("README (2)", ModDownloads.free(dir.also { File(it, "README").writeText("x") }, "README").name)
    }

    @Test fun aFinishedDownloadIsRenamedFromAHiddenPartFileBesideIt() {
        val served = ServerSocket(0)
        Thread {
            runCatching {
                served.accept().use { socket ->
                    val input = socket.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().takeIf { it >= 0 }?.toChar() ?: break)
                    socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nabc".toByteArray()); flush() }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            val dir = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
            File(dir, "pack.zip").writeText("older")
            val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val out = ModDownloads.save(context, "http://127.0.0.1:${served.localPort}/pack.zip", dir,
                SiteFile("pack.zip", null, 3, md5 = "900150983cd24fb0d6963f7d28e17f72"), {})
            assertEquals("pack (2).zip", out.name)
            assertEquals("abc", out.readText())
            assertEquals("older", File(dir, "pack.zip").readText())
            assertEquals(listOf("pack (2).zip", "pack.zip"), dir.list()!!.sorted())
        } finally {
            served.close()
        }
    }

    @Test fun digestsMatchTheSitesHashes() {
        val file = File.createTempFile("mod", ".bin").apply { writeText("abc"); deleteOnExit() }
        assertEquals("900150983cd24fb0d6963f7d28e17f72", ModHttp.digest(file, "MD5"))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", ModHttp.digest(file, "SHA-1"))
    }

    /** Answers one request with [reply], keeping the request's headers in [seen] under [name]. */
    private fun server(name: String, seen: MutableMap<String, String>, reply: (Int) -> String): ServerSocket {
        val server = ServerSocket(0)
        Thread {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().takeIf { it >= 0 }?.toChar() ?: break)
                    seen[name] = head.toString()
                    socket.getOutputStream().apply {
                        write(reply(server.localPort).toByteArray())
                        flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        return server
    }

    private fun header(request: String?, name: String): String? =
        request?.lineSequence()?.firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()

    @Test fun aPageDownloadSendsEachSiteOnlyItsOwnCookies() {
        val seen = ConcurrentHashMap<String, String>()
        val files = server("files", seen) { "HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nzip" }
        // The file host is reached by another name, as a site's download server usually is.
        val site = server("site", seen) { "HTTP/1.1 302 Found\r\nLocation: http://localhost:${files.localPort}/file.zip\r\nContent-Length: 0\r\nConnection: close\r\n\r\n" }
        try {
            val base = "http://127.0.0.1:${site.localPort}"
            val out = File.createTempFile("mod", ".zip").apply { deleteOnExit() }
            val page = PageSession("SampleAgent/1.0", "$base/page") { url -> if (url.startsWith(base)) "session=sample" else null }
            ModHttp.download("$base/download", out, {}, page)
            assertEquals("zip", out.readText())
            assertEquals("session=sample", header(seen["site"], "Cookie"))
            assertEquals("SampleAgent/1.0", header(seen["site"], "User-Agent"))
            assertEquals("$base/page", header(seen["site"], "Referer"))
            assertEquals(null, header(seen["files"], "Cookie"))
            assertEquals(null, header(seen["files"], "Referer"))
            assertEquals("SampleAgent/1.0", header(seen["files"], "User-Agent"))
        } finally {
            site.close()
            files.close()
        }
    }
}
