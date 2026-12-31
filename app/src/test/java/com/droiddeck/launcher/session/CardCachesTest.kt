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
