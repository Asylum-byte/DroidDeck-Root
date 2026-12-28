package com.droiddeck.launcher.stores.rockstar

import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.stores.StoreGameSidecar
import com.droiddeck.launcher.stores.CredentialCipher
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreAccounts
import com.droiddeck.launcher.stores.StoreLaunchRequests
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class RockstarTest {
    @Test fun sdkTicketExportsOnlyTheShortLivedServerResponse() {
        val root = RockstarRos.parse("""<Response><Status>1</Status><Result><Ticket>opaque-game-ticket</Ticket><PlayerAccountId>456</PlayerAccountId><SessionKey>session-key</SessionKey><SessionTicket>session-ticket</SessionTicket><Services Count="1"><Service Name="game"><Hosts Count="1"><Host>example.invalid</Host></Hosts></Service><ScAuthToken>service-refresh-secret</ScAuthToken></Services><ScAuthToken>refresh-secret</ScAuthToken><RockstarAccount><RockstarId>123</RockstarId><Nickname>Player</Nickname><Email>player@example.invalid</Email><ScAuthToken>nested-refresh-secret</ScAuthToken></RockstarAccount></Result></Response>""")
        val sdk = RockstarRos.parse(RockstarAuth.sdkTicket(root))
        assertEquals("opaque-game-ticket", RockstarRos.text(sdk, "Ticket"))
        assertEquals("session-key", RockstarRos.text(sdk, "SessionKey"))
        assertEquals("123", RockstarRos.text(sdk, "RockstarId"))
        assertEquals("456", RockstarRos.text(sdk, "PlayerAccountId"))
        assertEquals("1", RockstarRos.first(sdk, "Services")?.getAttribute("Count"))
        assertEquals("example.invalid", RockstarRos.text(sdk, "Host"))
        assertNull(RockstarRos.first(sdk, "ScAuthToken"))
        assertFalse(RockstarAuth.sdkTicket(root).contains("refresh-secret"))
    }

    @Test fun sdkTitleStateRequiresAnOwnedPackageInsteadOfCatalogVisibility() {
        val visible = RockstarApp("1", "future_title", "123", emptyList())
        val featured = RockstarAccountApps(listOf(visible), listOf(RockstarPackage("future_title", true)))
        assertFalse(RockstarLibrary.owns(featured, 123, "future_title"))
        val owned = RockstarAccountApps(listOf(visible), listOf(RockstarPackage("future_title", false)))
        assertTrue(RockstarLibrary.owns(owned, 123, "future_title"))
        assertFalse(RockstarLibrary.owns(owned, 124, "other_title"))
    }

    @Test fun directLaunchPreservesArgumentsThroughTheWindowsBatchInterpreter() {
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '\\')
        val root = java.nio.file.Files.createTempDirectory("rockstar-batch").toFile()
        try {
            java.io.File(System.getenv("SystemRoot"), "System32/cscript.exe").copyTo(java.io.File(root, "Game.exe"))
            java.io.File(root, "probe.vbs").writeText("""
                Set output = CreateObject("Scripting.FileSystemObject").CreateTextFile("args.txt", True)
                For Each arg In WScript.Arguments
                    output.WriteLine(arg)
                Next
                output.Close
            """.trimIndent())
            val args = listOf("", "&literal", "one argument", "%PATH%", "!PATH!", "^&|<>()")
            val game = com.droiddeck.launcher.stores.StoreGameSidecar(com.droiddeck.launcher.stores.Store.ROCKSTAR,
                "future_title", "Game", "Game.exe", args = listOf("//nologo", "probe.vbs") + args)
            com.droiddeck.launcher.stores.StoreLaunch.writeLauncher(root, game)
            val process = ProcessBuilder("cmd.exe", "/d", "/c", java.io.File(root, com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER).path)
                .directory(root).redirectErrorStream(true).start()
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(process.inputStream.bufferedReader().readText(), 0, process.exitValue())
            assertEquals(args, java.io.File(root, "args.txt").readLines())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun launcherAdoptionDoesNotFollowSymbolicLinks() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-launch-link").toFile()
        val outside = java.io.File.createTempFile("rockstar-keep", ".txt").apply { writeText("keep") }
        val link = java.io.File(folder, com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER)
        try {
            try {
                java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
            } catch (e: java.nio.file.FileSystemException) {
                org.junit.Assume.assumeNoException(e)
            }
            java.io.File(folder, "gta3.exe").writeText("game")
            val game = com.droiddeck.launcher.stores.StoreGameSidecar(com.droiddeck.launcher.stores.Store.ROCKSTAR, "gta3", "GTA III", "gta3.exe", launcher = com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER)
            assertNull(com.droiddeck.launcher.stores.StoreLaunch.adopt(folder, game).launcher)
            assertNull(com.droiddeck.launcher.stores.StoreLaunch.writeLauncher(folder, game).launcher)
            assertEquals("keep", outside.readText())
            assertTrue(java.nio.file.Files.isSymbolicLink(link.toPath()))
        } finally {
            java.nio.file.Files.deleteIfExists(link.toPath())
            folder.deleteRecursively()
            outside.delete()
        }
    }

    @Test fun resumeHashingStopsWhenCancelled() {
        val file = java.io.File.createTempFile("rockstar-hash", ".bin")
        try {
            val bytes = ByteArray(1024 * 1024)
            file.writeBytes(bytes)
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val chunk = RockstarChunk("1", "1", hash, 0, bytes.size.toLong())
            var checks = 0
            assertFalse(RockstarManifest.verified(file, chunk) { ++checks >= 3 })
            assertEquals(3, checks)
            assertTrue(RockstarManifest.verified(file, chunk))
        } finally {
            file.delete()
        }
    }

    @Test fun otherRockstarGamesRegisterAndLaunchTheirInstalledExecutable() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.droiddeck.launcher.session.SessionPrefs.setGameStorage(app, com.droiddeck.launcher.session.SessionPrefs.GAME_STORAGE_OFF, "")
        val folder = java.io.File(com.droiddeck.launcher.stores.StoreInstallRoot.storeDir(com.droiddeck.launcher.stores.StoreInstallRoot.installRoot(app), com.droiddeck.launcher.stores.Store.ROCKSTAR), "RDR2").apply { mkdirs() }
        try {
            val game = com.droiddeck.launcher.stores.StoreGameSidecar(com.droiddeck.launcher.stores.Store.ROCKSTAR, "rdr2", "RDR2", "RDR2.exe")
            java.io.File(folder, game.exe).writeText("installed game")
            val script = java.io.File(folder, com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER)
            script.writeText("old launcher")
            val finished = com.droiddeck.launcher.stores.StoreLaunch.writeLauncher(folder, game)
            finished.write(folder)
            assertFalse(RockstarLaunch.usesClassicLauncher(game.id))
            assertEquals(com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER, finished.launcher)
            assertTrue(script.readText().contains("\"%~dp0RDR2.exe\""))
            assertTrue(script.readText().contains("if not exist \"C:\\Program Files\\Rockstar Games\\Launcher\\launch.json\" goto direct"))
            assertTrue(java.io.File(folder, game.exe).isFile)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun otherRockstarGamesCanRegisterShortcuts() {
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '/')
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.droiddeck.launcher.session.SessionPrefs.setGameStorage(app, com.droiddeck.launcher.session.SessionPrefs.GAME_STORAGE_OFF, "")
        val folder = java.io.File(com.droiddeck.launcher.stores.StoreInstallRoot.storeDir(com.droiddeck.launcher.stores.StoreInstallRoot.installRoot(app), com.droiddeck.launcher.stores.Store.ROCKSTAR), "RDR2").apply { mkdirs() }
        try {
            java.io.File(folder, "RDR2.exe").writeText("installed game")
            com.droiddeck.launcher.stores.StoreGameSidecar(com.droiddeck.launcher.stores.Store.ROCKSTAR, "rdr2", "RDR2", "RDR2.exe").write(folder)
            val game = com.droiddeck.launcher.frontend.AddedGames.single(app, folder.path)
            assertTrue(game != null)
            assertTrue(game!!.guestExe.endsWith("/" + com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun existingRockstarLaunchScriptsAreRefreshed() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-launch").toFile()
        try {
            java.io.File(folder, "gta3.exe").writeBytes(byteArrayOf(1))
            val game = com.droiddeck.launcher.stores.StoreGameSidecar(com.droiddeck.launcher.stores.Store.ROCKSTAR, "gta3", "GTA III", "gta3.exe", launcher = com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER)
            val script = java.io.File(folder, com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER)
            script.writeText("old launch script")
            com.droiddeck.launcher.stores.StoreLaunch.adopt(folder, game)
            assertTrue(script.readText().contains("Rockstar Games\\Launcher\\Launcher.exe"))
            assertFalse(script.readText().contains("old launch script"))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    @Config(sdk = [28])
    fun classicLaunchDefaultsAreSetBeforeWineAndKeepExplicitSettings() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val explicit = com.droiddeck.launcher.core.GameEnvironment.Config(games = mapOf(
            "100" to mapOf("FEX_X87REDUCEDPRECISION" to "1"),
            "104" to mapOf("PROTON_USE_WINED3D" to "0"),
        ))
        com.droiddeck.launcher.session.GameEnvironmentStore.save(app, explicit)
        RockstarLaunch.applyDefaults(app, "gta3", 100)
        RockstarLaunch.applyDefaults(app, "gta3", 101)
        RockstarLaunch.applyDefaults(app, "gtasa", 102)
        RockstarLaunch.applyDefaults(app, "gtavc", 103)
        RockstarLaunch.applyDefaults(app, "gtasa", 104)
        val config = com.droiddeck.launcher.session.GameEnvironmentStore.read(app)
        assertEquals("1", config.games["100"]?.get("FEX_X87REDUCEDPRECISION"))
        assertEquals("0", config.games["101"]?.get("FEX_X87REDUCEDPRECISION"))
        assertEquals(mapOf("PROTON_USE_WINED3D" to "1"), config.games["102"])
        assertEquals("0", config.games["104"]?.get("PROTON_USE_WINED3D"))
        assertFalse(config.games.containsKey("103"))
    }

    @Test fun classicTitlesUseTheirObservedPipeNames() {
        assertEquals(mapOf("gta3" to "GTA3_Pipe", "gtavc" to "GTA-VC_Pipe", "gtasa" to "GTA_SA_Pipe", "gta4" to "GTAIV_Pipe", "lanoire" to "LANOIRE_Pipe"), RockstarLaunch.pipes)
        for (id in RockstarLaunch.pipes.keys) assertTrue(RockstarLaunch.usesClassicLauncher(id))
    }

    @Test fun signingOutClearsOwnedShelfCards() {
        val store = com.droiddeck.launcher.stores.Store.ROCKSTAR
        com.droiddeck.launcher.stores.StoresState.library[store] = emptyList()
        com.droiddeck.launcher.stores.StoresState.shelves[store] = com.droiddeck.launcher.stores.StoreShelves()
        RockstarLibrary.reset()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertFalse(com.droiddeck.launcher.stores.StoresState.library.containsKey(store))
        assertFalse(com.droiddeck.launcher.stores.StoresState.shelves.containsKey(store))
    }

    @Test fun resumedChunksMustStillMatchTheirFiles() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-resume").toFile()
        try {
            val file = java.io.File(folder, "game.bin")
            val bytes = "verified chunk".toByteArray()
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val chunk = RockstarChunk("1", "2", hash, 2, bytes.size.toLong())
            assertFalse(RockstarManifest.verified(file, chunk))
            file.writeBytes(byteArrayOf(0, 0) + bytes)
            assertTrue(RockstarManifest.verified(file, chunk))
            java.io.RandomAccessFile(file, "rw").use { it.setLength(4) }
            assertFalse(RockstarManifest.verified(file, chunk))
            file.writeBytes(ByteArray(bytes.size + 2))
            assertFalse(RockstarManifest.verified(file, chunk))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun manifestWritesRejectSymbolicLinks() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-path").toFile()
        val outside = java.nio.file.Files.createTempDirectory("rockstar-outside").toFile()
        try {
            val link = java.io.File(folder, "linked")
            try {
                java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
            } catch (e: java.nio.file.FileSystemException) {
                org.junit.Assume.assumeNoException(e)
            }
            assertTrue(runCatching { RockstarManifest.inside(folder, "linked/game.bin") }.isFailure)
            assertEquals(java.io.File(folder.canonicalFile, "normal/game.bin"), RockstarManifest.inside(folder, "normal/game.bin"))
            java.nio.file.Files.deleteIfExists(link.toPath())
        } finally {
            folder.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun rockstarLaunchScriptsContainNoCredentials() {
        val sidecar = com.droiddeck.launcher.stores.StoreGameSidecar(
            com.droiddeck.launcher.stores.Store.ROCKSTAR, "gtavc", "Vice City", "gta-vc.exe",
        )
        val text = com.droiddeck.launcher.stores.StoreLaunch.launcherText(sidecar)
        assertTrue(text.contains("\"C:\\Program Files\\Rockstar Games\\Launcher\\Launcher.exe\""))
        assertTrue(text.contains("exit /b %errorlevel%"))
        assertTrue(text.contains("goto direct"))
        assertTrue(text.contains("\"%~dp0gta-vc.exe\""))
        assertFalse(text.contains("ticket", true))
        assertFalse(text.contains("rem ", true))
    }

    private val apps = """<?xml version="1.0" encoding="utf-8"?>
<Response xmlns="GetAppsAndPackages"><Status>1</Status><Result><Apps>
  <App Id="2" Name="launcher" TitleId="21" IsReleased="true"><Branches>
    <Branch Id="4" Name="default" BuildId="1311" IsDefault="true" AppId="2"><AccessToken>BRANCHACCESS token="L"</AccessToken></Branch>
  </Branches></App>
  <App Id="3" Name="gta5" TitleId="11" IsReleased="true"><Branches /></App>
  <App Id="10" Name="rdr2" TitleId="13" IsReleased="true"><Branches /></App>
  <App Id="15" Name="rdr2_sp_steam" TitleId="13" IsReleased="false"><Branches>
    <Branch Id="23" Name="default" BuildId="-1" IsDefault="true" AppId="15"><AccessToken>BRANCHACCESS token="S"</AccessToken></Branch>
  </Branches></App>
  <App Id="11" Name="gta4" TitleId="1" IsReleased="true"><Branches>
    <Branch Id="30" Name="beta" BuildId="7" IsDefault="false" AppId="11"><AccessToken>BRANCHACCESS token="B"</AccessToken></Branch>
    <Branch Id="31" Name="default" BuildId="8" IsDefault="true" AppId="11"><AccessToken>BRANCHACCESS token="D"</AccessToken></Branch>
  </Branches></App>
  <App Id="20" Name="gtatrilogy" TitleId="18" IsReleased="true"><Branches /></App>
</Apps><RglUiPackages>
  <Package><PackageJson>{"title":"gta4","isFeatured":false,"packageType":"title"}</PackageJson></Package>
  <Package><PackageJson>{"title":"rdr2","isFeatured":false,"packageType":"title"}</PackageJson></Package>
  <Package><PackageJson>{"title":"gtatrilogy","isFeatured":true,"packageType":"bundle"}</PackageJson></Package>
  <Package><PackageJson>{"title":"gta5","isFeatured":false,"packageType":"title"}</PackageJson></Package>
</RglUiPackages></Result></Response>"""

    private fun account(xml: String = apps) = RockstarRos.parse(xml).let { RockstarAccountApps(RockstarApps.parse(it), RockstarApps.packages(it)) }

    private val manifest = """<?xml version="1.0" encoding="utf-8"?>
<Response xmlns="GetBuildManifestFull"><Status>1</Status>
  <Result BuildId="1311" VersionNumber="1.0.110.3150"><FileManifest>
    <FileDetails FileEntryId="973" FileEntryVersionId="25837" FileSize="30">
      <RelativePath>Launcher.exe</RelativePath>
      <FileChunks><Chunk FileChunkId="46859" SHA256Hash="AB" StartByteOffset="0" Size="20" /><Chunk FileChunkId="46860" SHA256Hash="cd" StartByteOffset="20" Size="10" /></FileChunks>
      <SHA256Hash>FF</SHA256Hash>
    </FileDetails>
    <FileDetails FileEntryId="981" FileEntryVersionId="2" FileSize="4">
      <RelativePath>ThirdParty\Steam\steam_api64.dll</RelativePath>
      <FileChunks><Chunk FileChunkId="1" SHA256Hash="ee" StartByteOffset="0" Size="4" /></FileChunks>
      <SHA256Hash>ee</SHA256Hash>
    </FileDetails>
  </FileManifest><IsPreload>false</IsPreload></Result></Response>"""

    @Test fun branchesNeedARealBuild() {
        val parsed = account().apps
        val gta4 = parsed.first { it.name == "gta4" }
        assertEquals("31", RockstarApps.branch(gta4)!!.id)
        assertNull(RockstarApps.branch(parsed.first { it.name == "rdr2_sp_steam" }))
        assertNull(RockstarApps.branch(parsed.first { it.name == "gta5" }))
    }

    @Test fun ownedTitlesAreTheAccountsOwnPackagesNotTheFeaturedOnes() {
        assertEquals(listOf("gta4", "rdr2", "gta5"), RockstarLibrary.owned(account()).map { it.id })
    }

    @Test fun libraryListsOnlyOwnedTitlesRockstarDelivers() {
        val games = RockstarLibrary.games(account())
        assertEquals(listOf("gta4"), games.map { it.id })
        assertEquals("gta4", games[0].extra["app"])
        assertTrue(games.all { it.owned })
    }

    @Test fun anOwnedTrilogyBundleIsAllThreeDefinitiveEditions() {
        val owned = RockstarLibrary.owned(account(apps.replace("\"isFeatured\":true,\"packageType\":\"bundle\"", "\"isFeatured\":false,\"packageType\":\"bundle\"")))
        assertTrue(owned.map { it.id }.containsAll(listOf("gta3unreal", "gtavcunreal", "gtasaunreal")))
    }

    @Test fun manifestFilesCarryTheirChunksAndWindowsPathsBecomeRelative() {
        val build = RockstarManifest.parse(RockstarRos.parse(manifest))
        assertEquals("1311", build.buildId)
        assertFalse(build.preload)
        assertEquals(34L, build.bytes)
        val exe = build.files[0]
        assertEquals(listOf("46859", "46860"), exe.chunks.map { it.chunkId })
        assertEquals("ab", exe.chunks[0].sha256)
        assertEquals("ff", exe.sha256)
        assertEquals("ThirdParty/Steam/steam_api64.dll", build.files[1].path)
    }

    @Test fun pathsThatLeaveTheInstallAreRefused() {
        assertNull(RockstarManifest.safePath("..\\..\\Windows\\x.dll"))
        assertNull(RockstarManifest.safePath("C:\\x.dll"))
        assertEquals("a/b.rpf", RockstarManifest.safePath("\\a\\.\\b.rpf"))
    }

    @Test fun urlBatchesStayWithinTheirByteAndCountLimits() {
        val chunks = (1..5).map { RockstarChunk("1", "$it", "", 0, if (it == 3) 100 else 10) }
        val batches = RockstarManifest.batches(chunks, maxBytes = 30, maxCount = 2)
        assertEquals(listOf(listOf("1", "2"), listOf("3"), listOf("4", "5")), batches.map { b -> b.map { it.chunkId } })
    }

    @Test fun aNewFileTakesNoSpaceUntilItsDataArrives() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-size").toFile()
        try {
            val target = java.io.File(folder, "x64a.rpf")
            val file = RockstarFile("1", "9", "x64a.rpf", 12, "", emptyList())
            RockstarManifest.open(target, file, RockstarChange(folder, "gta5"))
            assertEquals(0L, target.length())
            target.writeBytes("partial".toByteArray())
            RockstarManifest.open(target, file, RockstarChange(folder, "gta5"))
            assertEquals("partial", target.readText())
            assertTrue(java.io.RandomAccessFile(target, "rw").use { RockstarGrowth(target, RockstarChange(folder, "gta5")) { false }.grow(it, file.size) })
            assertEquals("partial" + "\u0000".repeat(5), target.readText())
            target.writeBytes(ByteArray(40))
            RockstarManifest.open(target, file, RockstarChange(folder, "gta5"))
            assertEquals(12L, target.length())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aLauncherRepairLeavesAnUpdateThatStartedMeanwhileAlone() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-race").toFile()
        try {
            java.io.File(folder, "game.exe").writeText("game")
            val before = StoreGameSidecar(Store.ROCKSTAR, "gta5", "Game", exe = "game.exe", installVersion = "1")
            before.write(folder)
            val read = StoreGameSidecar.read(folder)!!
            RockstarChange(folder, "gta5").begin()
            val now = com.droiddeck.launcher.stores.StoreLaunch.adopt(folder, read)
            assertEquals(StoreGameSidecar.STATE_UPDATING, now.state)
            assertEquals(StoreGameSidecar.STATE_UPDATING, StoreGameSidecar.read(folder)!!.state)
            assertFalse(java.io.File(folder, com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER).exists())
            before.write(folder)
            assertTrue(com.droiddeck.launcher.stores.StoreLaunch.adopt(folder, read).isInstalled)
            assertTrue(java.io.File(folder, com.droiddeck.launcher.stores.StoreLaunch.LAUNCHER).isFile)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun anInstalledGameIsUnfinishedBeforeItsFilesChange() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-over").toFile()
        try {
            val file = RockstarFile("1", "9", "x64a.rpf", 4, "", emptyList())
            java.io.File(folder, "x64a.rpf").writeText("older")
            StoreGameSidecar(Store.ROCKSTAR, "gta5", "Game", exe = "game.exe", installVersion = "1").write(folder)
            assertNull(RockstarManifest.prepare(folder, "gta5", listOf(file)) { true })
            val next = file.copy(size = 9)
            val growth = RockstarManifest.prepare(folder, "gta5", listOf(next)) { false }!!.getValue("1")
            assertTrue(StoreGameSidecar.read(folder)!!.isInstalled)
            assertEquals("older", java.io.File(folder, "x64a.rpf").readText())
            java.io.RandomAccessFile(java.io.File(folder, "x64a.rpf"), "rw").use { growth.write(it, 0, "older".toByteArray(), 5) }
            assertEquals(StoreGameSidecar.STATE_UPDATING, StoreGameSidecar.read(folder)!!.state)
            StoreGameSidecar(Store.ROCKSTAR, "gta5", "Game", exe = "game.exe", installVersion = "1").write(folder)
            RockstarManifest.prepare(folder, "gta5", listOf(file)) { false }
            val now = StoreGameSidecar.read(folder)!!
            assertEquals(StoreGameSidecar.STATE_UPDATING, now.state)
            assertEquals("", now.installVersion)
            assertEquals("game.exe", now.exe)
            assertEquals("olde", java.io.File(folder, "x64a.rpf").readText())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun onlyTheBytesAFileStillHasToGrowNeedSpace() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-space").toFile()
        try {
            java.io.File(folder, "part").writeBytes(ByteArray(4))
            java.io.File(folder, "longer").writeBytes(ByteArray(40))
            val files = listOf("part", "longer", "new").map { RockstarFile(it, "9", it, 10, "", emptyList()) }
            assertEquals(16L, RockstarManifest.bytesToAdd(folder, files, 1L))
            assertEquals(4096L, RockstarManifest.bytesToAdd(folder, files, 4096L))
            assertEquals(30L, RockstarManifest.bytesToCut(folder, files, 1L))
            assertEquals(30L + 4095L, RockstarManifest.bytesToCut(folder, files, 4096L))
            RockstarManifest.prepare(folder, "gta5", files) { false }
            assertEquals(10L, java.io.File(folder, "longer").length())
            assertEquals(16L, RockstarManifest.bytesToAdd(folder, files, 1L))
            assertEquals(0L, RockstarManifest.bytesToCut(folder, files, 4096L))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aLaterChunkGrowsTheFileInStepsThatStopOnCancel() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-grow").toFile()
        try {
            val target = java.io.File(folder, "x64a.rpf").apply { createNewFile() }
            val sizes = ArrayList<Long>()
            var stopAt = Long.MAX_VALUE
            val growth = RockstarGrowth(target, RockstarChange(folder, "gta5")) { sizes += target.length(); target.length() >= stopAt }
            val step = RockstarGrowth.STEP
            java.io.RandomAccessFile(target, "rw").use { out ->
                assertTrue(growth.write(out, 2 * step + 1, "late".toByteArray(), 4))
                assertEquals(listOf(0L, step, 2 * step), sizes)
                assertTrue(growth.write(out, 0, "early".toByteArray(), 5))
                assertEquals(2 * step + 5, target.length())
                stopAt = 3 * step
                assertFalse(growth.write(out, 9 * step, "never".toByteArray(), 5))
                assertTrue(target.length() in 3 * step..4 * step + 5)
            }
            val data = target.readBytes()
            assertEquals("early", String(data, 0, 5))
            assertEquals("late", String(data, (2 * step + 1).toInt(), 4))
            assertEquals(9, data.count { it != 0.toByte() })
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun workersGrowingOneFileKeepEachOthersData() {
        val folder = java.nio.file.Files.createTempDirectory("rockstar-race").toFile()
        try {
            val target = java.io.File(folder, "x64a.rpf").apply { createNewFile() }
            val growth = RockstarGrowth(target, RockstarChange(folder, "gta5")) { false }
            val block = 64 * 1024
            val order = (0 until 256).shuffled(java.util.Random(7))
            val next = java.util.concurrent.atomic.AtomicInteger()
            val workers = List(4) {
                kotlin.concurrent.thread {
                    java.io.RandomAccessFile(target, "rw").use { out ->
                        while (true) {
                            val i = order.getOrNull(next.getAndIncrement()) ?: break
                            growth.write(out, i.toLong() * block, ByteArray(block) { (i % 251 + 1).toByte() }, block)
                        }
                    }
                }
            }
            workers.forEach { it.join() }
            val data = target.readBytes()
            assertEquals(256 * block, data.size)
            assertTrue(data.indices.all { data[it] == (it / block % 251 + 1).toByte() })
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun chunksOfAFileAreFetchedFromItsStart() {
        val big = RockstarFile("1", "9", "big", 30, "", listOf(20L, 0L, 10L).map { RockstarChunk("1", "b$it", "", it, 10) })
        val small = RockstarFile("2", "9", "small", 10, "", listOf(RockstarChunk("2", "s0", "", 0, 10)))
        val pending = listOf(big, small).flatMap { f -> f.chunks.map { f to it } }
        assertEquals(listOf("b0", "b10", "b20", "s0"), RockstarManifest.inOrder(pending).map { it.chunkId })
    }

    private fun expired(code: String = "Expired/BranchAccessToken") = RockstarRos.RosException("app.asmx/RetrieveFileChunkMulti: $code", code, 200)

    @Test fun anExpiredDownloadAccessIsRenewedAndTheRequestRepeated() {
        val renewals = ArrayList<String?>()
        val session = RockstarSession(RockstarAccess("ticket", "old")) { renewals += it; RockstarAccess("ticket", "new") }
        val used = ArrayList<String>()
        repeat(2) { assertEquals("urls", session.use { a -> used += a.branchToken; if (a.branchToken == "old") throw expired(); "urls" }) }
        assertEquals(listOf("old", "new", "new"), used)
        assertEquals(listOf<String?>(null), renewals)
    }

    @Test fun anExpiredTicketAsksForAFreshOne() {
        val renewals = ArrayList<String?>()
        val session = RockstarSession(RockstarAccess("old", "branch")) { renewals += it; RockstarAccess("new", "branch") }
        assertEquals("new", session.use { if (it.ticket == "old") throw expired("Expired/Ticket"); it.ticket })
        assertEquals(listOf<String?>("old"), renewals)
    }

    @Test fun workersThatExpireTogetherRenewOnce() {
        val renewals = java.util.concurrent.atomic.AtomicInteger()
        val session = RockstarSession(RockstarAccess("ticket", "old")) { renewals.incrementAndGet(); RockstarAccess("ticket", "new") }
        val together = java.util.concurrent.CyclicBarrier(4)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val answers = (1..4).map {
                pool.submit<String> {
                    session.use { a ->
                        if (a.branchToken == "old") {
                            together.await(30, java.util.concurrent.TimeUnit.SECONDS)
                            throw expired()
                        }
                        a.branchToken
                    }
                }
            }.map { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(List(4) { "new" }, answers)
            assertEquals(1, renewals.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun downloadAccessThatCannotBeRenewedFailsWithRockstarsAnswer() {
        fun failure(session: RockstarSession, code: String, calls: () -> Unit = {}) = org.junit.Assert.assertThrows(RockstarRos.RosException::class.java) {
            session.use<Unit> { calls(); throw expired(code) }
        }.code
        var calls = 0
        assertEquals("Expired/BranchAccessToken", failure(RockstarSession(RockstarAccess("t", "b")) { null }, "Expired/BranchAccessToken"))
        assertEquals("Expired/BranchAccessToken", failure(RockstarSession(RockstarAccess("t", "b")) { RockstarAccess("t", "c") }, "Expired/BranchAccessToken") { calls++ })
        assertEquals(2, calls)
        assertEquals("NotAllowed", failure(RockstarSession(RockstarAccess("t", "b")) { throw AssertionError("renewed") }, "NotAllowed"))
    }

    @Test fun aRefusedRenewalIsNotAskedForAgain() {
        var renewals = 0
        val session = RockstarSession(RockstarAccess("ticket", "old")) { renewals++; null }
        repeat(3) {
            org.junit.Assert.assertThrows(RockstarRos.RosException::class.java) { session.use<Unit> { throw expired() } }
        }
        assertEquals(1, renewals)
    }

    @Test fun aRenewalThatFailsIsTriedOnceAndEveryWorkerReportsWhy() {
        var renewals = 0
        val session = RockstarSession(RockstarAccess("ticket", "old")) { renewals++; throw java.io.IOException("offline") }
        repeat(3) {
            val failure = org.junit.Assert.assertThrows(java.io.IOException::class.java) { session.use<Unit> { throw expired() } }
            assertEquals("offline", failure.message)
        }
        assertEquals(1, renewals)
    }

    @Test fun anExpiredTicketIsRenewedEvenAfterAnotherWorkerRenewedTheBranch() {
        val renewals = ArrayList<String?>()
        val session = RockstarSession(RockstarAccess("old", "a")) { refused -> renewals += refused; RockstarAccess(if (refused != null) "new" else "old", "b${renewals.size}") }
        var calls = 0
        val used = session.use {
            if (calls++ == 0) {
                session.use { inner -> if (inner.branchToken == "a") throw expired() }
                throw RockstarRos.RosException("old ticket", "Expired/Ticket")
            }
            it
        }
        assertEquals(listOf(null, "old"), renewals)
        assertEquals("new", used.ticket)
    }

    @Test fun accessAnotherWorkerRenewedIsReplacedOnceItsTicketRanOut() {
        val renewals = ArrayList<String?>()
        val session = RockstarSession(RockstarAccess("old", "a")) { refused ->
            renewals += refused
            if (renewals.size == 1) RockstarAccess("short", "b", System.currentTimeMillis() - 1L) else RockstarAccess("new", "c")
        }
        var calls = 0
        val used = session.use {
            if (calls++ == 0) {
                session.use { inner -> if (inner.branchToken == "a") throw expired() }
                throw expired()
            }
            it
        }
        assertEquals(listOf(null, "short"), renewals)
        assertEquals("new", used.ticket)
    }

    private fun signedIn(body: (android.app.Application) -> Unit) {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val key = javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES")
        StoreAccounts.keys = CredentialCipher.KeyProvider { key }
        StoreAccounts.keystoreFailed = false
        try {
            StoreAccounts.write(app, Store.ROCKSTAR, org.json.JSONObject().put("access_token", "x").put("rockstar_id", "2").put("signed_in_at", 20L)
                .put("ticket", "t").put("ticket_expires_at", System.currentTimeMillis() + 3_600_000L))
            body(app)
        } finally {
            RockstarAuth.signedOutAt = RockstarAuth.NEVER
            StoreAccounts.clear(app, Store.ROCKSTAR)
            StoreAccounts.keys = CredentialCipher.Keystore
            StoreAccounts.keystoreFailed = false
        }
    }

    @Test fun aDownloadOnlyRenewsTheSignInItStartedWith() = signedIn { app ->
        assertEquals(20L, RockstarAuth.ticket(app)?.signedInAt)
        assertEquals("t", RockstarAuth.renewed(app, 20L, null)?.ticket)
        assertNull(RockstarAuth.renewed(app, 10L, null))
        assertNull(RockstarAuth.renewed(app, 10L, "t"))
    }

    @Test fun aTicketRenewedElsewhereIsUsedInsteadOfAnotherOne() = signedIn { app ->
        assertEquals("t", RockstarAuth.renewed(app, 20L, "older")?.ticket)
    }

    @Test fun aTicketRenewedElsewhereIsUsedUntilItExpires() = signedIn { app ->
        val account = StoreAccounts.read(app, Store.ROCKSTAR)!!
        StoreAccounts.write(app, Store.ROCKSTAR, account.put("ticket_expires_at", System.currentTimeMillis() + 600_000L))
        assertEquals("t", RockstarAuth.renewed(app, 20L, "older")?.ticket)
    }

    private fun wrapper(): Pair<Process, Int> {
        org.junit.Assume.assumeTrue(java.io.File("/proc/self/stat").isFile)
        val process = ProcessBuilder("sh", "-c", "echo \$\$; exec sleep 60").start()
        return process to process.inputStream.bufferedReader().readLine().toInt()
    }

    private fun rockstar(app: android.content.Context, op: String, id: String, owner: Int,
                         started: Long = com.droiddeck.launcher.session.GuestProcesses.startedAt(owner) ?: 0L, accepted: Boolean = true) {
        val launcher = StoreLaunchRequests.rockstarLauncher
        StoreLaunchRequests.rockstarLauncher = { _, _ -> JSONObject().put("ok", accepted) }
        try {
            StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-$op").put("id", id).put("owner", owner).put("started", started))
        } finally {
            StoreLaunchRequests.rockstarLauncher = launcher
        }
    }

    @Test fun aDownloadNeverReplacesTheTicketOfAGameBeingPlayed() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val running = SessionState.running
        val (game, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner)
            SessionState.running = true
            assertNull(RockstarAuth.renewed(app, 20L, "t"))
            StoreLaunchRequests.handle(app, JSONObject().put("op", "epic-code").put("id", "other"), claim = { false })
            assertEquals(Store.EPIC, StoreLaunchRequests.lastLaunched?.first)
            assertNull(RockstarAuth.renewed(app, 20L, "t"))
            assertEquals("t", RockstarAuth.renewed(app, 20L, null)?.ticket)
            assertEquals("t", StoreAccounts.read(app, Store.ROCKSTAR)?.optString("ticket"))
            rockstar(app, "exited", "gta5", owner)
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            game.destroyForcibly()
            rockstar(app, "exited", "gta5", owner)
            StoreLaunchRequests.lastLaunched = launched
            SessionState.running = running
        }
    }

    @Test fun aDownloadWaitsForALaunchThatMayRenewTheTicket() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val running = SessionState.running
        val launcher = StoreLaunchRequests.rockstarLauncher
        val preparing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        StoreLaunchRequests.rockstarLauncher = { _, _ ->
            preparing.countDown()
            finish.await()
            StoreAccounts.write(app, Store.ROCKSTAR, StoreAccounts.read(app, Store.ROCKSTAR)!!.put("ticket", "newer"))
            JSONObject().put("ok", true)
        }
        val launch = Thread { StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-launch").put("id", "gta5")) }
        try {
            SessionState.running = true
            launch.start()
            preparing.await()
            assertNull(RockstarAuth.renewed(app, 20L, "t") { true })
            assertEquals("newer", RockstarAuth.renewed(app, 20L, "t") { finish.countDown(); false }?.ticket)
        } finally {
            finish.countDown()
            launch.join()
            StoreLaunchRequests.rockstarLauncher = launcher
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
            SessionState.running = running
        }
    }

    @Test fun aDownloadWaitsForALaunchThatStartsWhileItAsksForATicket() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val running = SessionState.running
        val launcher = StoreLaunchRequests.rockstarLauncher
        val preparing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        StoreLaunchRequests.rockstarLauncher = { _, _ ->
            preparing.countDown()
            finish.await()
            StoreAccounts.write(app, Store.ROCKSTAR, StoreAccounts.read(app, Store.ROCKSTAR)!!.put("ticket", "newer"))
            JSONObject().put("ok", true)
        }
        val launch = Thread { StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-launch").put("id", "gta5")) }
        try {
            SessionState.running = true
            var asked = 0
            val ticket = RockstarAuth.renewed(app, 20L, "t") {
                asked++
                if (asked == 3) {
                    launch.start()
                    preparing.await()
                } else if (asked > 3) finish.countDown()
                false
            }
            assertEquals("newer", ticket?.ticket)
        } finally {
            finish.countDown()
            launch.join()
            StoreLaunchRequests.rockstarLauncher = launcher
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
            SessionState.running = running
        }
    }

    @Test fun aTicketThatRunsOutDuringALaunchIsWaitedForEvenWhenOnlyTheBranchWasRefused() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val running = SessionState.running
        val launcher = StoreLaunchRequests.rockstarLauncher
        val preparing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val valid = StoreAccounts.read(app, Store.ROCKSTAR)!!.optLong("ticket_expires_at")
        StoreAccounts.write(app, Store.ROCKSTAR, StoreAccounts.read(app, Store.ROCKSTAR)!!.put("ticket_expires_at", 1L))
        StoreLaunchRequests.rockstarLauncher = { _, _ ->
            preparing.countDown()
            finish.await()
            StoreAccounts.write(app, Store.ROCKSTAR, StoreAccounts.read(app, Store.ROCKSTAR)!!.put("ticket", "newer").put("ticket_expires_at", valid))
            JSONObject().put("ok", true)
        }
        val launch = Thread { StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-launch").put("id", "gta5")) }
        try {
            SessionState.running = true
            launch.start()
            preparing.await()
            assertNull(RockstarAuth.renewed(app, 10L, null))
            var asked = 0
            assertEquals("newer", RockstarAuth.renewed(app, 20L, null) { if (++asked > 3) finish.countDown(); false }?.ticket)
        } finally {
            finish.countDown()
            launch.join()
            StoreLaunchRequests.rockstarLauncher = launcher
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
            SessionState.running = running
        }
    }

    @Test fun aDownloadAsksAgainAfterALaunchThatFailedWhileItAskedForATicket() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val running = SessionState.running
        val (game, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner)
            SessionState.running = true
            var asked = 0
            val ticket = RockstarAuth.renewed(app, 20L, "t") {
                when (++asked) {
                    3 -> rockstar(app, "launch", "rdr2", 0, 0L, accepted = false)
                    4 -> StoreAccounts.write(app, Store.ROCKSTAR, StoreAccounts.read(app, Store.ROCKSTAR)!!.put("ticket", "newer"))
                }
                false
            }
            assertEquals("newer", ticket?.ticket)
            StoreAccounts.write(app, Store.ROCKSTAR, StoreAccounts.read(app, Store.ROCKSTAR)!!.put("ticket", "t"))
            asked = 0
            assertNull(RockstarAuth.renewed(app, 20L, "t") { asked++; false })
            assertEquals(3, asked)
        } finally {
            game.destroyForcibly()
            rockstar(app, "exited", "gta5", owner)
            StoreLaunchRequests.lastLaunched = launched
            SessionState.running = running
        }
    }

    @Test fun cancellingADownloadEndsItsWaitForALaunch() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val running = SessionState.running
        val launcher = StoreLaunchRequests.rockstarLauncher
        val preparing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val item = com.droiddeck.launcher.stores.CatalogItem(Store.ROCKSTAR, "gta5", "Grand Theft Auto V", imageUrl = null)
        val place = com.droiddeck.launcher.stores.StoreJobFolder(app, item, java.io.File(app.filesDir, "rockstar-cancel"))
        val installer = RockstarInstaller(app, item, place)
        val ticket = java.util.concurrent.atomic.AtomicReference(RockstarAuth.ticket(app))
        StoreLaunchRequests.rockstarLauncher = { _, _ ->
            preparing.countDown()
            finish.await()
            JSONObject().put("ok", true)
        }
        val launch = Thread { StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-launch").put("id", "gta5")) }
        val download = Thread { ticket.set(RockstarAuth.renewed(app, 20L, "t", installer.cancelled::get)) }
        try {
            SessionState.running = true
            launch.start()
            preparing.await()
            download.start()
            while (download.isAlive && download.state != Thread.State.TIMED_WAITING) Thread.yield()
            installer.cancel(deleteFiles = false)
            download.join(30_000L)
            assertFalse(download.isAlive)
            assertNull(ticket.get())
        } finally {
            finish.countDown()
            launch.join()
            download.join()
            StoreLaunchRequests.rockstarLauncher = launcher
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
            SessionState.running = running
        }
    }

    @Test fun cancellingADownloadEndsItsWaitForAnotherTicketRequest() = signedIn { app ->
        val lock = RockstarAuth::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(RockstarAuth) as java.util.concurrent.locks.ReentrantLock
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        val ticket = java.util.concurrent.atomic.AtomicReference(RockstarAuth.ticket(app))
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        val renewal = Thread { ticket.set(RockstarAuth.renewed(app, 20L, "older", cancelled::get)) }
        val check = Thread { current.set(RockstarAuth.signedInAs(app, 20L, cancelled::get)) }
        lock.lock()
        try {
            renewal.start()
            check.start()
            while (!lock.hasQueuedThread(renewal) || !lock.hasQueuedThread(check)) Thread.yield()
            cancelled.set(true)
            renewal.join(30_000L)
            check.join(30_000L)
            assertFalse(renewal.isAlive)
            assertFalse(check.isAlive)
        } finally {
            lock.unlock()
            renewal.join()
            check.join()
        }
        assertNull(ticket.get())
        assertFalse(current.get())
        assertEquals("t", RockstarAuth.renewed(app, 20L, "older") { false }?.ticket)
    }

    @Test fun aCancelledDownloadAsksForNoTicket() = signedIn { app ->
        assertNull(RockstarAuth.renewed(app, 20L, "older") { true })
        assertEquals("t", RockstarAuth.renewed(app, 20L, "older") { false }?.ticket)
    }

    @Test fun aLaunchPreparedForAnEndedSessionLeavesNoHoldBehind() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val launcher = StoreLaunchRequests.rockstarLauncher
        val preparing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        StoreLaunchRequests.rockstarLauncher = { _, _ ->
            preparing.countDown()
            finish.await()
            JSONObject().put("ok", true)
        }
        val launch = Thread { StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-launch").put("id", "gta5")) }
        try {
            launch.start()
            preparing.await()
            assertTrue(StoreLaunchRequests.rockstarRunning())
            StoreLaunchRequests.stop()
            assertFalse(StoreLaunchRequests.rockstarRunning())
            finish.countDown()
            launch.join()
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            finish.countDown()
            launch.join()
            StoreLaunchRequests.rockstarLauncher = launcher
            StoreLaunchRequests.stop()
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun stoppingTheSessionReleasesItsGame() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (game, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            StoreLaunchRequests.stop()
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            game.destroyForcibly()
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun anEarlierLaunchEndingLateDoesNotReleaseTheTicketOfTheNextOne() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (first, firstOwner) = wrapper()
        val (second, secondOwner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", firstOwner)
            rockstar(app, "launch", "gta5", secondOwner)
            rockstar(app, "exited", "gta5", firstOwner)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "exited", "gta5", secondOwner)
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            first.destroyForcibly()
            second.destroyForcibly()
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aGameThatEndedWithoutSayingSoNoLongerHoldsTheTicket() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (game, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            game.destroyForcibly().waitFor()
            assertFalse(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "launch", "gta5", owner)
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            game.destroyForcibly()
            rockstar(app, "exited", "gta5", owner)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aProcessThatTookOverTheNumberOfALaunchDoesNotHoldTheTicket() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (other, owner) = wrapper()
        try {
            val started = com.droiddeck.launcher.session.GuestProcesses.startedAt(owner)!!
            rockstar(app, "launch", "gta5", owner, started - 1)
            assertFalse(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "launch", "gta5", owner, started)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "launch", "gta5", owner, started - 1)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "exited", "gta5", owner, started - 1)
            assertTrue(StoreLaunchRequests.rockstarRunning())
        } finally {
            other.destroyForcibly()
            rockstar(app, "exited", "gta5", owner)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aLaunchWithoutAKnownStartHoldsTheTicketUntilItsProcessEnds() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (game, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner, 0L)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            game.destroyForcibly().waitFor()
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            game.destroyForcibly()
            rockstar(app, "exited", "gta5", owner, 0L)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aLaunchWithoutAKnownStartIsReleasedWhenItsEndNamesTheStart() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (game, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner, 0L)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "exited", "gta5", owner)
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            game.destroyForcibly()
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aLateEndWithoutAKnownStartReleasesNoLaunchStillRunning() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (next, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner)
            rockstar(app, "exited", "gta5", owner, 0L)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            next.destroyForcibly().waitFor()
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            next.destroyForcibly()
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aRefusedLaunchKeepsTheHoldOfAnEarlierOneWithoutAProcess() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        try {
            rockstar(app, "launch", "gta5", 0, 0L)
            rockstar(app, "launch", "other", 0, 0L, accepted = false)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "exited", "other", 0, 0L)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "launch", "other", 0, 0L)
            rockstar(app, "exited", "other", 0, 0L)
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    private fun overlapping(app: android.content.Context, first: String, firstAccepted: Boolean, second: String, secondAccepted: Boolean) {
        val launcher = StoreLaunchRequests.rockstarLauncher
        fun launch(id: String) = StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-launch").put("id", id))
        try {
            StoreLaunchRequests.rockstarLauncher = { _, _ ->
                StoreLaunchRequests.rockstarLauncher = { _, _ -> JSONObject().put("ok", secondAccepted) }
                launch(second)
                assertTrue(StoreLaunchRequests.rockstarRunning())
                JSONObject().put("ok", firstAccepted)
            }
            launch(first)
        } finally {
            StoreLaunchRequests.rockstarLauncher = launcher
        }
    }

    @Test fun aRefusedLaunchKeepsTheHoldOfAnotherLaunchOfTheSameGame() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        try {
            overlapping(app, "gta5", false, "gta5", true)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "exited", "gta5", 0, 0L)
            assertFalse(StoreLaunchRequests.rockstarRunning())
            overlapping(app, "gta5", false, "gta5", false)
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aHoldDisplacedByAnotherStoreStaysDisplaced() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        try {
            rockstar(app, "launch", "gta5", 0, 0L)
            StoreLaunchRequests.handle(app, JSONObject().put("op", "epic-code").put("id", "other"), claim = { false })
            rockstar(app, "launch", "other", 0, 0L, accepted = false)
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aRefusedLaunchDoesNotHoldTheTicket() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val (game, owner) = wrapper()
        try {
            rockstar(app, "launch", "gta5", owner, accepted = false)
            assertFalse(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "launch", "gta5", owner)
            rockstar(app, "launch", "other", owner, accepted = false)
            assertTrue(StoreLaunchRequests.rockstarRunning())
        } finally {
            game.destroyForcibly()
            rockstar(app, "exited", "gta5", owner)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aLaunchThatDoesNotNameItsProcessHoldsTheTicketUntilItEnds() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        try {
            rockstar(app, "launch", "gta5", 0, 0L)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "exited", "gta5", 0, 0L)
            assertFalse(StoreLaunchRequests.rockstarRunning())
            rockstar(app, "launch", "gta5", 0, 0L)
            StoreLaunchRequests.handle(app, JSONObject().put("op", "epic-code").put("id", "other"), claim = { false })
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            rockstar(app, "exited", "gta5", 0, 0L)
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun aRestoredSessionHoldsTheTicketUntilItStops() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        try {
            StoreLaunchRequests.start(app)
            assertFalse(StoreLaunchRequests.rockstarRunning())
            StoreLaunchRequests.start(app, restored = true)
            assertTrue(StoreLaunchRequests.rockstarRunning())
            StoreLaunchRequests.stop()
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            StoreLaunchRequests.stop()
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun signingOutEndsTheSignInADownloadBelongsTo() = signedIn { app ->
        assertTrue(RockstarAuth.signedInAs(app, 20L))
        assertFalse(RockstarAuth.signedInAs(app, 10L))
        RockstarAuth.signOut(app)
        assertFalse(RockstarAuth.signedInAs(app, 20L))
    }

    @Test fun aLoginThatCouldNotBeRemovedRenewsNoDownloadAfterSigningOut() = signedIn { app ->
        val saved = StoreAccounts.read(app, Store.ROCKSTAR)!!
        RockstarAuth.signOut(app)
        StoreAccounts.write(app, Store.ROCKSTAR, saved)
        assertFalse(RockstarAuth.signedInAs(app, 20L))
        assertNull(RockstarAuth.renewed(app, 20L, null))
        assertNull(RockstarAuth.renewed(app, 20L, "t"))
        assertEquals("t", StoreAccounts.read(app, Store.ROCKSTAR)?.optString("ticket"))
    }

    @Test fun aSignInSavedWithoutItsTimeStillRenews() = signedIn { app ->
        StoreAccounts.write(app, Store.ROCKSTAR, StoreAccounts.read(app, Store.ROCKSTAR)!!.apply { remove("signed_in_at") })
        assertTrue(RockstarAuth.signedInAs(app, 0L))
        assertEquals("t", RockstarAuth.renewed(app, 0L, null)?.ticket)
    }

    @Test fun aTicketThatExpiresWhileAccessIsRenewedIsReplacedOnce() {
        fun ticket(name: String) = RockstarAuth.Ticket(name, "", "", "", "", 0L)
        val asked = mutableListOf<String>()
        val refused = mutableListOf<String>()
        fun ask(answers: Map<String, String>, next: String?) = askWithTicket(ticket("old"), { refused += it; next?.let(::ticket) }) {
            asked += it.ticket
            answers[it.ticket]?.let { code -> throw RockstarRos.RosException(code, code) } ?: "apps"
        }
        val (used, answer) = ask(mapOf("old" to "ExpiredTicket"), "new")
        assertEquals("new", used.ticket)
        assertEquals("apps", answer)
        assertEquals(listOf("old", "new"), asked)
        assertEquals(listOf("old"), refused)
        assertThrows(RockstarRos.RosException::class.java) { ask(mapOf("old" to "ExpiredTicket", "new" to "ExpiredTicket"), "new") }
        assertThrows(RockstarRos.RosException::class.java) { ask(mapOf("old" to "ExpiredTicket"), null) }
        refused.clear()
        assertThrows(RockstarRos.RosException::class.java) { ask(mapOf("old" to "NotAllowed"), "new") }
        assertTrue(refused.isEmpty())
    }

    @Test fun launchesWithoutAnOwnerKeepTheTicketWhenTheyFinishOutOfOrder() = signedIn { app ->
        val launched = StoreLaunchRequests.lastLaunched
        val launcher = StoreLaunchRequests.rockstarLauncher
        fun request(op: String, id: String) = StoreLaunchRequests.handle(app, JSONObject().put("op", "rockstar-$op").put("id", id))
        try {
            StoreLaunchRequests.rockstarLauncher = { _, id ->
                if (id == "gta5") request("launch", "gtavc")
                JSONObject().put("ok", true)
            }
            request("launch", "gta5")
            assertTrue(StoreLaunchRequests.rockstarRunning())
            request("exited", "gta5")
            assertFalse(StoreLaunchRequests.rockstarRunning())
        } finally {
            request("exited", "gta5")
            request("exited", "gtavc")
            StoreLaunchRequests.rockstarLauncher = launcher
            StoreLaunchRequests.lastLaunched = launched
        }
    }

    @Test fun renewedAccessBelongsToTheBuildBeingDownloaded() {
        val branch = RockstarBranch("7", "default", "100", true, "old")
        val account = account()
        val title = RockstarLibrary.owned(account).first()
        val app = RockstarApp("1", title.id, "11", listOf(branch))
        fun token(vararg branches: RockstarBranch, packages: RockstarAccountApps = account) = RockstarApps.accessToken(
            RockstarAccountApps(listOf(RockstarApp("2", "other", "12", listOf(branch)), app.copy(branches = branches.toList())), packages.packages), title, app, branch)
        assertEquals("new", token(branch.copy(accessToken = "new")))
        assertNull(token(branch.copy(accessToken = "new", buildId = "101")))
        assertNull(token(branch.copy(accessToken = "new", id = "8")))
        assertNull(token(branch.copy(accessToken = "new", isDefault = false), branch.copy(accessToken = "newer", id = "8", buildId = "101")))
        assertNull(token(branch.copy(accessToken = "")))
        assertNull(token(branch.copy(accessToken = "new"), packages = RockstarAccountApps(emptyList(), emptyList())))
        assertNull(token())
    }

    @Test fun rosErrorsNameTheirCode() {
        val root = RockstarRos.parse("<Response><Status>0</Status><Error Code=\"AuthenticationFailed\" CodeEx=\"Ticket\"/></Response>")
        assertEquals("AuthenticationFailed", RockstarRos.first(root, "Error")!!.getAttribute("Code"))
    }

    @Test fun ticketAnswerGivesTheAccountAndExpiry() {
        val root = RockstarRos.parse("""<Response xmlns="CreateTicketResponse"><Status>1</Status><Ticket>T</Ticket><SessionKey>K</SessionKey>
            <SessionTicket>S</SessionTicket><SecsUntilExpiration>86399</SecsUntilExpiration>
            <RockstarAccount><RockstarId>42</RockstarId><Nickname>player</Nickname></RockstarAccount></Response>""")
        val t = RockstarAuth.parseTicket(root, now = 1000L)!!
        assertEquals("T", t.ticket)
        assertEquals("42", t.rockstarId)
        assertEquals("player", t.nickname)
        assertEquals(1000L + 86_399_000L, t.expiresAt)
    }

    @Test fun gatewayStateIsWrittenAsThePageWritesIt() {
        val fp = RockstarAuth.fingerprintOf("DROIDDECK-DUO", "0a0b0c0d", "0011223344556677")
        assertEquals("{\"fp\": {\"device_name\":\"DROIDDECK-DUO\",\"machine_name\":\"DROIDDECK-DUO\",\"os_version\":\"10.0.19045\",\"volume_serial\":\"0a0b0c0d\",\"cpu_info\":\"0011223344556677\"}}",
            RockstarAuth.state(fp))
    }

    @Test fun bridgeAnswersTheLauncherQueriesAndHandsBackTheCode() {
        val js = RockstarAuth.bridgeScript(RockstarAuth.fingerprintOf("D", "1", "2"), "launcher")
        for (m in listOf("GetWindowConfig", "GetDeviceId", "GetVersionInfo", "GetProfileList", "OnStartAuth", "CallAuthResult", "rgscQueryCancel", "/signin/user-form?cid=launcher"))
            assertTrue(m, m in js)
        assertTrue(RockstarAuth.isCodeUrl(RockstarAuth.CODE_URL + "?code=abc"))
        assertEquals("a+b/c", RockstarAuth.codeFrom(RockstarAuth.CODE_URL + "?code=a%2Bb%2Fc"))
    }

    @Test fun subAppsResolveToTheirGame() {
        assertEquals("rdr2", RockstarTitles.byId("rdr2_sp_rgl")!!.id)
        assertEquals("gtasaunreal", RockstarTitles.byId("gtatrilogy")!!.id)
        assertNull(RockstarTitles.byId("launcher"))
    }
}
