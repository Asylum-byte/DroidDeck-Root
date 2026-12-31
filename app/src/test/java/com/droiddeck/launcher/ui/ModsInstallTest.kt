package com.droiddeck.launcher.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.mods.ModDownloads
import com.droiddeck.launcher.mods.SiteGame
import com.droiddeck.launcher.nexus.NexusInstaller
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModsInstallTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Before @After fun clear() {
        NexusInstaller.busy = null
        NexusInstaller.dismissChoice()
        NexusInstaller.dismissNote()
        ModDownloads.saved = null
        ModsView.installInto = null
        ModsInstalling.clear()
    }

    @Test fun installGoesStraightIntoTheGameOnlyWhenOneInstalledGameIsIt() {
        val saved = ModDownloads.Saved(java.io.File("/sdcard/mod.zip"), ModDownloads.From("gamebanana", true, SiteGame("1", "Hades"), "5", "Sample"), "mod.zip")
        val steam = Library.SteamGame(1145360, "Hades", null, "steam", lastPlayed = 2L)
        val other = Library.SteamGame(0, "Hades", null, "epic", gameId = 77L, lastPlayed = 1L)
        val known = mapOf("gamebanana:1145360" to SiteGame("1", "Hades"), "gamebanana:77" to SiteGame("1", "Hades"))
        assertEquals(steam, downloadedFor(saved, listOf(steam), known::get))
        assertNull(downloadedFor(saved, listOf(steam, other), known::get))
        assertNull(downloadedFor(saved, listOf(steam), emptyMap<String, SiteGame>()::get))
        assertNull(downloadedFor(saved.copy(from = saved.from.copy(game = null)), listOf(steam), known::get))
    }

    @Test fun anInstallGoesOnAndKeepsItsResultWithNothingOnScreen() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val folder = java.nio.file.Files.createTempDirectory("game").toFile().apply { deleteOnExit() }
        val saved = ModDownloads.Saved(java.io.File(folder, "mod.zip"), ModDownloads.From("gamebanana", true, SiteGame("1", "Hades"), "5", "Sample"), "mod.zip")
        val game = Library.SteamGame(1145360, "Hades", null, "steam", gameFiles = folder)
        val answer = java.util.concurrent.CountDownLatch(1)
        // Nothing is composed: the lookup is not tied to a screen, so leaving the section cannot cancel it.
        assertTrue(ModsInstalling.install(context, saved, game) { _, _, _ -> answer.await(10, java.util.concurrent.TimeUnit.SECONDS); com.droiddeck.launcher.nexus.NexusGames.Lookup(null, failed = true) })
        assertEquals(saved.file, ModsInstalling.looking)
        assertFalse(ModsInstalling.install(context, saved, game) { _, _, _ -> error("a second lookup") })
        answer.countDown()
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val until = System.currentTimeMillis() + 10_000
        while (ModsInstalling.looking != null && System.currentTimeMillis() < until) { main.idle(); Thread.sleep(20) }
        assertNull(ModsInstalling.looking)
        assertEquals(saved.file, ModsInstalling.problem?.first)
        assertTrue(ModsInstalling.problem!!.second.contains("Hades"))
    }

    @Test fun theInstallersProgressShowsWithoutASavedDownload() {
        ModsView.installInto = 7L
        compose.setContent { DroidDeckTheme { InstallArea(bounded = true) } }
        compose.waitForIdle()
        compose.onAllNodesWithTag("mods-install-area").assertCountEquals(0)
        compose.runOnUiThread { NexusInstaller.busy = "Installing Sample" }
        compose.waitForIdle()
        compose.onAllNodesWithTag("mods-install-area").assertCountEquals(1)
        compose.onAllNodesWithTag("nexus-status").assertCountEquals(1)
    }
}
