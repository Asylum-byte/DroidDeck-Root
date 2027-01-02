package com.droiddeck.launcher.frontend

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameExePickerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(root: File, path: String, size: Int = 16): File =
        File(root, path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size)) }

    @Test fun recognizesExeBatAndCmdExtensionsOnly() {
        for (name in listOf("Game.exe", "GAME.EXE", "Launch.bat", "START.BAT", "Play.cmd", "Run.CMD")) {
            assertTrue(name, GameExePicker.isLaunchable(name))
        }
        for (name in listOf("Launch.bat", "START.BAT", "Play.cmd", "Run.CMD")) {
            assertTrue(name, GameExePicker.isBatchScript(name))
        }
        assertFalse(GameExePicker.isBatchScript("Game.exe"))
        for (name in listOf("notes.txt", "start.sh", "setup.msi", ".bat", ".cmd", ".exe", "bat", "foo.")) {
            assertFalse(name, GameExePicker.isLaunchable(name))
            assertFalse(name, GameExePicker.isBatchScript(name))
        }
    }

    @Test fun exesAlwaysRankAheadOfBatchScriptsWhileKeepingScriptsSelectable() {
        val game = tmp.newFolder("MyGame")
        file(game, "MyGame.exe")
        file(game, "MyGame.bat")
        file(game, "ModLauncher.cmd")
        val ranking = GameExePicker.rank(game)
        assertEquals(listOf("MyGame.exe", "MyGame.bat", "ModLauncher.cmd"), ranking.exes.map { it.name })
        assertFalse(ranking.uncertain)

        val deepExe = tmp.newFolder("DeepGame")
        file(deepExe, "bin/App.exe")
        file(deepExe, "DeepGame.bat")
        val deepRanking = GameExePicker.rank(deepExe)
        assertEquals(listOf("App.exe", "DeepGame.bat"), deepRanking.exes.map { it.name })
        assertTrue(deepRanking.uncertain)
    }

    @Test fun batchOnlyFolderRanksAndDetectsConfidenceLikeExes() {
        val sure = tmp.newFolder("RetroGame")
        file(sure, "RetroGame.bat")
        file(sure, "tools/extra.cmd")
        val sureRank = GameExePicker.rank(sure)
        assertEquals(listOf("RetroGame.bat", "extra.cmd"), sureRank.exes.map { it.name })
        assertFalse(sureRank.uncertain)

        val unsure = tmp.newFolder("MysteryPack")
        file(unsure, "alpha.bat")
        file(unsure, "beta.cmd")
        val unsureRank = GameExePicker.rank(unsure)
        assertEquals(listOf("alpha.bat", "beta.cmd"), unsureRank.exes.map { it.name })
        assertTrue(unsureRank.uncertain)
    }

    @Test fun hiddenJunkAndSymlinkedBatchScriptsAreIgnored() {
        val elsewhere = tmp.newFolder("Elsewhere")
        val external = file(elsewhere, "External.bat")
        val game = tmp.newFolder("Clean")
        file(game, ".droiddeck-launch.bat")
        file(game, "setup.bat")
        file(game, "unins000.cmd")
        file(game, "install_pspc_sdk_runtime.bat")
        file(game, "config.cmd")
        file(game, "Clean.bat")
        java.nio.file.Files.createSymbolicLink(File(game, "Alias.bat").toPath(), external.toPath())
        assertEquals(listOf("Clean.bat"), GameExePicker.rank(game).exes.map { it.name })
    }

    @Test fun manyJunkBatchScriptsDoNotExhaustExecutableDiscovery() {
        val game = tmp.newFolder("ManyScripts")
        for (i in 0 until 1605) {
            file(game, "install_%04d.bat".format(i))
        }
        file(game, "bin/MyGame.exe")
        val ranking = GameExePicker.rank(game)
        assertEquals(listOf("MyGame.exe"), ranking.exes.map { it.name })
    }

    @Test fun manyJunkScriptsOrExecutablesDoNotStarveValidCandidates() {
        val scriptOnly = tmp.newFolder("ManyJunkScriptsOnly")
        for (i in 0 until 405) {
            file(scriptOnly, "install_%03d.bat".format(i))
        }
        file(scriptOnly, "Play.bat")
        assertEquals(listOf("Play.bat"), GameExePicker.rank(scriptOnly).exes.map { it.name })

        val exeOnly = tmp.newFolder("ManyJunkExes")
        for (i in 0 until 405) {
            file(exeOnly, "install_%03d.exe".format(i))
        }
        file(exeOnly, "MyGame.exe")
        assertEquals(listOf("MyGame.exe"), GameExePicker.rank(exeOnly).exes.map { it.name })
    }
}
