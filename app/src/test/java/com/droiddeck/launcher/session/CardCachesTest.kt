package com.droiddeck.launcher.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class CardCachesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(f: File, bytes: Int = 10) = f.apply { parentFile?.mkdirs(); writeBytes(ByteArray(bytes) { it.toByte() }) }

    private fun symlinks(): Boolean = runCatching {
        val l = File(tmp.root, "probe-link")
        Files.createSymbolicLink(l.toPath(), tmp.root.toPath())
        l.delete()
    }.isSuccess

    @Test fun eachKindNamesItsOwnFolders() {
        val steam = tmp.newFolder("Steam")
        val library = tmp.newFolder("library")
        File(steam, "steamapps/compatdata/10/pfx/drive_c/users/steamuser/AppData/Local").mkdirs()
        File(steam, "steamapps/compatdata/20/pfx").mkdirs()
        File(library, "steamapps").mkdirs()
        file(File(steam, "package/bins.zip.vz.abc_1"))
        file(File(steam, "package/droiddeck-installed"))
        fun names(kind: CardCaches.Kind) = CardCaches.folders(kind, listOf(steam), listOf(library)).map { it.relativeTo(tmp.root).invariantSeparatorsPath }
        assertEquals(listOf("Steam/steamapps/shadercache", "library/steamapps/shadercache"), names(CardCaches.Kind.SHADERS))
        assertEquals(listOf("Steam/steamapps/compatdata/10/pfx/drive_c/users/steamuser/AppData/Local/fex-emu"), names(CardCaches.Kind.GAME_CODE))
        assertEquals(listOf("Steam/package/bins.zip.vz.abc_1"), names(CardCaches.Kind.STEAM_UPDATES))
        assertEquals(emptyList<String>(), names(CardCaches.Kind.STEAM_ART))
        file(File(steam, "appcache/librarycache/10/abc/library_hero.jpg"), 200_000)
        file(File(steam, "appcache/librarycache/10/icon.jpg"), 900)
        assertEquals(listOf("Steam/appcache/librarycache/10/abc/library_hero.jpg"), names(CardCaches.Kind.STEAM_ART))
    }

    @Test fun onlyGamesNotPlayedForWeeksLoseTheirImageCache() {
        val now = System.currentTimeMillis()
        val (old, recent, never) = listOf("10", "20", "30").map { tmp.newFolder(it) }
        for (p in listOf(old, recent, never)) file(File(p, "pfx/.image-cache/a"))
        file(File(old, "pfx/system.reg")).setLastModified(now - 20L * 86_400_000)
        file(File(recent, "pfx/system.reg")).setLastModified(now - 3L * 86_400_000)
        CardCaches.clearImageCaches(listOf(old, recent, never), now)
        assertEquals(listOf(false, true, true), listOf(old, recent, never).map { File(it, "pfx/.image-cache/a").exists() })
    }

    @Test fun theMainSwitchLeadsUntilOneIsSetByItself() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        assertFalse(SessionPrefs.cacheOnCard(app, CardCaches.Kind.PROGRAMS))
        SessionPrefs.setOnCard(app, CardCaches.Kind.SHADERS, false)
        SessionPrefs.setAllOnCard(app, true)
        assertTrue(SessionPrefs.protonOnCard(app) && CardCaches.Kind.entries.all { SessionPrefs.cacheOnCard(app, it) })
        SessionPrefs.setOnCard(app, CardCaches.Kind.SHADERS, false)
        assertEquals(CardCaches.Kind.entries - CardCaches.Kind.SHADERS, CardCaches.Kind.entries.filter { SessionPrefs.cacheOnCard(app, it) })
        SessionPrefs.setAllOnCard(app, false)
        assertFalse(SessionPrefs.protonOnCard(app) || CardCaches.Kind.entries.any { SessionPrefs.cacheOnCard(app, it) })
        SessionPrefs.startOnCard(app)
        assertFalse(SessionPrefs.allOnCard(app))
    }

    @Test fun aSwitchThatWasTurnedOffSaysSoWhileItsFilesAreOnTheWay() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val shaders = CardCaches.Kind.SHADERS
        fun says(kind: CardCaches.Kind?) = listOf(SessionPrefs.onCard(app, kind), SessionPrefs.returning(app, kind), SessionPrefs.staysOnCard(app, kind))
        SessionPrefs.setAllOnCard(app, true)
        SessionPrefs.returnFromCard(app, shaders)
        assertEquals(listOf(true, true, false), says(shaders))
        assertEquals(listOf(true, false, true), says(null))
        SessionPrefs.setOnCard(app, shaders, false)
        assertEquals(listOf(false, false, false), says(shaders))
        SessionPrefs.returnAllFromCard(app)
        assertFalse(SessionPrefs.allOnCard(app))
        assertEquals(listOf(true, true, false), says(null))
        assertEquals(listOf(false, true, false), says(shaders))
        SessionPrefs.setOnCard(app, null, true)
        assertEquals(listOf(true, false, true), says(null))
        SessionPrefs.setAllOnCard(app, false)
        assertFalse(CardCaches.switches(app).any { SessionPrefs.onCard(app, it) || SessionPrefs.returning(app, it) })
    }

    @Test fun onlyProtonsOwnCopiesLeaveAPrefix() {
        assumeTrue(symlinks())
        val files = tmp.newFolder("pfx-files")
        val card = File(tmp.newFolder("pfx-card"), CardCaches.FOLDER).apply { mkdirs() }
        for (d in listOf(files, card)) ShadowStatFs.registerStats(d, 1 shl 20, 1 shl 20, 1 shl 20)
        val steam = File(files, "Steam")
        val windows = File(steam, "steamapps/compatdata/10/pfx/drive_c/windows")
        val builtin = ByteArray(200_000).also { "Wine builtin DLL".toByteArray().copyInto(it, 0x40) }
        for (n in listOf("system32/d3dx9_43.dll", "syswow64/d3dx9_43.dll", "system32/ntdll.dll")) file(File(windows, n)).writeBytes(builtin)
        file(File(windows, "system32/d3dx9_42.dll"), 200_000)
        fun found() = CardCaches.folders(CardCaches.Kind.WINDOWS, listOf(steam), emptyList())
        val own = setOf("system32/d3dx9_43.dll", "syswow64/d3dx9_43.dll")
        assertEquals(own, found().map { it.relativeTo(windows).invariantSeparatorsPath }.toSet())
        CardFolders.moveOut(files, found().map { it.relativeTo(files).path }, card, { CardCaches.place(card, it) })
        file(File(card, "windows-20/gone"))
        CardCaches.prune(card, found(), files)
        assertEquals(own, found().map { it.relativeTo(windows).invariantSeparatorsPath }.toSet())
        assertEquals(listOf("windows-10"), card.list()!!.toList())
        assertEquals(2, File(card, "windows-10").list()!!.size)
    }

    @Test fun steamsPicturesGoToOneFolderAndTheTidyUpKeepsThem() {
        assumeTrue(symlinks())
        val files = tmp.newFolder("art-files")
        val card = File(tmp.newFolder("art-card"), CardCaches.FOLDER).apply { mkdirs() }
        for (d in listOf(files, card)) ShadowStatFs.registerStats(d, 1 shl 20, 1 shl 20, 1 shl 20)
        val steam = File(files, "Steam")
        val pictures = listOf("10/header.jpg", "20/abc/header.jpg").map { file(File(steam, "appcache/librarycache/$it"), 200_000) }
        fun art() = CardCaches.folders(CardCaches.Kind.STEAM_ART, listOf(steam), emptyList())
        CardFolders.moveOut(files, art().map { it.relativeTo(files).path }, card, { CardCaches.place(card, it) })
        file(File(card, "art/gone"))
        assertEquals(pictures.toSet(), art().toSet())
        CardCaches.prune(card, art(), files)
        assertEquals(2, File(card, "art").listFiles()!!.count { it.length() == 200_000L })
        assertEquals(2, File(card, "art").list()!!.size)
        assertTrue(pictures.all { CardFolders.link(it) != null && it.length() == 200_000L })
    }

    @Test fun runtimesLeaveOnlyTheirX86Libraries() {
        val steam = tmp.newFolder("tools-steam")
        val common = File(steam, "steamapps/common")
        fun elf(name: String, machine: Int) = file(File(common, name), 200_000).apply {
            writeBytes(readBytes().also { byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()).copyInto(it); it[18] = machine.toByte() })
        }
        elf("SteamLinuxRuntime_sniper/files/lib/libLLVM.so.15", 62)
        elf("SteamLinuxRuntime_sniper/files/lib/libc-2.31.so", 3)
        elf("SteamLinuxRuntime_sniper/files/ab/cdef.bin", 62)
        elf("SteamLinuxRuntime_sniper/files/bin/bash", 62)
        elf("SteamLinuxRuntime_sniper/pressure-vessel-arm64/lib/libc.so.6", 183)
        file(File(common, "SteamLinuxRuntime_sniper/usr-mtree.txt.gz"), 200_000)
        file(File(common, "Steamworks Shared/_CommonRedist/vcredist/2022/VC_redist.x64.exe"), 200_000)
        elf("A Game/libgame.so", 62)
        elf("SteamLinuxRuntime_4/files/lib/libLLVM.so.19", 62)
        file(File(common, "SteamLinuxRuntime_4/.droiddeck-in-place"), 0)
        val found = CardCaches.folders(CardCaches.Kind.STEAM_TOOLS, listOf(steam), emptyList())
        assertEquals(setOf("libLLVM.so.15", "libc-2.31.so", "cdef.bin", "VC_redist.x64.exe"), found.map { it.name }.toSet())
        assertEquals(setOf("tools"), found.map { CardCaches.place(File("/card"), it.path).parentFile!!.name }.toSet())
    }

    @Test fun anEmptyFolderStandsInUntilTheCardReturns() {
        assumeTrue(symlinks())
        val files = tmp.newFolder("files")
        val card = File(tmp.newFolder("card"), CardCaches.FOLDER)
        val shaders = File(files, "Steam/steamapps/shadercache")
        file(File(shaders, "10/cache.foz"), 5_000)
        for (d in listOf(files, card.apply { mkdirs() })) ShadowStatFs.registerStats(d, 1 shl 20, 1 shl 20, 1 shl 20)
        assertEquals(5_000L, CardFolders.moveOut(files, listOf(shaders.relativeTo(files).path), card, { CardCaches.place(card, it) }))
        assertTrue(CardFolders.link(shaders) != null)

        val away = File(card.path + ".away")
        assertTrue(card.renameTo(away))
        CardCaches.standIn(shaders)
        file(File(shaders, "10/cache.foz"), 7)
        CardCaches.returnToCard(shaders, card, files)
        assertEquals("the card is still out", 7L, File(shaders, "10/cache.foz").length())

        assertTrue(away.renameTo(card))
        CardCaches.returnToCard(shaders, card, files)
        assertEquals(5_000L, File(shaders, "10/cache.foz").length())
        assertFalse(CardFolders.real(shaders))
    }

    @Test fun aFolderThatNeverMovedIsLeftAlone() {
        val files = tmp.newFolder("files")
        val card = tmp.newFolder("card")
        val updates = File(files, "Steam/package")
        file(File(updates, "a.zip"))
        file(File(CardCaches.place(card, updates.relativeTo(files).path), "old.zip"))
        CardCaches.returnToCard(updates, card, files)
        assertEquals(listOf("a.zip"), updates.list()!!.toList())
    }

    @Test
    fun theCardKeepsFoldersThatHaveAStandIn() {
        val files = tmp.newFolder("prune-files")
        val card = tmp.newFolder("prune-card")
        val away = File(files, "a/shadercache").apply { mkdirs() }
        val kept = CardCaches.place(card, away.relativeTo(files).path).apply { mkdirs() }
        val gone = CardCaches.place(card, "b/shadercache").apply { mkdirs() }
        CardCaches.prune(card, listOf(away), files)
        assertTrue(kept.isDirectory)
        assertFalse(gone.exists())
    }
}
