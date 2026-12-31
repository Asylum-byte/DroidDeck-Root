package com.droiddeck.launcher.runtime

import com.droiddeck.launcher.session.SessionService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JackifyAppTest {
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
        java.io.File(tools, "DroidDeck-Proton 11 x86-64/files/bin").mkdirs()
        java.nio.file.Files.createSymbolicLink(java.io.File(tools, "DroidDeck-Proton 11 x86-64/files/bin/wine").toPath(), java.nio.file.Paths.get("/usr/lib/droiddeck-sample/wine"))
        assertTrue(JackifyApp.protonIn(listOf(tools)))
    }
}
