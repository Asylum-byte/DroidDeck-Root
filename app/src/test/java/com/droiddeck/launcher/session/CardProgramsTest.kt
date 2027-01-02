package com.droiddeck.launcher.session

import com.droiddeck.launcher.runtime.RuntimeHealth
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class CardProgramsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(f: File, bytes: Int, head: ByteArray = ByteArray(0)) = f.apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(bytes) { it.toByte() }.also { head.copyInto(it) })
    }

    /** The start of a 64-bit ELF file with one program header of [type]. */
    private fun elf(type: Int, machine: Short = 62): ByteArray = ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1))
        putShort(18, machine)
        putLong(32, 64)
        putShort(54, 56)
        putShort(56, 1)
        putInt(64, type)
    }.array()

    private val library = elf(1)
    private val arm = elf(1, 183)
    private val program = elf(3)

    private fun symlinks(): Boolean = runCatching {
        val l = File(tmp.root, "probe-link")
        Files.createSymbolicLink(l.toPath(), tmp.root.toPath())
        l.delete()
    }.isSuccess

    private fun names(files: List<File>, base: File) = files.map { it.relativeTo(base).invariantSeparatorsPath }.toSet()

    @Test fun librariesAndDataMoveAndProgramsStay() {
        val root = tmp.newFolder("linuxfs")
        val lib = File(root, "usr/lib/aarch64-linux-gnu")
        file(File(lib, "libLLVM.so.20.1"), 2_200_000, arm)
        file(File(lib, "libX11.so.6.4.0"), 1_900_000, arm)
        file(File(root, "usr/lib/i386-linux-gnu/libX11.so.6.4.0"), 300_000, library)
        file(File(root, "usr/share/fonts/truetype/noto/NotoSans-Bold.ttf"), 300_000)
        file(File(lib, "libsmall.so.1"), 100_000, library)
        file(File(lib, "libc.so.6"), 300_000, program)
        file(File(lib, "libstdc++.so.6.0.34"), 300_000, library)
        file(File(root, "usr/bin/gamescope"), 300_000, program)
        file(File(root, "usr/bin/static-tool"), 300_000, library)
        file(File(root, "usr/bin/script"), 300_000, "#!/bin/sh\n".toByteArray())
        file(File(root, "usr/local/lib/libours.so"), 300_000, library)
        file(File(root, "usr/lib/python3.14/big.pyc"), 100_000)
        file(File(root, "usr/lib/locale/C.utf8/LC_CTYPE"), 100_000)
        file(File(root, "usr/lib/locale/aa_DJ.utf8/LC_CTYPE"), 100_000)
        file(File(root, "usr/share/icons/theme.cache"), 100_000)
        file(File(root, "usr/share/small"), 10_000)
        file(File(root, "etc/big"), 100_000)
        file(File(root, "root/save"), 100_000)
        val steam = File(root, "root/.local/share/Steam")
        file(File(steam, "steamrtarm64/steamui.so"), 300_000, library)
        file(File(steam, "steamrtarm64/steam"), 300_000, program)
        file(File(steam, "userdata/1/save"), 100_000)
        file(File(steam, "config/htmlcache/data_1"), 100_000)
        val common = File(steam, "steamapps/common")
        file(File(common, "SteamLinuxRuntime_4/.droiddeck-in-place"), 0)
        file(File(common, "SteamLinuxRuntime_4/files/libSDL3.so"), 300_000, library)
        file(File(common, "SteamLinuxRuntime_sniper/files/libSDL3.so"), 300_000, library)
        val proton = File(steam, "compatibilitytools.d/Proton")
        file(File(proton, "files/lib/wine/aarch64-unix/ntdll.so"), 300_000, library)
        file(File(proton, "files/lib/wine/aarch64-windows/d3dx9.dll"), 300_000, "MZ".toByteArray())
        assertEquals(
            setOf(
                "usr/lib/aarch64-linux-gnu/libLLVM.so.20.1", "usr/lib/locale/aa_DJ.utf8/LC_CTYPE", "usr/share/icons/theme.cache",
                "usr/lib/i386-linux-gnu/libX11.so.6.4.0", "root/.local/share/Steam/steamapps/common/SteamLinuxRuntime_4/files/libSDL3.so",
                "root/.local/share/Steam/steamrtarm64/steamui.so", "root/.local/share/Steam/compatibilitytools.d/Proton/files/lib/wine/aarch64-unix/ntdll.so",
            ),
            names(CardPrograms.files(root, listOf(steam), listOf(proton)), root),
        )
    }

    private class Setup(val files: File, val card: File) {
        val root = File(files, "linuxfs")
        fun found() = CardPrograms.files(root, emptyList(), emptyList())
        fun missing() = CardPrograms.missing(files, ::found)
        fun moveOut() = CardFolders.moveOut(files, found().map { it.relativeTo(files).path }, card, { CardPrograms.place(card, it) })
    }

    private fun setup(): Setup {
        assumeTrue(symlinks())
        val files = tmp.newFolder("data")
        val card = File(tmp.newFolder("card"), "files/${CardPrograms.FOLDER}").apply { mkdirs() }
        for (d in listOf(files, card)) ShadowStatFs.registerStats(d, 1 shl 20, 1 shl 20, 1 shl 20)
        return Setup(files, card)
    }

    @Test fun aFileKeepsItsTimeAndComesBack() {
        val s = setup()
        val lib = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        val time = 1_700_000_001_000L
        lib.setLastModified(time)
        val bytes = lib.readBytes()
        assertEquals(300_000L, s.moveOut())
        assertTrue(Files.isSymbolicLink(lib.toPath()))
        assertEquals(time, lib.lastModified())
        assertEquals(listOf(lib), s.found())
        assertEquals(emptyList<String>(), RuntimeHealth.brokenLibraryLinks(s.root))

        CardPrograms.settled(s.files, s.root, s.found(), true)
        assertFalse(s.missing())
        assertTrue(File(s.root, "var/cache/droiddeck-card-code").isDirectory)
        val away = File(s.card.path + "-away")
        assertTrue(s.card.renameTo(away))
        assertTrue(s.missing())
        assertEquals(listOf("liba.so"), RuntimeHealth.brokenLibraryLinks(s.root))
        assertTrue(away.renameTo(s.card))

        CardFolders.bringBack(s.files, mapOf(lib.relativeTo(s.files).path to CardPrograms.onCard(lib)!!))
        CardPrograms.settled(s.files, s.root, s.found(), false)
        assertFalse(Files.isSymbolicLink(lib.toPath()))
        assertEquals(time, lib.lastModified())
        assertTrue(bytes.contentEquals(lib.readBytes()))
        assertEquals(0, s.card.list()!!.size)
        assertFalse(s.missing())
        assertFalse(File(s.root, "var/cache/droiddeck-card-code").exists())
    }

    @Test fun aMoveCutShortBeforeItsFirstFileNeedsNoCard() {
        val s = setup()
        val lib = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        CardPrograms.starting(s.files, s.root, s.card)
        assertTrue(s.card.renameTo(File(s.card.path + "-away")))
        assertFalse(s.missing())
        lib.delete()
        Files.createSymbolicLink(lib.toPath(), File(s.card, "1-liba.so").toPath())
        assertTrue(s.missing())
    }

    @Test fun aFileThatWouldStayInsideNowStillComesBack() {
        val s = setup()
        val name = "usr/lib/locale/${java.util.Locale.getDefault().toString().take(5)}.utf8/LC_CTYPE"
        val locale = file(File(s.root, name), 100_000)
        assertEquals(emptyList<File>(), s.found())
        locale.delete()
        Files.createSymbolicLink(locale.toPath(), file(File(s.card, "1-LC_CTYPE"), 100_000).toPath())
        assertEquals(listOf(locale), s.found())
    }

    @Test fun namesThatDifferOnlyInCaseGetTheirOwnPlaces() {
        val card = File("/card")
        val (one, other) = listOf("dir/A.bin", "dir/a.bin").map { CardPrograms.place(card, it).name.lowercase() }
        assertTrue(one != other)
        val (big, small) = listOf("files/share/A.dll", "files/share/a.dll").map { ProtonOnCard.place(card, File("Proton"), it).name.lowercase() }
        assertTrue(big != small)
    }

    @Test fun twoLinksToOneFileBothComeBack() {
        val s = setup()
        val lib = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        s.moveOut()
        val target = CardPrograms.onCard(lib)!!
        val other = File(s.root, "usr/lib/libb.so")
        Files.createSymbolicLink(other.toPath(), target.toPath())
        CardFolders.bringBack(s.files, listOf(lib, other).associate { it.relativeTo(s.files).path to target })
        assertEquals(300_000L, lib.length())
        assertEquals(300_000L, other.length())
        assertFalse(target.exists())
    }

    @Test fun aLinkInAnyPlaceIsFound() {
        val s = setup()
        val lib = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        s.moveOut()
        val game = File(s.root, "root/game/liba.so").apply { parentFile!!.mkdirs() }
        Files.createSymbolicLink(game.toPath(), CardPrograms.onCard(lib)!!.toPath())
        Files.createSymbolicLink(File(s.root, "root/game/other").toPath(), s.card.toPath())
        val links = CardPrograms.linksBelow(s.files) { false }
        assertTrue(links.whole)
        assertEquals(setOf(lib, game), links.found.toSet())
    }

    @Test fun aFileThatWasRenamedAsideKeepsItsContents() {
        val s = setup()
        val lib = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        s.moveOut()
        val aside = File(s.root, "usr/lib/liba.so.bak")
        Files.move(lib.toPath(), aside.toPath())
        file(lib, 400_000, library)
        val rel = lib.relativeTo(s.files).path
        CardFolders.moveOut(s.files, listOf(rel), s.card, CardPrograms.freePlace(s.card) { CardPrograms.linksBelow(s.files) { false } })
        assertEquals(300_000L, aside.length())
        assertEquals(400_000L, lib.length())
        // Nothing needs the first one any more, so its place is used again
        aside.delete()
        lib.delete()
        file(lib, 500_000, library)
        CardFolders.moveOut(s.files, listOf(rel), s.card, CardPrograms.freePlace(s.card) { CardPrograms.linksBelow(s.files) { false } })
        assertEquals(CardPrograms.place(s.card, rel), CardPrograms.onCard(lib))
        assertEquals(500_000L, lib.length())
    }

    @Test fun theTidyUpDoesNotTakeAnUpdatedFileForAMissingCard() {
        val s = setup()
        val first = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        val second = file(File(s.root, "usr/lib/libb.so"), 300_000, library)
        s.moveOut()
        CardPrograms.settled(s.files, s.root, listOf(first, second), true)
        first.delete()
        file(first, 300_000, library)
        CardPrograms.prune(s.card, s.files, { listOf(second) }) { false }
        assertEquals(1, s.card.list()!!.size)
        assertFalse(s.missing())
        s.card.renameTo(File(s.card.parentFile, "away"))
        assertTrue(s.missing())
    }

    @Test fun downloadsThatLostFilesAreFetchedAgain() {
        val s = setup()
        val steam = File(s.root, "root/.local/share/Steam")
        val apps = File(steam, "steamapps")
        val store = File(s.root, "opt/droiddeck/wincomponents")
        val lost = listOf(File(apps, "common/SteamLinuxRuntime_sniper/files/liba.so"), File(store, "vcrun/x64/big.dll"))
        val whole = listOf(File(apps, "common/SteamLinuxRuntime_4/files/liba.so"), File(store, "vb6/x86/big.dll"))
        for (f in lost + whole) file(f, 300_000, library)
        file(File(apps, "common/Some Game/big"), 300_000)
        for ((id, dir) in listOf("1" to "SteamLinuxRuntime_sniper", "2" to "SteamLinuxRuntime_4", "3" to "Some Game")) {
            File(apps, "appmanifest_$id.acf").writeText("\"AppState\"\n{\n\t\"installdir\"\t\t\"$dir\"\n}\n")
        }
        CardFolders.moveOut(s.files, lost.map { it.relativeTo(s.files).path }, s.card, { CardPrograms.place(s.card, it) })
        assertEquals(emptyList<File>(), CardCaches.incomplete(listOf(steam), store))
        s.card.renameTo(File(s.card.parentFile, "away"))
        val gone = CardCaches.incomplete(listOf(steam), store)
        assertEquals(setOf("SteamLinuxRuntime_sniper", "vcrun"), gone.map { it.name }.toSet())
        gone.forEach(CardCaches::forget)
        assertEquals(setOf("SteamLinuxRuntime_4", "Some Game"), File(apps, "common").list()!!.toSet())
        assertEquals(setOf("common", "appmanifest_2.acf", "appmanifest_3.acf"), apps.list()!!.toSet())
        assertEquals(listOf("vb6"), store.list()!!.toList())
    }

    @Test fun theCardKeepsAFileThatOtherLinksMayNeed() {
        val s = setup()
        val lib = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        s.moveOut()
        val target = CardPrograms.onCard(lib)!!
        CardFolders.bringBack(s.files, mapOf(lib.relativeTo(s.files).path to target), clears = false)
        assertTrue(CardFolders.real(lib) || lib.isFile && CardPrograms.onCard(lib) == null)
        assertTrue(target.exists())
    }

    @Test fun theTidyUpKeepsWhatAnyLinkStillNeeds() {
        val s = setup()
        val lib = file(File(s.root, "usr/lib/liba.so"), 300_000, library)
        val gone = file(File(s.root, "usr/lib/libgone.so"), 300_000, library)
        val moved = file(File(s.root, "usr/lib/libmoved.so"), 300_000, library)
        s.moveOut()
        gone.delete()
        val elsewhere = File(s.root, "root/kept/libmoved.so").apply { parentFile!!.mkdirs() }
        Files.move(moved.toPath(), elsewhere.toPath())
        file(File(s.card, "1-half.so${CardFolders.COPYING}"), 10)
        CardPrograms.prune(s.card, s.files, { s.found() }) { false }
        assertEquals(setOf(CardPrograms.onCard(lib)!!.name, CardPrograms.onCard(elsewhere)!!.name), s.card.list()!!.toSet())
    }

    @Test fun codeNobodyUsesGoes() {
        val root = tmp.newFolder("system")
        val day = 24L * 3600 * 1000
        val now = System.currentTimeMillis()
        for ((name, age) in listOf("new" to 0L, "recent" to 2 * day, "old" to 5 * day)) {
            file(File(root, "var/cache/droiddeck-card-code/$name"), 10).setLastModified(now - age)
        }
        CardPrograms.tidyCode(root)
        assertEquals(setOf("new", "recent"), File(root, "var/cache/droiddeck-card-code").list()!!.toSet())
    }
}
