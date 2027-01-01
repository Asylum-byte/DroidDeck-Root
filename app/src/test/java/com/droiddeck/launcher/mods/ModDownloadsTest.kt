package com.droiddeck.launcher.mods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun aDownloadThatWouldLeaveTooLittleFreeSpaceIsRefused() {
        val dir = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        ModHttp.room(dir, 0)
        val size = dir.usableSpace
        val refused = runCatching { ModHttp.room(dir, size) }.exceptionOrNull()
        assertTrue(refused is NoSpace)
        assertEquals(size, (refused as NoSpace).need)
        assertTrue(runCatching { ModHttp.room(dir, Long.MAX_VALUE) }.exceptionOrNull() is NoSpace)
    }

    @Test fun aStoppedDownloadLeavesNoPartFileBehind() {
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
            val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val url = "http://127.0.0.1:${served.localPort}/pack.zip"
            val job = ModDownloads.Job(url, "pack.zip", dir, null, null) { _, _, _ -> dir }.apply { stopped = true }
            val result = runCatching { ModDownloads.save(context, url, dir, SiteFile("pack.zip", url, 3), {}, job = job) }
            assertTrue(result.exceptionOrNull() is Stopped)
            assertEquals(emptyList<String>(), dir.list()!!.toList())
        } finally {
            served.close()
        }
    }

    /** Answers one request with [body] once [release] opens. */
    private fun held(release: java.util.concurrent.CountDownLatch, body: String): ServerSocket {
        val server = ServerSocket(0)
        Thread {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().takeIf { it >= 0 }?.toChar() ?: break)
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); flush() }
                }
            }
        }.apply { isDaemon = true; start() }
        return server
    }

    @Test fun downloadsWaitTheirTurnAndOneTakenOutOfLineIsNotFetched() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val release = java.util.concurrent.CountDownLatch(1)
        val first = held(release, "one")
        val second = held(java.util.concurrent.CountDownLatch(0), "two")
        val site = OwnSite("sample", "Sample", "https://example.com/")
        val page = PageSession("SampleAgent/1.0", "https://example.com/") { null }
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        ModsSettings.folder.value = root.path
        try {
            val a = "http://127.0.0.1:${first.localPort}/one.zip"
            val b = "http://127.0.0.1:${second.localPort}/two.zip"
            assertTrue(ModDownloads.startFromPage(context, site, a, "one.zip", page))
            assertTrue(ModDownloads.startFromPage(context, site, b, "two.zip", page))
            assertFalse(ModDownloads.startFromPage(context, site, b, "two.zip", page))
            assertEquals(a, ModDownloads.busyUrl)
            val folder = OwnSites.folder(root, site)
            assertEquals(listOf(ModDownloads.Waiting(b, "two.zip", folder)), ModDownloads.waiting.toList())
            ModDownloads.drop(b, folder)
            assertTrue(ModDownloads.waiting.isEmpty())
            release.countDown()
            val until = System.currentTimeMillis() + 10_000
            while (ModDownloads.busy != null && System.currentTimeMillis() < until) {
                main.idle()
                Thread.sleep(20)
            }
            assertNull(ModDownloads.busy)
            assertEquals("one", File(folder, "one.zip").readText())
            assertFalse(File(folder, "two.zip").exists())
            assertEquals(folder, ModDownloads.savedIn)
            assertEquals(ModDownloads.Saved(File(folder, "one.zip"), ModDownloads.From(site.key, true, null, "https://example.com/", "one.zip"), "one.zip"), ModDownloads.saved)
        } finally {
            ModsSettings.folder.value = null
            first.close()
            second.close()
        }
    }

    @Test fun aFileFromAPageBelongsToThatPageAndKeepsItsNameOnTheSite() {
        assertEquals("https://example.com/files/1-mod/", ModDownloads.pageMod("https://example.com/files/1-mod/#comments", "https://cdn.example.com/mod.zip"))
        assertEquals("https://cdn.example.com/mod.zip", ModDownloads.pageMod(null, "https://cdn.example.com/mod.zip"))
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val site = OwnSite("sample", "Sample", "https://example.com/")
        val folder = OwnSites.folder(root, site).apply { mkdirs() }
        File(folder, "mod.zip").writeText("older")
        val server = held(java.util.concurrent.CountDownLatch(0), "newer")
        ModsSettings.folder.value = root.path
        try {
            val page = PageSession("SampleAgent/1.0", "https://example.com/files/2-other/") { null }
            assertTrue(ModDownloads.startFromPage(context, site, "http://127.0.0.1:${server.localPort}/mod.zip", "mod.zip", page))
            idleUntil { ModDownloads.busy == null }
            val saved = ModDownloads.saved!!
            assertEquals(File(folder, "mod (2).zip"), saved.file)
            assertEquals("mod.zip", saved.name)
            assertEquals("https://example.com/files/2-other/", saved.from.mod)
            assertEquals("newer", saved.file.readText())
        } finally {
            ModsSettings.folder.value = null
            server.close()
        }
    }

    private fun idleUntil(done: () -> Boolean) {
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val until = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < until) {
            main.idle()
            Thread.sleep(20)
        }
    }

    @Test fun aDownloadPutInLineAsTheLastOneEndsKeepsItsRow() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val first = held(java.util.concurrent.CountDownLatch(0), "one")
        val release = java.util.concurrent.CountDownLatch(1)
        val second = held(release, "two")
        val site = OwnSite("sample", "Sample", "https://example.com/")
        val page = PageSession("SampleAgent/1.0", "https://example.com/") { null }
        ModsSettings.folder.value = root.path
        try {
            val folder = OwnSites.folder(root, site)
            val a = "http://127.0.0.1:${first.localPort}/one.zip"
            val b = "http://127.0.0.1:${second.localPort}/two.zip"
            assertTrue(ModDownloads.startFromPage(context, site, a, "one.zip", page))
            val until = System.currentTimeMillis() + 10_000
            while (!File(folder, "one.zip").exists() && System.currentTimeMillis() < until) Thread.sleep(20)
            Thread.sleep(200)
            // The first download has ended, and the main thread has not yet heard.
            assertTrue(ModDownloads.startFromPage(context, site, b, "two.zip", page))
            assertEquals(listOf(ModDownloads.Waiting(b, "two.zip", folder)), ModDownloads.waiting.toList())
            idleUntil { ModDownloads.busyUrl == b }
            assertEquals(b, ModDownloads.busyUrl)
            assertTrue(ModDownloads.waiting.isEmpty())
            release.countDown()
            idleUntil { ModDownloads.busy == null }
            assertEquals("two", File(folder, "two.zip").readText())
        } finally {
            ModsSettings.folder.value = null
            first.close()
            second.close()
        }
    }

    @Test fun theSameFileForTwoFoldersIsTwoDownloads() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val release = java.util.concurrent.CountDownLatch(1)
        val running = held(release, "one")
        val one = OwnSite("one", "One", "https://one.example.com/")
        val two = OwnSite("two", "Two", "https://two.example.com/")
        val page = PageSession("SampleAgent/1.0", "https://example.com/") { null }
        ModsSettings.folder.value = root.path
        try {
            val a = "http://127.0.0.1:${running.localPort}/one.zip"
            val b = "http://127.0.0.1:1/lib.zip"
            assertTrue(ModDownloads.startFromPage(context, one, a, "one.zip", page))
            assertTrue(ModDownloads.startFromPage(context, one, b, "lib.zip", page))
            assertTrue(ModDownloads.startFromPage(context, two, b, "lib.zip", page))
            assertFalse(ModDownloads.startFromPage(context, two, b, "lib.zip", page))
            assertEquals(listOf(OwnSites.folder(root, one), OwnSites.folder(root, two)), ModDownloads.waiting.map { it.dir })
            ModDownloads.drop(b, OwnSites.folder(root, one))
            assertEquals(listOf(OwnSites.folder(root, two)), ModDownloads.waiting.map { it.dir })
            ModDownloads.cancel(a, OwnSites.folder(root, two))
            assertEquals(a, ModDownloads.busyUrl)
            assertEquals(OwnSites.folder(root, one), ModDownloads.busyDir)
            ModDownloads.dropAll()
        } finally {
            release.countDown()
            idleUntil { ModDownloads.busy == null }
            ModsSettings.folder.value = null
            running.close()
        }
    }

    /** A site whose files need what [needed] says. */
    private fun needing(needed: (SiteFile) -> List<SiteFile>) = object : ModSite {
        override val key = "sample-needs"
        override val name = "Sample"
        override val home = "https://example.com"
        override fun findGame(name: String): SiteGame? = null
        override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort) = ModList(emptyList(), false)
        override fun files(game: SiteGame, mod: SiteMod) = emptyList<SiteFile>()
        override fun needed(file: SiteFile) = needed(file)
    }

    @Test fun aLookupThatFailsWhileTheModDownloadsIsShownWithItsResult() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val release = java.util.concurrent.CountDownLatch(1)
        val running = held(release, "one")
        val asked = java.util.concurrent.CountDownLatch(1)
        val site = needing { asked.countDown(); error("offline") }
        ModsSettings.folder.value = root.path
        try {
            ModDownloads.startWithNeeds(context, site, SiteGame("g", "Game"), SiteFile("mod.zip", "http://127.0.0.1:${running.localPort}/mod.zip", 0))
            assertTrue(asked.await(10, java.util.concurrent.TimeUnit.SECONDS))
            Thread.sleep(100)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(ModDownloads.note)
            release.countDown()
            idleUntil { ModDownloads.busy == null }
            val note = ModDownloads.note!!
            assertTrue(note, note.startsWith("Saved mod.zip"))
            assertTrue(note, note.endsWith("Sample could not be asked what mod.zip needs: offline"))
            assertEquals(ModDownloads.folder(root, site, SiteGame("g", "Game")), ModDownloads.savedIn)
        } finally {
            ModsSettings.folder.value = null
            running.close()
        }
    }

    @Test fun aLookupThatFailsAfterTheModIsSavedKeepsTheSavedNote() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val served = held(java.util.concurrent.CountDownLatch(0), "one")
        val known = java.util.concurrent.CountDownLatch(1)
        val site = needing { known.await(10, java.util.concurrent.TimeUnit.SECONDS); error("offline") }
        ModsSettings.folder.value = root.path
        try {
            ModDownloads.startWithNeeds(context, site, SiteGame("g", "Game"), SiteFile("mod.zip", "http://127.0.0.1:${served.localPort}/mod.zip", 0))
            idleUntil { ModDownloads.busy == null }
            assertTrue(ModDownloads.note!!.startsWith("Saved mod.zip"))
            known.countDown()
            idleUntil { ModDownloads.note!!.contains("offline") }
            assertTrue(ModDownloads.note!!.startsWith("Saved mod.zip"))
            assertEquals(ModDownloads.folder(root, site, SiteGame("g", "Game")), ModDownloads.savedIn)
        } finally {
            ModsSettings.folder.value = null
            served.close()
        }
    }

    @Test fun aLookupThatFailsAfterAnotherDownloadIsShownKeepsThatResult() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val served = held(java.util.concurrent.CountDownLatch(0), "one")
        val known = java.util.concurrent.CountDownLatch(1)
        val site = needing { known.await(10, java.util.concurrent.TimeUnit.SECONDS); error("offline") }
        val other = needing { emptyList() }
        val second = held(java.util.concurrent.CountDownLatch(0), "two")
        ModsSettings.folder.value = root.path
        try {
            ModDownloads.startWithNeeds(context, site, SiteGame("g", "Game"), SiteFile("a.zip", "http://127.0.0.1:${served.localPort}/a.zip", 0))
            idleUntil { ModDownloads.busy == null }
            assertTrue(ModDownloads.start(context, other, SiteGame("h", "Other"), SiteFile("b.zip", "http://127.0.0.1:${second.localPort}/b.zip", 0)))
            idleUntil { ModDownloads.busy == null && ModDownloads.note?.startsWith("Saved b.zip") == true }
            known.countDown()
            idleUntil { ModDownloads.note!!.contains("offline") }
            val note = ModDownloads.note!!
            assertTrue(note, note.startsWith("Saved b.zip"))
            assertTrue(note, note.endsWith("Sample could not be asked what a.zip needs: offline"))
            assertEquals(ModDownloads.folder(root, other, SiteGame("h", "Other")), ModDownloads.savedIn)
        } finally {
            ModsSettings.folder.value = null
            served.close()
            second.close()
        }
    }

    @Test fun aModTakenOutOfLineBeforeItsPackagesAreKnownBringsNone() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.nio.file.Files.createTempDirectory("mods").toFile().apply { deleteOnExit() }
        val release = java.util.concurrent.CountDownLatch(1)
        val running = held(release, "one")
        val known = java.util.concurrent.CountDownLatch(1)
        val asked = java.util.concurrent.CountDownLatch(1)
        val needs = object : ModSite {
            override val key = "sample-needs"
            override val name = "Sample"
            override val home = "https://example.com"
            override fun findGame(name: String): SiteGame? = null
            override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort) = ModList(emptyList(), false)
            override fun files(game: SiteGame, mod: SiteMod) = emptyList<SiteFile>()
            override fun needed(file: SiteFile): List<SiteFile> {
                asked.countDown()
                known.await(10, java.util.concurrent.TimeUnit.SECONDS)
                return listOf(SiteFile("lib.zip", "http://127.0.0.1:1/lib.zip", 0))
            }
        }
        val site = OwnSite("sample", "Sample", "https://example.com/")
        val page = PageSession("SampleAgent/1.0", "https://example.com/") { null }
        ModsSettings.folder.value = root.path
        try {
            val a = "http://127.0.0.1:${running.localPort}/one.zip"
            assertTrue(ModDownloads.startFromPage(context, site, a, "one.zip", page))
            ModDownloads.startWithNeeds(context, needs, SiteGame("g", "Game"), SiteFile("mod.zip", "http://127.0.0.1:1/mod.zip", 0))
            assertEquals(listOf("mod.zip"), ModDownloads.waiting.map { it.name })
            assertTrue(asked.await(10, java.util.concurrent.TimeUnit.SECONDS))
            ModDownloads.dropAll()
            known.countDown()
            Thread.sleep(200)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(ModDownloads.waiting.isEmpty())
            release.countDown()
            idleUntil { ModDownloads.busy == null }
            assertNull(ModDownloads.busy)
        } finally {
            ModsSettings.folder.value = null
            running.close()
        }
    }

    @Test fun stoppingWhileAPageSessionWaitsForTheAnswerIsAStop() {
        val server = held(java.util.concurrent.CountDownLatch(1), "abc")
        try {
            val into = File.createTempFile("mod", ".part").apply { deleteOnExit() }
            val page = PageSession("SampleAgent/1.0", "https://example.com/") { null }
            val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
            val connection = java.util.concurrent.atomic.AtomicReference<java.net.HttpURLConnection?>(null)
            val result = java.util.concurrent.atomic.AtomicReference<Result<Unit>?>(null)
            val worker = Thread {
                result.set(runCatching { ModHttp.download("http://127.0.0.1:${server.localPort}/a.zip", into, {}, page, stop = { stopped.get() }, opened = { connection.set(it) }) })
            }.apply { start() }
            val until = System.currentTimeMillis() + 10_000
            while (connection.get() == null && System.currentTimeMillis() < until) Thread.sleep(20)
            Thread.sleep(300)
            stopped.set(true)
            connection.get()?.disconnect()
            worker.join(10_000)
            val failure = result.get()?.exceptionOrNull()
            assertTrue(failure.toString(), failure is Stopped)
        } finally {
            server.close()
        }
    }

    @Test fun aDownloadStoppedBeforeTheServerAnswersEndsAtOnce() {
        val server = held(java.util.concurrent.CountDownLatch(1), "abc")
        try {
            val into = File.createTempFile("mod", ".part").apply { deleteOnExit() }
            val began = System.currentTimeMillis()
            val failure = runCatching { ModHttp.download("http://127.0.0.1:${server.localPort}/a.zip", into, {}, stop = { true }) }.exceptionOrNull()
            assertTrue(failure.toString(), failure is Stopped)
            assertTrue(System.currentTimeMillis() - began < 5_000)
        } finally {
            server.close()
        }
    }

    @Test fun aDownloadOfUnknownSizeStopsBeforeItUsesTheSpareRoom() {
        fun unsized(body: String): ServerSocket = ServerSocket(0).also { server ->
            Thread {
                runCatching {
                    server.accept().use { socket ->
                        val input = socket.getInputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) head.append(input.read().takeIf { it >= 0 }?.toChar() ?: break)
                        socket.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$body".toByteArray()); flush() }
                    }
                }
            }.apply { isDaemon = true; start() }
        }
        val usable = ModHttp.usable
        try {
            val into = File.createTempFile("mod", ".part").apply { deleteOnExit() }
            ModHttp.usable = { ModHttp.SPARE + 4 }
            val tight = unsized("abcdef")
            val refused = runCatching { ModHttp.download("http://127.0.0.1:${tight.localPort}/a.zip", into, {}) }.exceptionOrNull()
            tight.close()
            assertTrue(refused.toString(), refused is NoSpace && !refused.sized)
            ModHttp.usable = { ModHttp.SPARE + 100 }
            val roomy = unsized("abcdef")
            ModHttp.download("http://127.0.0.1:${roomy.localPort}/a.zip", into, {})
            roomy.close()
            assertEquals("abcdef", into.readText())
        } finally {
            ModHttp.usable = usable
        }
    }
}
