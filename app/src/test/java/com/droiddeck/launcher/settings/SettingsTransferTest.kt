package com.droiddeck.launcher.settings

import android.content.Context
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.gpu.FrameGen
import com.droiddeck.launcher.input.GameInput
import com.droiddeck.launcher.input.InputLibraries
import com.droiddeck.launcher.playback.SoundtrackSettings
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.stores.xbox.XboxCloudSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsTransferTest {
    @get:Rule val folder = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()
    private fun prefs(name: String) = app.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val session get() = prefs("session")

    @Before fun clear() = wipe()

    private fun wipe() {
        (SettingsCatalog.groups.map { it.prefs } + listOf("input-profiles", "xbox_cloud", "settings-copy")).forEach { prefs(it).edit().clear().commit() }
        File(app.filesDir, "game-environment.json").delete()
        File(app.filesDir, "xbox_cloud_settings.json").delete()
    }

    private fun read(text: String, migrations: SettingsMigrations = SettingsMigrations.ALL, version: Int = SettingsFile.VERSION) =
        SettingsFile.read(text, SettingsTransfer.device(), migrations, version) { InputLibraries.usable(app, it) }

    private fun ready(text: String) = (read(text) as SettingsRead.Ready).content

    private fun file(settings: String, device: String = SettingsTransfer.device(), extra: String = "") =
        """{"format":"droiddeck-settings","version":1,"device":"$device","settings":$settings$extra}"""

    @Test fun settingsSurviveAReinstall() {
        SessionPrefs.setTheme(app, "ocean")
        SessionPrefs.setHudOpacity(app, 40)
        SessionPrefs.setLibraryCardLevel(app, 3)
        session.edit().putStringSet("libraryFavorites", setOf("620", "400")).putInt("fpsLimit.steam", 45).commit()
        prefs("soundtrack_settings").edit().putFloat("speed", 1.25f).commit()
        FrameGen.setForGame(app, "620", FrameGen.Mode(FrameGen.ENGINE_LSFG, 3, npu = true))
        GameEnvironmentStore.save(app, GameEnvironment.Config(mapOf("DXVK_HUD" to "fps"), mapOf("620" to mapOf("PROTON_LOG" to "1", "WINEDEBUG" to null))))
        InputLibraries.update(app) { it.copy(games = mapOf("620" to GameInput("Portal 2", deadZone = 12))) }
        val controls = InputLibraries.read(app)
        assertTrue(XboxCloudSettings.save(app, XboxCloudSettings(resolution = "720p", rumble = 30)))

        val text = SettingsTransfer.export(app).toString(2)
        wipe()
        val content = ready(text)
        assertEquals(0, content.notUsable)
        assertEquals(0, content.otherDevice)
        assertTrue(SettingsTransfer.apply(app, content))

        assertEquals("ocean", SessionPrefs.theme(app))
        assertEquals(40, SessionPrefs.hudOpacity(app))
        assertEquals(3, SessionPrefs.libraryCardLevel(app))
        assertEquals(setOf("620", "400"), SessionPrefs.libraryFavorites(app))
        assertEquals(45, SessionPrefs.savedFpsLimit(app, "fpsLimit.steam"))
        assertEquals(1.25f, prefs("soundtrack_settings").getFloat("speed", 0f))
        assertEquals(FrameGen.Mode(FrameGen.ENGINE_LSFG, 3, npu = true), FrameGen.mode(app, "620"))
        val environment = GameEnvironmentStore.read(app)
        assertEquals(mapOf("DXVK_HUD" to "fps"), environment.shared)
        assertEquals(mapOf("PROTON_LOG" to "1", "WINEDEBUG" to null), environment.games["620"])
        assertEquals(controls, InputLibraries.read(app))
        assertEquals("720p", XboxCloudSettings.load(app).resolution)
        assertEquals(30, XboxCloudSettings.load(app).rumble)
    }

    @Test fun accountsFoldersAndPermissionsStayOut() {
        session.edit().putString("romsDir", "/storage/emulated/0/private-roms").putString("linuxDriver", "private-driver").putBoolean("mic", true).commit()
        prefs("power").edit().putBoolean("root.allowed", true).commit()
        prefs("syncthing").edit().putString("gui-password", "private-password").commit()
        prefs("stores.epic").edit().putString("token", "private-token").commit()
        val text = SettingsTransfer.export(app).toString()
        assertFalse(text, "private" in text || "root.allowed" in text || "\"mic\"" in text)
    }

    @Test fun aFileCannotSetWhatIsNotExported() {
        val content = ready(file("""{"power":{"root.allowed":true},"agent":{"commands":true},"session":{"romsDir":"/x","theme":"ocean"}}"""))
        assertEquals(3, content.notUsable)
        SettingsTransfer.apply(app, content)
        assertFalse(prefs("power").contains("root.allowed"))
        assertFalse(prefs("agent").contains("commands"))
        assertFalse(session.contains("romsDir"))
        assertEquals("ocean", SessionPrefs.theme(app))
    }

    @Test fun unknownAndUnusableEntriesAreSkipped() {
        val content = ready(
            file(
                """{"session":{"fromTheFuture":{"a":[1]},"hudFps":"yes","hudOpacity":40.5,"backDoubleTapMs":99999999999,"libraryFavorites":["1",2],
                    "theme":null,"libraryCardLevel":1},"newGroup":{"a":1,"b":2},"language":7}""",
                extra = ""","somethingNew":{"x":1},"gameEnvironment":{"version":9,"shared":{"GOOD":"1","bad name":"1"},"games":{"620":{"A":"1"},"x":{}}}""",
            ),
        )
        assertEquals(6 + 2 + 1 + 2, content.notUsable)
        assertEquals(mapOf<String, Any>("libraryCardLevel" to 1), content.values.values.single())
        assertEquals(GameEnvironment.Config(mapOf("GOOD" to "1"), mapOf("620" to mapOf("A" to "1"))), content.environment)
    }

    @Test fun deviceSettingsNeedTheSameModel() {
        val settings = """{"session":{"theme":"ocean","fpsLimit.steam":30},"power":{"menus":true}}"""
        val other = ready(file(settings, device = "Other Handheld"))
        assertEquals(2, other.otherDevice)
        assertEquals(1, other.size)
        assertEquals(3, ready(file(settings)).size)
    }

    @Test fun whatTheFileDoesNotHaveStaysAsItIs() {
        SessionPrefs.setHudOpacity(app, 40)
        GameEnvironmentStore.save(app, GameEnvironment.Config(mapOf("KEEP" to "1", "SAME" to "old"), mapOf("400" to mapOf("A" to "1"))))
        SettingsTransfer.apply(app, ready(file("""{"session":{"theme":"ocean"}}""", extra = ""","gameEnvironment":{"shared":{"SAME":"new"}}""")))
        assertEquals(40, SessionPrefs.hudOpacity(app))
        assertEquals("ocean", SessionPrefs.theme(app))
        val environment = GameEnvironmentStore.read(app)
        assertEquals(mapOf("KEEP" to "1", "SAME" to "new"), environment.shared)
        assertEquals(mapOf("A" to "1"), environment.games["400"])
    }

    @Test fun otherFilesAreRefused() {
        listOf("", "[]", "{}", "not json", """{"format":"something","version":1}""", """{"format":"droiddeck-settings"}""", "[".repeat(200_000)).forEach {
            assertSame(it.take(40), SettingsRead.NotSettings, read(it))
        }
    }

    @Test fun aLaterVersionIsReadUnlessItSaysItCannotBe() {
        fun later(readable: String) = """{"format":"droiddeck-settings","version":7$readable,"settings":{"session":{"theme":"ocean","newName":1}}}"""
        val content = (read(later(""","readableFrom":1""")) as SettingsRead.Ready).content
        assertEquals(1, content.size)
        assertEquals(1, content.notUsable)
        assertSame(SettingsRead.TooNew, read(later(""","readableFrom":2""")))
        assertSame(SettingsRead.TooNew, read(later("")))
    }

    @Test fun earlierVersionsAreBroughtUpToDateStepByStep() {
        val migrations = SettingsMigrations(
            mapOf(
                1 to { SettingsMigrations.move(it, "session", "oldTheme", toKey = "middleTheme") },
                2 to {
                    SettingsMigrations.move(it, "session", "middleTheme", toKey = "theme") { old -> if (old == "sea") "ocean" else old }
                    SettingsMigrations.move(it, "session", "swipe", toGroup = "appearance", toKey = "page-swipe")
                    SettingsMigrations.drop(it, "session", "gone")
                },
            ),
        )
        val content = (read(file("""{"session":{"oldTheme":"sea","swipe":false,"gone":1}}"""), migrations, version = 3) as SettingsRead.Ready).content
        assertEquals(0, content.notUsable)
        assertEquals(mapOf("session" to mapOf("theme" to "ocean"), "appearance" to mapOf("page-swipe" to false)), content.values.mapKeys { it.key.name })

        val both = (read(file("""{"session":{"middleTheme":"sea","theme":"graphite"}}"""), migrations, version = 3) as SettingsRead.Ready).content
        assertEquals(mapOf<String, Any>("theme" to "graphite"), both.values.values.single())
    }

    @Test fun aControllerLibraryThatCannotBeReadLeavesTheOldOne() {
        InputLibraries.update(app) { it.copy(games = mapOf("620" to GameInput("Portal 2", deadZone = 12))) }
        val before = InputLibraries.read(app)
        for (controls in listOf("""{"version":19,"layouts":"broken"}""", """{"version":900}""", "{}", "7")) {
            val content = ready(file("{}", extra = ""","controls":$controls"""))
            assertEquals(controls, 0, content.size)
            assertEquals(controls, 1, content.notUsable)
            assertTrue(SettingsTransfer.apply(app, content))
        }
        assertEquals(before, InputLibraries.read(app))
    }

    @Test fun partsOfTheWrongTypeAreCounted() {
        assertEquals(3, ready(file("{}", extra = ""","gameEnvironment":{"shared":[],"games":{"620":7,"400":{"A":1}}}""")).notUsable)
        assertEquals(1, ready(file("{}", extra = ""","gameEnvironment":"none"""")).notUsable)
        assertEquals(1, ready(file("[]")).notUsable)
    }

    @Test fun partOfTheXboxSettingsLeavesTheRest() {
        assertTrue(XboxCloudSettings.save(app, XboxCloudSettings(resolution = "720p", rumble = 30)))
        val content = ready(file("{}", extra = ""","xboxCloud":{"volume":150,"gamma":1.2,"rumble":900,"resolution":"8k","codec":5,"gone":true,"sharpen":"NaN"}"""))
        assertEquals(setOf("volume", "gamma"), content.xboxCloud.keys)
        assertEquals(5, content.notUsable)
        assertEquals(1, ready(file("{}", extra = ""","xboxCloud":{"gamma":"NaN"}""")).notUsable)
        assertTrue(SettingsTransfer.apply(app, content))
        assertEquals(XboxCloudSettings(resolution = "720p", rumble = 30, volume = 150, gamma = 1.2f), XboxCloudSettings.load(app))
    }

    @Test fun controlsFromBeforeTheLibraryAreExported() {
        prefs("controller").edit().putBoolean("selectSteam", true).commit()
        assertFalse(prefs("input-profiles").contains("library"))
        val text = SettingsTransfer.export(app).toString()
        val before = InputLibraries.read(app)
        wipe()
        assertFalse("the migrated controls differ from the defaults", InputLibraries.read(app) == before)
        assertTrue(SettingsTransfer.apply(app, ready(text)))
        assertEquals(before, InputLibraries.read(app))
    }

    @Test fun controllerLayoutsTheFileLacksStay() {
        fun add(id: String, name: String) = InputLibraries.update(app) {
            it.copy(
                profiles = it.profiles + it.profiles.first().copy(id = "profile-$id", name = name),
                layouts = it.layouts + it.layouts.first().derived("layout-$id", name),
                games = it.games + (id to GameInput(name, deadZone = 12)),
            )
        }
        add("both", "From the file")
        val text = SettingsTransfer.export(app).toString()
        wipe()
        add("both", "From the device")
        add("mine", "Mine")
        assertTrue(SettingsTransfer.apply(app, ready(text)))
        val library = InputLibraries.read(app)
        assertEquals(listOf("From the file", "Mine"), library.profiles.filter { it.id.startsWith("profile-") }.map { it.name })
        assertEquals(listOf("From the file", "Mine"), library.layouts.filter { it.id.startsWith("layout-") }.map { it.name })
        assertEquals(mapOf("both" to "From the file", "mine" to "Mine"), library.games.mapValues { it.value.name })
        assertFalse(InputLibraries.hasLibraryRecovery(app))
    }

    @Test fun tooManyControllerLayoutsLeaveARecoveryCopy() {
        fun fill(prefix: String) = InputLibraries.update(app) { library ->
            library.copy(profiles = library.profiles + (1..40).map { library.profiles.first().copy(id = "$prefix$it", name = "$prefix$it") })
        }
        fill("file")
        val saved = InputLibraries.read(app)
        val text = SettingsTransfer.export(app).toString()
        wipe()
        fill("mine")
        assertTrue(SettingsTransfer.apply(app, ready(text)))
        assertEquals(saved, InputLibraries.read(app))
        assertTrue(InputLibraries.hasLibraryRecovery(app))
    }

    @Test fun controlsThisVersionCannotReadAreKept() {
        val text = SettingsTransfer.export(app).toString()
        val newer = """{"version":900,"layouts":"later"}"""
        prefs("input-profiles").edit().putString("library", newer).commit()
        assertTrue(SettingsTransfer.apply(app, ready(text)))
        val stored = prefs("input-profiles").all
        assertFalse(stored["library"] == newer)
        assertEquals(listOf<Any?>(newer), stored.filterKeys { it.startsWith("library-recovery.") }.values.toList())
    }

    @Test fun anEditOfACopyThatWasNotRecordedIsOffered() {
        val copy = File(folder.root, "DroidDeck/settings.json")
        SessionPrefs.setTheme(app, "ocean")
        assertNull(SettingsCopy.refresh(app, copy))
        prefs("settings-copy").edit().remove("written").remove("settings").remove("state").commit()
        copy.writeText(copy.readText().replace("ocean", "graphite"))
        assertEquals("graphite", requireNotNull(SettingsCopy.refresh(app, copy)).values.values.single()["theme"])
    }

    @Test fun anEarlierVariableNameReplacesTheCurrentOne() {
        fun shared(values: String) = ready(file("{}", extra = ""","gameEnvironment":{"shared":$values}""")).environment.shared
        assertEquals(mapOf("DD_SYNC" to "1"), shared("""{"BL_SYNC":"1"}"""))
        assertEquals(mapOf("DD_SYNC" to "0"), shared("""{"BL_SYNC":"1","DD_SYNC":"0"}"""))
    }

    @Test fun settingsStoredAsTextKeepTheirType() {
        session.edit().putString("hudOpacity", "40").putString("hudFps", "false").commit()
        val stored = SettingsTransfer.export(app).getJSONObject("settings").getJSONObject("session")
        assertEquals(40, stored.get("hudOpacity"))
        assertEquals(false, stored.get("hudFps"))
    }

    @Test fun theCopyFollowsTheSettings() {
        val copy = File(folder.root, "DroidDeck/settings.json")
        assertNull(SettingsCopy.refresh(app, copy))
        val first = copy.readText()
        assertNull(SettingsCopy.refresh(app, copy))
        assertEquals("nothing changed, so the file is not written again", first, copy.readText())
        SessionPrefs.setTheme(app, "ocean")
        assertNull(SettingsCopy.refresh(app, copy))
        assertEquals("ocean", JSONObject(copy.readText()).getJSONObject("settings").getJSONObject("session").getString("theme"))
        assertEquals(listOf("settings.json"), copy.parentFile!!.list()!!.toList())
    }

    @Test fun aFreshInstallDoesNotWriteOverTheEarlierCopy() {
        val copy = File(folder.root, "DroidDeck/settings.json")
        SessionPrefs.setTheme(app, "ocean")
        SettingsCopy.refresh(app, copy)
        val earlier = copy.readText()
        wipe()

        val found = requireNotNull(SettingsCopy.refresh(app, copy))
        assertEquals(earlier, copy.readText())
        assertEquals("still waiting for an answer", found.install, SettingsCopy.refresh(app, copy)?.install)

        SettingsTransfer.apply(app, found)
        SettingsCopy.settle(app, copy)
        assertEquals("ocean", SessionPrefs.theme(app))
        assertEquals(earlier, File(copy.parentFile, "settings.previous.json").readText())
        assertNull(SettingsCopy.refresh(app, copy))
    }

    @Test fun anEditedCopyIsOfferedRatherThanWrittenOver() {
        val copy = File(folder.root, "DroidDeck/settings.json")
        SessionPrefs.setTheme(app, "ocean")
        assertNull(SettingsCopy.refresh(app, copy))
        val edited = copy.readText().replace("ocean", "graphite")
        copy.writeText(edited)
        SessionPrefs.setHudOpacity(app, 40)

        val found = requireNotNull(SettingsCopy.refresh(app, copy))
        assertEquals(edited, copy.readText())
        SettingsTransfer.apply(app, found)
        SettingsCopy.settle(app, copy)
        assertEquals("graphite", SessionPrefs.theme(app))
        assertEquals(40, SessionPrefs.hudOpacity(app))
        assertNull(SettingsCopy.refresh(app, copy))
    }

    @Test fun theDialogCountsAddUp() {
        val content = ready(file("""{"session":{"hud":true,"hudDeck":false,"steamUiLite":"on","theme":4}}"""))
        assertEquals(3, content.size)
        assertEquals(1, content.notUsable)
    }

    @Test fun aCopyFromALaterVersionIsLeftAlone() {
        val later = """{"format":"droiddeck-settings","version":9,"readableFrom":9,"settings":{}}"""
        val copy = File(folder.root, "DroidDeck/settings.json").apply { parentFile!!.mkdirs(); writeText(later) }
        assertNull(SettingsCopy.refresh(app, copy))
        assertEquals(later, copy.readText())
        assertEquals(listOf("settings.json"), copy.parentFile!!.list()!!.toList())
    }

    @Test fun anEditMadeWhileTheCopyIsWrittenIsKept() {
        val copy = File(folder.root, "DroidDeck/settings.json")
        assertNull(SettingsCopy.refresh(app, copy))
        val seen = copy.readText()
        copy.writeText("edited meanwhile")
        SettingsCopy.write(app, copy, SettingsTransfer.export(app), seen)
        assertEquals("edited meanwhile", File(copy.parentFile, "settings.previous.json").readText())
        assertEquals(setOf("settings.json", "settings.previous.json"), copy.parentFile!!.list()!!.toSet())
    }

    @Test fun aCopyThatCannotBeReadIsKeptAside() {
        val copy = File(folder.root, "DroidDeck/settings.json").apply { parentFile!!.mkdirs(); writeText("{ my notes") }
        assertNull(SettingsCopy.refresh(app, copy))
        assertEquals("{ my notes", File(copy.parentFile, "settings.previous.json").readText())
        assertTrue(read(copy.readText()) is SettingsRead.Ready)
    }

    @Test fun earlierNamesAreExportedAsTheCurrentOnes() {
        session.edit().putBoolean("dualScreenLauncher", false).putBoolean("runSteamAtStartup", true).putBoolean("launcherFullscreen", false)
            .putString("picturePosition", "left").putString("secondScreenPanel", "dashboard").commit()
        fun effective() = listOf(
            SessionPrefs.dualScreenMode(app), SessionPrefs.dualScreenSessionMode(app), SessionPrefs.startupSession(app), SessionPrefs.launcherFullscreenMode(app),
            SessionPrefs.picturePosition(app, true), SessionPrefs.picturePosition(app, false), SessionPrefs.secondScreenPanel(app, false),
        )
        val before = effective()
        val stored = SettingsTransfer.export(app).getJSONObject("settings").getJSONObject("session")
        assertEquals(before, effective())
        assertEquals("steam", stored.getString("startupSession"))
        assertEquals("dashboard", stored.getString("secondScreenPanel.game"))
        assertFalse(stored.has("runSteamAtStartup") || stored.has("dualScreenLauncher") || session.contains("picturePosition"))
    }

    @Test fun anEarlierNameOnTheDeviceGivesWayToTheFile() {
        session.edit().putBoolean("dualScreenLauncher", false).commit()
        val sessions = SessionPrefs.dualScreenSessionMode(app)
        assertTrue(SettingsTransfer.apply(app, ready(file("""{"session":{"dualScreenMode":"auto"}}"""))))
        assertEquals("auto", SessionPrefs.dualScreenMode(app))
        assertEquals("a choice the file does not have stays", sessions, SessionPrefs.dualScreenSessionMode(app))
    }

    @Test fun theLauncherScreenModeLeavesTheSessionsAlone() {
        val sessions = SessionPrefs.dualScreenSessionMode(app)
        assertTrue(SettingsTransfer.apply(app, ready(file("""{"session":{"dualScreenMode":"off"}}"""))))
        assertEquals("off", SessionPrefs.dualScreenMode(app))
        assertEquals(sessions, SessionPrefs.dualScreenSessionMode(app))
        assertTrue(SettingsTransfer.apply(app, ready(file("""{"session":{"dualScreenMode":"auto","dualScreenSessionMode":"off"}}"""))))
        assertEquals("off", SessionPrefs.dualScreenSessionMode(app))
    }

    @Test fun theEarlierDownloadPolicyGivesWayToTheFile() {
        session.edit().putString("suspendPolicy.steam", "downloads").commit()
        assertTrue(SessionPrefs.steamDownloadsInBackground(app))
        assertTrue(SettingsTransfer.apply(app, ready(file("""{"session":{"steamDownloadsInBackground":false}}"""))))
        assertFalse(SessionPrefs.steamDownloadsInBackground(app))
    }

    @Test fun anImportedShaderChoiceWaitsForSteam() {
        val config = File(SessionPrefs.steamRoot(app, SessionPrefs.steamClientArch(app)), "config/config.vdf").apply { parentFile!!.mkdirs(); writeText("") }
        val applied = File(com.droiddeck.launcher.runtime.LinuxRuntime.rootDir(app), "root/.dd-shader-precache-applied").apply { parentFile!!.mkdirs(); writeText("0") }
        try {
            assertTrue(SettingsTransfer.apply(app, ready(file("""{"session":{"shaderPrecache":false}}"""))))
            assertEquals(false, SessionPrefs.pendingShaderPrecache(app))
        } finally {
            config.delete()
            applied.delete()
        }
    }

    @Test fun aCopyLeftHalfReplacedIsFoundAgain() {
        val copy = File(folder.root, "DroidDeck/settings.json")
        SessionPrefs.setTheme(app, "ocean")
        assertNull(SettingsCopy.refresh(app, copy))
        assertTrue(copy.renameTo(File(copy.parentFile, "settings.json.old")))
        wipe()
        assertEquals("ocean", requireNotNull(SettingsCopy.refresh(app, copy)).values.values.single()["theme"])
        assertEquals(listOf("settings.json"), copy.parentFile!!.list()!!.toList())
    }

    @Test fun aWaitingCopyIsOfferedAgainUntilItChanges() {
        val copy = File(folder.root, "DroidDeck/settings.json")
        SessionPrefs.setTheme(app, "ocean")
        assertNull(SettingsCopy.refresh(app, copy))
        wipe()
        val first = requireNotNull(SettingsCopy.refresh(app, copy))
        assertSame("read once while nothing changes", first, SettingsCopy.refresh(app, copy))
        copy.writeText(copy.readText().replace("ocean", "graphite"))
        assertEquals("graphite", requireNotNull(SettingsCopy.refresh(app, copy)).values.values.single()["theme"])
    }

    @Test fun shaderPrecachingIsExportedFromSteamOnceApplied() {
        fun exported() = SettingsTransfer.export(app).getJSONObject("settings").optJSONObject("session")?.opt("shaderPrecache")
        assertNull(exported())
        val config = File(SessionPrefs.steamRoot(app, SessionPrefs.steamClientArch(app)), "config/config.vdf").apply { parentFile!!.mkdirs() }
        try {
            config.writeText(
                """"InstallConfigStore" { "Software" { "Valve" { "Steam" { "ShaderCacheManager" { "DisableShaderCache" "1" } } } } }""",
            )
            assertEquals(false, exported())
            SessionPrefs.setShaderPrecache(app, true)
            assertEquals(true, exported())
        } finally {
            config.delete()
        }
    }

    @Test fun listsAreSortedSoThatFilesCompare() {
        session.edit().putStringSet("libraryHidden", linkedSetOf("9", "10", "2")).commit()
        val stored = SettingsTransfer.export(app).getJSONObject("settings").getJSONObject("session").get("libraryHidden") as JSONArray
        assertEquals("""["10","2","9"]""", stored.toString())
    }
}
