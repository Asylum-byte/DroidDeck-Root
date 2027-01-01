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
import java.io.InterruptedIOException
import java.nio.file.Files
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class ProtonOnCardTest {
    @get:Rule val tmp = TemporaryFolder()

    private val elf = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0)

    private fun file(f: File, bytes: Int, seed: Int = bytes) = f.apply { parentFile?.mkdirs(); writeBytes(Random(seed).nextBytes(bytes)) }

    private fun build(): File {
        val b = tmp.newFolder("DroidDeck-Proton 11-19.5")
        file(File(b, "files/lib/wine/aarch64-windows/kernel32.dll"), 1_200_000)
        file(File(b, "files/lib/wine/aarch64-windows/msxml3.dll"), 1_400_000)
        file(File(b, "files/lib/wine/aarch64-windows/wmp.dll"), 300_000)
        file(File(b, "files/lib/wine/aarch64-windows/small.dll"), 1_000)
        file(File(b, "files/lib/wine/dxvk/x86_64-windows/d3d8.dll"), 1_100_000)
        File(b, "files/lib/wine/aarch64-unix/ntdll.so").apply { parentFile?.mkdirs(); writeBytes(elf + ByteArray(2_000_000)) }
        file(File(b, "files/lib/wine/nvapi/nvapi64.dll"), 1000)
        file(File(b, "files/share/wine/gecko/wine-gecko/xul.dll"), 1_500_000)
        File(b, "files/share/wine/nls/one.nls").apply { parentFile?.mkdirs(); writeBytes(elf) }
        file(File(b, "files/share/default_pfx_arm64/drive_c/windows/globalization/icu.dat"), 1_300_000)
        return b
    }

    private fun symlinks(): Boolean = runCatching {
        val l = File(tmp.root, "probe-link")
        Files.createSymbolicLink(l.toPath(), tmp.root.toPath())
        l.delete()
    }.isSuccess

    private fun space(vararg dirs: File) = dirs.forEach { ShadowStatFs.registerStats(it, 1 shl 20, 1 shl 20, 1 shl 20) }

    private fun snapshot(dir: File): Map<String, List<Byte>> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to it.readBytes().toList() }

    private val big = listOf(
        "files/lib/wine/aarch64-windows/msxml3.dll", "files/lib/wine/aarch64-windows/wmp.dll",
        "files/lib/wine/dxvk/x86_64-windows/d3d8.dll", "files/share/wine/gecko/wine-gecko/xul.dll",
    )

    @Test
    fun bigFilesMoveButNotLinuxOnesNorWhatEveryGameLoads() {
        assertEquals(big, ProtonOnCard.movable(build()))
    }

    @Test
    fun aBuildNoGameUsesGoesWholeAndItsHotFilesComeBackWithTheFirstGame() {
        assumeTrue(symlinks())
        val b = build()
        val before = snapshot(b)
        val card = tmp.newFolder("card")
        space(b, card)
        val hot = "files/lib/wine/aarch64-windows/kernel32.dll"
        assertEquals((big + hot).sorted(), ProtonOnCard.movable(b, idle = true))
        ProtonOnCard.moveOut(b, card, idle = true)
        assertEquals(setOf(hot), ProtonOnCard.wanted(b).keys)
        CardFolders.bringBack(b, ProtonOnCard.wanted(b), { false })
        assertFalse(Files.isSymbolicLink(File(b, hot).toPath()))
        assertEquals(big, ProtonOnCard.moved(b).keys.sorted())
        assertEquals(before, snapshot(b))
    }

    @Test
    fun onlyABuildNoClientNamesIsIdle() {
        fun tool(name: String) = tmp.newFolder(name).also {
            File(it, "compatibilitytool.vdf").writeText(""""compatibilitytools" { "compat_tools" { "${name.replace(' ', '-')}" { "install_path" "." } } }""")
        }
        fun config(tool: String) = """"CompatToolMapping" { "0" { "name" "$tool" "config" "" "priority" "75" } }"""
        val builds = listOf(tool("Proton 1"), tool("Proton 2"), tool("Proton 3"))
        assertEquals(setOf(builds[0]), ProtonOnCard.idle(builds, listOf(config("Proton-2")), "Proton 3"))
        assertEquals(emptySet<File>(), ProtonOnCard.idle(builds, listOf(config("Proton-2"), null), "Proton 3"))
        assertEquals(emptySet<File>(), ProtonOnCard.idle(builds, emptyList(), "Proton 3"))
    }

    @Test
    fun filesGoToTheCardBehindLinksAndComeBackWhole() {
        assumeTrue(symlinks())
        val b = build()
        val card = tmp.newFolder("card", "proton")
        space(card, b)
        val before = snapshot(b)
        val moved = ProtonOnCard.moveOut(b, card)
        assertEquals(4_300_000L, moved)
        assertEquals(big.toSet(), ProtonOnCard.moved(b).keys)
        assertEquals(big.size, File(card, b.name).listFiles()!!.count { it.isFile })
        assertFalse(Files.isSymbolicLink(File(b, "files/lib/wine/aarch64-windows/kernel32.dll").toPath()))
        assertEquals(before, snapshot(b))
        assertEquals(emptyList<String>(), ProtonOnCard.movable(b))

        assertEquals(moved, ProtonOnCard.bringBack(b))
        assertTrue(ProtonOnCard.moved(b).isEmpty())
        assertFalse(Files.isSymbolicLink(File(b, big[0]).toPath()))
        assertEquals(0, card.walkTopDown().count { it.isFile })
        assertEquals(before, snapshot(b))
    }

    @Test
    fun aFolderAnOlderVersionMovedWholeIsSplit() {
        assumeTrue(symlinks())
        val b = build()
        val card = tmp.newFolder("card", "proton")
        space(card, b)
        val before = snapshot(b)
        CardFolders.moveOut(b, listOf("files/lib/wine/aarch64-windows"), card, { File(card, "${b.name}/$it") })
        assertEquals(setOf("files/lib/wine/aarch64-windows"), ProtonOnCard.moved(b).keys)
        ProtonOnCard.splitFolders(b, card) { false }
        assertEquals(big.toSet(), ProtonOnCard.moved(b).keys)
        assertEquals(before, snapshot(b))
    }

    @Test
    fun aFolderOnACardThatIsOutIsNotTakenForSplit() {
        assumeTrue(symlinks())
        val b = build()
        val card = tmp.newFolder("card", "proton")
        space(card, b)
        CardFolders.moveOut(b, listOf("files/lib/wine/aarch64-windows"), card, { File(card, "${b.name}/$it") })
        val away = File(tmp.root, "away")
        assertTrue(File(card, b.name).renameTo(away))
        assertFalse(ProtonOnCard.splitFolders(b, card) { false })
        assertTrue(away.renameTo(File(card, b.name)))
        assertTrue(ProtonOnCard.splitFolders(b, card) { false })
        assertEquals(big.toSet(), ProtonOnCard.moved(b).keys)
    }

    @Test
    fun aSessionThatStartsStopsAMoveAtOnce() {
        assumeTrue(symlinks())
        val b = build()
        val card = tmp.newFolder("card", "proton")
        space(card, b)
        ProtonOnCard.moveOut(b, card)
        var asked = 0
        val stop = { asked++; true }
        for (move in listOf({ ProtonOnCard.splitFolders(b, card, stop); Unit }, { ProtonOnCard.bringBack(b, stop); Unit })) {
            asked = 0
            assertTrue(runCatching(move).exceptionOrNull() is InterruptedIOException)
            assertEquals(1, asked)
        }
        assertEquals(big.toSet(), ProtonOnCard.moved(b).keys)
    }

    @Test
    fun aMoveStoppedInTheMiddleOfAFileIsDoneAgain() {
        assumeTrue(symlinks())
        val b = build()
        val before = snapshot(b)
        val card = tmp.newFolder("card", "proton")
        space(card, b)
        var asked = 0
        assertTrue(runCatching { ProtonOnCard.moveOut(b, card, { ++asked > 3 }) }.exceptionOrNull() is InterruptedIOException)
        assertEquals(before, snapshot(b))
        ProtonOnCard.moveOut(b, card)
        assertEquals(big.toSet(), ProtonOnCard.moved(b).keys)
        assertEquals(before, snapshot(b))
        assertEquals(big.size, card.walkTopDown().count { it.isFile })
    }

    @Test
    fun aFullCardStopsBeforeAnythingMoves() {
        val b = build()
        val card = tmp.newFolder("small", "proton")
        ShadowStatFs.registerStats(card, 100, 100, 100)
        val before = snapshot(b)
        try {
            ProtonOnCard.moveOut(b, card)
            throw AssertionError("moveOut should stop")
        } catch (e: CardFolders.NoSpace) {
            assertTrue(e.needed > 3_000_000)
        }
        assertEquals(before, snapshot(b))
        assertTrue(ProtonOnCard.moved(b).isEmpty())
    }

    @Test
    fun aMoveCutShortIsPutRight() {
        val b = build()
        val wine = File(b, "files/lib/wine")
        File(wine, "aarch64-windows").renameTo(File(wine, "aarch64-windows.dd-leaving"))
        File(wine, "nvapi/nvapi64.dll").renameTo(File(wine, "nvapi/nvapi64.dll.dd-leaving"))
        file(File(wine, "dxvk.dd-copying/x86_64-windows/d3d8.dll"), 10)
        ProtonOnCard.recover(b)
        assertTrue(File(wine, "aarch64-windows/kernel32.dll").isFile)
        assertFalse(File(wine, "aarch64-windows.dd-leaving").exists())
        assertFalse(File(wine, "dxvk.dd-copying").exists())
        assertEquals(1_100_000L, File(wine, "dxvk/x86_64-windows/d3d8.dll").length())
        assertEquals(1000L, File(wine, "nvapi/nvapi64.dll").length())
    }

    @Test
    fun theCardKeepsOnlyBuildsThatAreInstalled() {
        val card = tmp.newFolder("c", "proton")
        val kept = tmp.newFolder("DroidDeck-Proton 11-19.5")
        file(File(card, "DroidDeck-Proton 11-19.4/files/lib/wine/x.dll"), 10)
        file(File(card, "DroidDeck-Proton 11-19.5/files/lib/wine/x.dll"), 10)
        ProtonOnCard.prune(card, listOf(kept))
        assertEquals(listOf("DroidDeck-Proton 11-19.5"), card.list()!!.toList())
        assertTrue(File(card, "DroidDeck-Proton 11-19.5/files/lib/wine/x.dll").isFile)
    }
}
