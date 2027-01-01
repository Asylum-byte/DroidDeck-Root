package com.droiddeck.launcher.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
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

    @Test fun aCopyThatIsNotLookedUpYetLeavesTheChoiceToTheUser() {
        val folder = java.nio.file.Files.createTempDirectory("game").toFile().apply { deleteOnExit() }
        val steam = Library.SteamGame(1145360, "Hades", null, "steam", gameFiles = folder)
        val other = Library.SteamGame(0, "Hades", null, "epic", gameId = 77L, gameFiles = folder)
        ModDownloads.saved = ModDownloads.Saved(java.io.File(folder, "mod.zip"), ModDownloads.From("gamebanana", true, SiteGame("1", "Hades"), "5", "Sample"), "mod.zip")
        ModsView.games["gamebanana:1145360"] = SiteGame("1", "Hades")
        compose.setContent { DroidDeckTheme { androidx.compose.runtime.CompositionLocalProvider(LocalModGames provides listOf(steam, other)) { InstallSaved() } } }
        compose.onNodeWithText("into a game you pick", substring = true).assertExists()
        compose.runOnUiThread { ModsView.games["gamebanana:77"] = null }
        compose.waitForIdle()
        compose.onNodeWithText("mod.zip into Hades", substring = true).assertExists()
        ModsView.games.clear()
    }

    @Test fun versionsOfAModWithOneFileNameAreToldApart() {
        val record = NexusInstaller.Installed(218620L, "", 0, 0, 0, "BeardLib", "BeardLib.zip", "", emptyList(), 1, 0, site = "modworkshop", siteMod = "14924", siteFile = "https://x/2")
        assertTrue(record.holds(218620L, "14924", "BeardLib.zip", "https://x/2"))
        assertFalse(record.holds(218620L, "14924", "BeardLib.zip", "https://x/1"))
        assertFalse(record.copy(complete = false).holds(218620L, "14924", "BeardLib.zip", "https://x/2"))
        assertTrue(record.copy(siteFile = "").holds(218620L, "14924", "BeardLib.zip", "https://x/1"))
    }

    @Test fun theInstallersProgressShowsWithoutASavedDownload() {
        ModsView.installInto = 7L
        compose.setContent { DroidDeckTheme { InstallArea() } }
        compose.waitForIdle()
        compose.onAllNodesWithTag("mods-install-area").assertCountEquals(0)
        compose.runOnUiThread { NexusInstaller.busy = "Installing Sample" }
        compose.waitForIdle()
        compose.onAllNodesWithTag("mods-install-area").assertCountEquals(1)
        compose.onAllNodesWithTag("nexus-status").assertCountEquals(1)
    }
}
