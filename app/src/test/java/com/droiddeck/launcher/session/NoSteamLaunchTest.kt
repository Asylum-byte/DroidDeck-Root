package com.droiddeck.launcher.session

import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.stores.StoreGameSidecar
import com.droiddeck.launcher.stores.epic.EpicClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class NoSteamLaunchTest {
    @Test fun aSteamGameIsKnownWhileItsWindowOrSteamsIsInFront() {
        assertEquals(367520L, NoSteamLaunch.appInFront(null, emptyList(), 367520))
        assertEquals(367520L, NoSteamLaunch.appInFront("367520", emptyList(), 769))
        assertEquals(620L, NoSteamLaunch.appInFront("367520", emptyList(), 620))
        assertEquals(367520L, NoSteamLaunch.appInFront(null, listOf("--app", "367520"), 0))
        assertEquals(null, NoSteamLaunch.appInFront("17179869184000000", emptyList(), 769))
    }

    private val context get() = RuntimeEnvironment.getApplication()

    @After fun clean() {
        File(context.filesDir, "game-environment.json").delete()
        NoSteamLaunch.names.clear()
    }

    private val steamGame = Library.SteamGame(413150, "Stardew Valley", null, "internal")
    private val shortcut = Library.SteamGame((2733369024L).toInt(), "Hogwarts Legacy", null, Library.ADDED, source = "epic")
    private val launcher = Library.SteamGame(EpicClient.LAUNCHER_APP_ID, Library.EPIC_LAUNCHER_NAME, null, Library.EPIC_LAUNCHER, source = "epic")

    @Test fun eachKindOfGameKeepsTheSettingUnderItsOwnId() {
        assertEquals("413150", NoSteamLaunch.scope(steamGame))
        assertEquals("2733369024", NoSteamLaunch.scope(shortcut))
        assertEquals(EpicClient.shortcutAppId.toString(), NoSteamLaunch.scope(launcher))
        assertNull(NoSteamLaunch.scope(Library.SteamGame(0, "nothing", null, "internal")))
    }

    @Test fun theSettingIsRememberedPerGame() {
        assertFalse(NoSteamLaunch.enabled(context, shortcut))
        GameEnvironmentStore.setGameNoSteam(context, "2733369024", true)
        assertTrue(NoSteamLaunch.enabled(context, shortcut))
        assertTrue(NoSteamLaunch.enabled(context, 2733369024L))
        assertFalse(NoSteamLaunch.enabled(context, steamGame))
        assertFalse(NoSteamLaunch.enabled(context, launcher))
        GameEnvironmentStore.setGameNoSteam(context, EpicClient.shortcutAppId.toString(), true)
        assertTrue(NoSteamLaunch.enabled(context, launcher))
        GameEnvironmentStore.setGameNoSteam(context, "2733369024", false)
        assertFalse(NoSteamLaunch.enabled(context, shortcut))
        assertTrue(GameEnvironment.gameNoSteam(GameEnvironmentStore.read(context), EpicClient.shortcutAppId.toString()))
    }

    @Test fun aMacGameStartsWithoutSteamToo() {
        val folder = java.nio.file.Files.createTempDirectory("mac-game").toFile()
        try {
            StoreGameSidecar(
                com.droiddeck.launcher.stores.Store.GOG, "1", "VirtuaVerse", "VirtuaVerse.app/Contents/MacOS/VirtuaVerse",
                extra = mapOf(StoreGameSidecar.PLATFORM to StoreGameSidecar.MAC),
            ).write(folder)
            val game = Library.SteamGame((2733369024L).toInt(), "VirtuaVerse", null, Library.ADDED, source = "gog", gameFiles = folder)
            assertFalse(NoSteamLaunch.enabled(context, game))
            GameEnvironmentStore.setGameNoSteam(context, "2733369024", true)
            assertTrue(NoSteamLaunch.enabled(context, game))
            val exe = "/mnt/droiddeck/VirtuaVerse/VirtuaVerse.app/Contents/MacOS/VirtuaVerse"
            val added = AddedGames.Game(folder, "VirtuaVerse", File(folder, "VirtuaVerse"), exe, "/mnt/droiddeck/VirtuaVerse", 2733369024L, 0L, emptyList(), source = "gog", mac = true)
            val command = NoSteamLaunch.command(game, added)!!
            assertEquals(NoSteamLaunch.PROTON_RUN, command.program)
            assertEquals(listOf("--app", "2733369024", "--dir", "/mnt/droiddeck/VirtuaVerse", "--", exe), command.args)
        } finally {
            com.droiddeck.launcher.core.FileUtils.delete(folder)
        }
    }

    @Test fun eachGameStartsInItsOwnProtonOrTheLauncherWithoutSteam() {
        val game = AddedGames.Game(
            File("/x/Hogwarts Legacy"), "Hogwarts Legacy", File("/x/Hogwarts Legacy/.droiddeck-launch.bat"),
            "/mnt/droiddeck-sd/Games/Epic/Hogwarts Legacy/.droiddeck-launch.bat", "/mnt/droiddeck-sd/Games/Epic/Hogwarts Legacy",
            2733369024L, 0L, emptyList(), source = "epic", launchOptions = "-windowed",
        )
        val added = NoSteamLaunch.command(shortcut, game)!!
        assertEquals(NoSteamLaunch.PROTON_RUN, added.program)
        assertEquals(
            listOf("--app", "2733369024", "--dir", game.guestDir, "--options", "-windowed", "--", game.guestExe),
            added.args,
        )
        val plain = NoSteamLaunch.addedCommand(AddedGames.Game(game.folder, game.name, game.exe, game.guestExe, game.guestDir, 2733369024L, 0L, emptyList(), source = "gog"))
        assertEquals(listOf("--app", "2733369024", "--dir", game.guestDir, "--", game.guestExe), plain.args)
        assertNull(NoSteamLaunch.command(shortcut, null))
        val steam = NoSteamLaunch.command(steamGame, null)!!
        assertEquals(listOf("--app", "413150"), steam.args)
        val epic = NoSteamLaunch.command(launcher, null)!!
        assertEquals(NoSteamLaunch.EPIC to listOf("run"), epic.program to epic.args)
    }

    @Test fun onlyAnAddedGameStartedFromItsOwnFilesHasItsFolderRead() {
        assertTrue(NoSteamLaunch.needsAddedGame(shortcut))
        assertFalse(NoSteamLaunch.needsAddedGame(Library.SteamGame(shortcut.appId, shortcut.name, null, Library.ADDED, source = com.droiddeck.launcher.stores.Store.BATTLENET.id)))
        assertFalse(NoSteamLaunch.needsAddedGame(steamGame))
        assertFalse(NoSteamLaunch.needsAddedGame(launcher))
    }

    @Test fun anAddedGameOwnedOnSteamUsesItsSteamIdForSettingsAndLaunch() {
        val routed = AddedGames.Game(
            File("/x/Stardew Valley"), "Stardew Valley", File("/x/Stardew Valley/Stardew Valley.exe"),
            "/mnt/droiddeck-sd/Games/Stardew Valley/Stardew Valley.exe", "/mnt/droiddeck-sd/Games/Stardew Valley",
            2733369024L, 413150L, emptyList(), steamAppId = 413150,
        )
        assertEquals(413150L, NoSteamLaunch.settingsId(routed))
        val entry = Library.SteamGame(413150, "Stardew Valley", null, Library.ADDED)
        assertEquals(NoSteamLaunch.settingsId(routed).toString(), NoSteamLaunch.scope(entry))
        val command = NoSteamLaunch.command(entry, routed)!!
        assertEquals(NoSteamLaunch.PROTON_RUN to listOf("--app", "413150"), command.program to command.args)
        val plain = AddedGames.Game(File("/x/a"), "a", File("/x/a/a.exe"), "/g/a.exe", "/g", 2733369024L, 0L, emptyList())
        assertEquals(2733369024L, NoSteamLaunch.settingsId(plain))
    }

    @Test fun aLinuxGameIsNeverStartedThroughProtonWithoutSteam() {
        val linux = AddedGames.Game(
            File("/x/Lin"), "Lin", File("/x/Lin/Lin.x86_64"), "/g/Lin/Lin.x86_64", "/g/Lin", 2733369024L, 0L, emptyList(),
            source = "itch", linux = true,
        )
        assertNull(NoSteamLaunch.command(shortcut, linux))
    }

    @Test fun theRunningSessionIsNamedAfterItsGame() {
        val command = NoSteamLaunch.command(steamGame, null)!!
        assertNull(NoSteamLaunch.nameFor(command.program, command.args))
        NoSteamLaunch.remember(command)
        assertEquals("Stardew Valley", NoSteamLaunch.nameFor(command.program, command.args))
        assertEquals(Library.EPIC_LAUNCHER_NAME, NoSteamLaunch.nameFor(NoSteamLaunch.EPIC, listOf("run")))
        assertNull(NoSteamLaunch.nameFor("/usr/bin/retroarch", emptyList()))
        assertNull(NoSteamLaunch.nameFor(NoSteamLaunch.PROTON_RUN, listOf("/x/a.exe")))
    }

    private fun windowsShortcut(direct: Boolean, prefix: java.io.File? = null) = Library.SteamGame(
        3000000002L.toInt(), "Tool", null, Library.STEAM_SHORTCUT, gameId = (3000000002L shl 32) or 0x02000000L, shortcutDirect = direct, protonPrefix = prefix,
    )

    @Test fun aDirectWindowsShortcutKeepsItsSettingsUnderTheUnsignedId() {
        assertEquals("3000000002", NoSteamLaunch.scope(windowsShortcut(true)))
        assertNull(NoSteamLaunch.scope(windowsShortcut(false)))
    }

    @Test fun aDirectShortcutCommandLeavesTheLaunchOptionsToSteam() {
        val entry = com.droiddeck.launcher.frontend.SteamShortcuts.Entry(
            3000000002L, "Tool", "Z:\\root\\Games\\Tool.exe", "", "", "-windowed", 0L, false, emptySet(), "",
        )
        val exe = File.createTempFile("Tool", ".exe").apply { deleteOnExit() }
        val resolved = com.droiddeck.launcher.frontend.SteamShortcuts.Resolved(entry, exe, exe.parentFile, "/root/Games/Tool.exe", "/root/Games")
        val command = NoSteamLaunch.command(windowsShortcut(true), null, resolved)!!
        assertEquals(NoSteamLaunch.PROTON_RUN, command.program)
        assertEquals(listOf("--app", "3000000002", "--dir", "/root/Games", "--", "/root/Games/Tool.exe"), command.args)
        assertEquals("Tool", command.name)
        NoSteamLaunch.remember(command)
        assertEquals("3000000002", NoSteamLaunch.scopeOf(command.program, command.args))
        assertEquals("Tool", NoSteamLaunch.nameFor(command.program, command.args))
    }

    @Test fun theWindowsDesktopRunsInTheGamesPrefixUnderItsSettings() {
        val desktop = NoSteamLaunch.windowsDesktop(NoSteamLaunch.command(steamGame, null)!!)!!
        assertEquals(listOf("--windows-desktop", "--app", "413150"), desktop.args)
        assertEquals("413150", NoSteamLaunch.scopeOf(desktop.program, desktop.args))
        assertNull(NoSteamLaunch.windowsDesktop(NoSteamLaunch.command(launcher, null)!!))
        assertEquals(
            listOf("--windows-desktop", "--wallpaper", "/w.bmp", "--app", "413150"),
            NoSteamLaunch.windowsDesktop(NoSteamLaunch.command(steamGame, null)!!, "/w.bmp")!!.args,
        )
    }

    @Test fun aProgramStartsOnTheDesktopWithThePhonesFolders() {
        val places = listOf(
            WindowsPlaces.Place("Internal storage", File("/storage/emulated/0"), "/root/Storage"),
            WindowsPlaces.Place("Downloads", File("/storage/emulated/0/Download"), "/root/Storage/Download"),
            WindowsPlaces.Place("SD card", File("/storage/AB-12"), "/storage/AB-12"),
        )
        assertEquals("/root/Storage/Download/setup.exe", WindowsPlaces.inside(File("/storage/emulated/0/Download/setup.exe"), places))
        assertEquals("/storage/AB-12/a/setup.exe", WindowsPlaces.inside(File("/storage/AB-12/a/setup.exe"), places))
        assertNull(WindowsPlaces.inside(File("/storage/AB-123/setup.exe"), places))
        assertEquals(
            listOf("--windows-desktop", "--storage", "SD card=/storage/AB-12", "--run", "/storage/AB-12/setup.exe", "--app", "413150"),
            NoSteamLaunch.windowsDesktop(NoSteamLaunch.command(steamGame, null)!!, places = places.takeLast(1), run = "/storage/AB-12/setup.exe")!!.args,
        )
        val installer = NoSteamLaunch.installerDesktop(3000000001L, "Setup", null, emptyList(), "/x/setup.exe")
        assertEquals("3000000001", NoSteamLaunch.scopeOf(installer.program, installer.args))
        assertTrue(NoSteamLaunch.isWindowsDesktop(installer.program, installer.args))
    }

    @Test fun theDesktopIsSmallEnoughToReadAndWideEnoughForInstallers() {
        for ((screen, desktop) in listOf(
            (1920 to 1080) to (1066 to 600), (1280 to 720) to (1066 to 600), (1240 to 1080) to (800 to 696),
            (1080 to 1920) to (800 to 1422), (854 to 480) to (854 to 480), (640 to 480) to (640 to 480),
        )) assertEquals(desktop, NoSteamLaunch.desktopSize(screen))
        assertTrue(NoSteamLaunch.isWindowsDesktop(NoSteamLaunch.PROTON_RUN, listOf("--windows-desktop", "--app", "5")))
        assertFalse(NoSteamLaunch.isWindowsDesktop(NoSteamLaunch.PROTON_RUN, listOf("--app", "5")))
    }

    @Test fun battleNetAndItsGamesOpenTheirSharedPrefix() {
        val store = com.droiddeck.launcher.stores.Store.BATTLENET.id
        val app = com.droiddeck.launcher.runtime.BattleNet.launcherEntry(true, prefix = context.filesDir)!!
        assertTrue(NoSteamLaunch.hasWindowsDesktop(app))
        val desktop = NoSteamLaunch.windowsDesktop(NoSteamLaunch.command(app, null)!!)!!
        assertEquals(NoSteamLaunch.PROTON_RUN to listOf("--windows-desktop", "--prefix", "2596113170"), desktop.program to desktop.args)
        assertEquals("2596113170", NoSteamLaunch.scopeOf(desktop.program, desktop.args))
        NoSteamLaunch.remember(desktop)
        assertEquals(app.name, NoSteamLaunch.nameFor(desktop.program, desktop.args))
        val played = NoSteamLaunch.Command(NoSteamLaunch.BATTLENET, listOf("launch", "WTCG"), "Hearthstone")
        assertEquals(
            listOf("--windows-desktop", "--prefix", "2596113170", "--dir", "/g/Hearthstone"),
            NoSteamLaunch.windowsDesktop(played, battleNetDir = "/g/Hearthstone")!!.args,
        )
        assertTrue(NoSteamLaunch.hasWindowsDesktop(Library.SteamGame(5, "Hearthstone", null, Library.ADDED, source = store, protonPrefix = context.filesDir)))
    }

    @Test fun onlyAGameWithAPrefixOffersTheWindowsDesktop() {
        assertFalse(NoSteamLaunch.hasWindowsDesktop(steamGame))
        assertTrue(NoSteamLaunch.hasWindowsDesktop(Library.SteamGame(413150, "Stardew Valley", null, "internal", protonPrefix = context.filesDir)))
        assertFalse(NoSteamLaunch.hasWindowsDesktop(
            Library.SteamGame(EpicClient.LAUNCHER_APP_ID, Library.EPIC_LAUNCHER_NAME, null, Library.EPIC_LAUNCHER, source = "epic", protonPrefix = context.filesDir)))
        assertFalse(NoSteamLaunch.hasWindowsDesktop(windowsShortcut(false, context.filesDir)))
    }

    @Test fun aLinuxShortcutHasNoScopeAndNoCommand() {
        assertNull(NoSteamLaunch.scope(windowsShortcut(false)))
        assertNull(NoSteamLaunch.command(windowsShortcut(false), null, null))
    }

    @Test fun windowsGameSessionsAreSteamTheDesktopAndProtonLaunchesFromTheLibrary() {
        assertTrue(NoSteamLaunch.windowsGames(SessionService.MODE_STEAM, null))
        assertTrue(NoSteamLaunch.windowsGames(SessionService.MODE_DESKTOP, null))
        for (program in listOf(NoSteamLaunch.PROTON_RUN, NoSteamLaunch.EPIC, NoSteamLaunch.BATTLENET)) {
            assertTrue(program, NoSteamLaunch.running(SessionService.MODE_RUN, program))
            assertTrue(program, NoSteamLaunch.windowsGames(SessionService.MODE_RUN, program))
        }
    }

    @Test fun otherProgramsAreNotWindowsGameSessions() {
        for (program in listOf("/usr/bin/retroarch", "/usr/local/bin/droiddeck-session", null)) {
            assertFalse("$program", NoSteamLaunch.running(SessionService.MODE_RUN, program))
            assertFalse("$program", NoSteamLaunch.windowsGames(SessionService.MODE_RUN, program))
        }
        assertFalse(NoSteamLaunch.running(SessionService.MODE_STEAM, NoSteamLaunch.PROTON_RUN))
        assertFalse(NoSteamLaunch.running(SessionService.MODE_DESKTOP, null))
    }

    @Test fun aLocalAddedBatchOrCmdGameLaunchesThroughProtonRun() {
        val local = Library.SteamGame((2733369024L).toInt(), "RetroPack", null, Library.ADDED, source = Library.ADDED)
        for (script in listOf("Launch.bat", "Play.cmd")) {
            val added = AddedGames.Game(
                File("/x/RetroPack"), "RetroPack", File("/x/RetroPack/$script"),
                "/root/Storage/Games/RetroPack/$script", "/root/Storage/Games/RetroPack",
                2733369024L, 0L, emptyList(), launchOptions = "-fullscreen",
            )
            val command = NoSteamLaunch.command(local, added)!!
            assertEquals(NoSteamLaunch.PROTON_RUN, command.program)
            assertEquals(
                listOf("--app", "2733369024", "--dir", added.guestDir, "--options", "-fullscreen", "--", added.guestExe),
                command.args,
            )
        }
    }
}
