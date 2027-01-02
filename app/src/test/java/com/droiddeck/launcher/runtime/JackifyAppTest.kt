package com.droiddeck.launcher.runtime

import com.droiddeck.launcher.session.SessionPhase
import com.droiddeck.launcher.session.SessionService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class JackifyAppTest {
    @Test fun aToolForLinuxProgramsIsNotAProtonJackifyTakes() {
        val dir = java.nio.file.Files.createTempDirectory("tools").toFile().apply { deleteOnExit() }
        val tool = java.io.File(dir, "Sample").apply { java.io.File(this, "files/bin").mkdirs() }
        java.io.File(tool, "files/bin/wine").writeText("")
        fun vdf(os: String) = java.io.File(tool, "compatibilitytool.vdf").writeText("""{ "from_oslist"  "$os" "to_oslist" "linux" }""")
        vdf("windows")
        org.junit.Assert.assertTrue(JackifyApp.protonIn(listOf(dir)))
        vdf("linux")
        org.junit.Assert.assertFalse(JackifyApp.protonIn(listOf(dir)))
    }

    private fun image(repo: String?, dir: String = "/opt/appimages/user/jackify") =
        UserApps.App("appimage:jackify", UserApps.Kind.APPIMAGE, "Jackify", null, null, AppImageManager.LAUNCHER, listOf(dir), repo = repo)

    @Test fun findsTheImageAddedFromJackifysRepository() {
        val other = image("someone/else")
        val jackify = image("omni-guides/jackify")
        assertEquals(jackify, JackifyApp.find(listOf(other, jackify)))
        assertNull(JackifyApp.find(listOf(other, image(null))))
    }

    @Test fun installsTheNewestGitHubRelease() {
        val source = JackifyApp.request().source as UserApps.Source.GitHub
        assertEquals("Omni-guides/Jackify", source.repo)
        assertNull(source.asset)
    }

    @Test fun unpacksThePythonJackifyRunsOnInPlaceOfAnEarlierOne() {
        val root = java.nio.file.Files.createTempDirectory("python").toFile()
        val dir = java.io.File(root, "jackify-python").apply { java.io.File(this, "old").mkdirs() }
        fun archive(entry: String) = java.io.File(root, "python.tar.gz").also { out ->
            org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(java.util.zip.GZIPOutputStream(out.outputStream())).use { tar ->
                val body = "elf".toByteArray()
                tar.putArchiveEntry(org.apache.commons.compress.archivers.tar.TarArchiveEntry(entry).apply { size = body.size.toLong(); mode = 493 })
                tar.write(body)
                tar.closeArchiveEntry()
            }
        }
        assertFalse(JackifyPython.unpack(archive("python/README"), dir))
        assertFalse(JackifyPython.ready(dir))
        assertTrue(java.io.File(dir, "old").isDirectory)
        assertTrue(JackifyPython.unpack(archive("python/bin/python3.12"), dir))
        assertTrue(JackifyPython.ready(dir))
        assertFalse(java.io.File(dir, "old").exists())
        root.deleteRecursively()
    }

    @Test fun startsThroughTheHelperWithTheImportedFolder() {
        assertEquals(listOf(JackifyApp.HELPER, "start", "/opt/appimages/user/jackify"), JackifyApp.startArgv(image(JackifyApp.REPO)))
        assertNull(JackifyApp.startArgv(image(JackifyApp.REPO, dir = "relative")))
    }

    @Test fun opensOnlyOnTheDesktopOrWithNoSessionRunning() {
        assertFalse(JackifyApp.blockedBySession(false, SessionService.MODE_STEAM))
        assertFalse(JackifyApp.blockedBySession(true, SessionService.MODE_DESKTOP))
        assertTrue(JackifyApp.blockedBySession(true, SessionService.MODE_STEAM))
        assertTrue(JackifyApp.blockedBySession(true, SessionService.MODE_RUN))
    }

    @Test fun pickAssetChoosesJackifysAppImage() {
        assertEquals("Jackify.AppImage", UserApps.pickAsset(listOf("SHA256SUMS", "Jackify.AppImage")))
    }

    @Test fun onlyAProtonWithFilesBinWineIsOneJackifyCanUse() {
        val tools = java.nio.file.Files.createTempDirectory("tools").toFile().apply { deleteOnExit() }
        java.io.File(tools, "DroidDeck-Proton 11 ARM64/files/bin-arm64").mkdirs()
        java.io.File(tools, "DroidDeck-Proton 11 ARM64/files/bin-arm64/wine").writeText("")
        assertFalse(JackifyApp.protonIn(listOf(tools, java.io.File(tools, "missing"))))
        java.nio.file.Files.createSymbolicLink(java.io.File(tools, "DroidDeck-Proton 11 ARM64/files/bin").toPath(), java.nio.file.Paths.get("bin-arm64"))
        assertTrue(java.io.File(tools, "DroidDeck-Proton 11 ARM64/files/bin/wine").exists())
        assertFalse(JackifyApp.protonIn(listOf(tools)))
        java.io.File(tools, "DroidDeck-Proton 11 x86-64/files/bin").mkdirs()
        java.nio.file.Files.createSymbolicLink(java.io.File(tools, "DroidDeck-Proton 11 x86-64/files/bin/wine").toPath(), java.nio.file.Paths.get("/usr/lib/droiddeck-sample/wine"))
        assertTrue(JackifyApp.protonIn(listOf(tools)))
    }

    @Test fun jackifyStartsOnlyInTheDesktopOpenOpened() {
        val brought = JackifyApp.Shown.Opened(7L, 7L, "request-1")
        assertEquals(7L, JackifyApp.target(brought, 7L, startedFor = null))
        assertFalse(JackifyApp.lost(brought, 7L, startedFor = null, refused = "request-1"))

        val started = JackifyApp.Shown.Opened(null, 7L, "request-2")
        assertNull(JackifyApp.target(started, 7L, startedFor = null))
        assertNull(JackifyApp.target(started, 7L, startedFor = "request-2"))
        assertFalse(JackifyApp.lost(started, 7L, startedFor = null, refused = null))
        val target = JackifyApp.target(started, 8L, startedFor = "request-2")
        assertEquals(8L, target)
        assertFalse(JackifyApp.lost(started, 8L, startedFor = "request-2", refused = null))
        assertFalse(JackifyApp.closed(target!!, 8L, up = true))
        assertTrue(JackifyApp.closed(target, 8L, up = false))
        assertTrue(JackifyApp.closed(target, 9L, up = true))

        assertTrue(JackifyApp.up(false, SessionPhase.PREPARING))
        assertTrue(JackifyApp.up(true, SessionPhase.READY))
        assertFalse(JackifyApp.up(false, SessionPhase.STOPPING))
        assertFalse(JackifyApp.up(false, SessionPhase.IDLE))
        assertFalse(JackifyApp.up(false, SessionPhase.FAILED))
    }

    @Test fun theDesktopOpenStartedIsFoundAlsoWhenItClosedBeforeTheFirstLook() {
        val opened = JackifyApp.Shown.Opened(null, 7L, "request-7")
        val target = JackifyApp.target(opened, 8L, startedFor = "request-7")
        assertEquals(8L, target)
        assertFalse(JackifyApp.lost(opened, 8L, startedFor = "request-7", refused = null))
        assertTrue(JackifyApp.closed(target!!, 8L, up = false))
    }

    @Test fun aSessionIsToldApartByItsCountNotItsLogFolder() {
        // With logs off, the next desktop can get the same folder name; its count is still a new one.
        val opened = JackifyApp.Shown.Opened(null, 7L, "request-8")
        assertEquals(8L, JackifyApp.target(opened, 8L, startedFor = "request-8"))
    }

    @Test fun jackifyIsNotStartedInASessionAnotherRequestStarted() {
        val opened = JackifyApp.Shown.Opened(null, 7L, "request-3")
        assertNull(JackifyApp.target(opened, 8L, startedFor = null))
        assertTrue(JackifyApp.lost(opened, 8L, startedFor = null, refused = null))
        assertNull(JackifyApp.target(opened, 8L, startedFor = "request-4"))
        assertTrue(JackifyApp.lost(opened, 8L, startedFor = "request-4", refused = null))
    }

    @Test fun openEndsAtOnceWhenDroidDeckTurnsTheDesktopDown() {
        val opened = JackifyApp.Shown.Opened(null, 7L, "request-5")
        assertTrue(JackifyApp.lost(opened, 7L, startedFor = null, refused = "request-5"))
        assertFalse(JackifyApp.lost(opened, 7L, startedFor = null, refused = "request-6"))
        assertFalse(JackifyApp.lost(opened, 7L, startedFor = "request-5", refused = null))
    }

    @Test fun aRequestIsHandedOverOnlyWhileItsSessionIsStillTheOne() {
        val dir = java.nio.file.Files.createTempDirectory("agent").toFile().apply { deleteOnExit() }
        val staged = File(dir, "one.json.tmp").apply { writeText("{}") }
        val published = File(dir, "one.json")
        val refused = runCatching { com.droiddeck.launcher.agent.AgentGuest.handOver(staged, published) { false } }.exceptionOrNull()
        assertEquals("SESSION_CHANGED", (refused as com.droiddeck.launcher.agent.AgentException).code)
        assertFalse(staged.exists())
        assertFalse(published.exists())
        staged.writeText("{}")
        com.droiddeck.launcher.agent.AgentGuest.handOver(staged, published) { true }
        assertTrue(published.isFile)
    }
}
