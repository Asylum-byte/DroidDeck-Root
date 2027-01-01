package com.droiddeck.launcher.runtime

import com.droiddeck.launcher.R
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppImageManagerTest {
    private lateinit var dir: File

    @Before fun setUp() { dir = Files.createTempDirectory("appimage").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun image(machine: Int, type: Int = 2, magic: Boolean = true): File {
        val b = ByteArray(64)
        b[0] = 0x7f; b[1] = 'E'.code.toByte(); b[2] = 'L'.code.toByte(); b[3] = 'F'.code.toByte()
        if (magic) { b[8] = 'A'.code.toByte(); b[9] = 'I'.code.toByte(); b[10] = type.toByte() }
        b[18] = (machine and 0xff).toByte(); b[19] = (machine shr 8).toByte()
        return File(dir, "x.AppImage").apply { writeBytes(b) }
    }

    @Test fun jackifysMenuEntryStartsItThroughItsGuard() {
        val app = File(dir, "jackify").apply { mkdirs() }
        File(app, "name").writeText("Jackify\n")
        File(app, UserApps.GITHUB_REPO).writeText("omni-guides/jackify\n")
        val entry = AppImageManager.menuText(app)
        assertTrue(entry, entry.contains("\nExec=${JackifyApp.HELPER} start ${AppImageManager.GUEST_DIR}/jackify\n"))
        File(app, UserApps.GITHUB_REPO).writeText("someone/else\n")
        assertTrue(AppImageManager.menuText(app).contains("\nExec=${AppImageManager.LAUNCHER} ${AppImageManager.GUEST_DIR}/jackify %U\n"))
        File(app, UserApps.GITHUB_REPO).delete()
        assertTrue(AppImageManager.menuText(app).contains("\nExec=${AppImageManager.LAUNCHER} ${AppImageManager.GUEST_DIR}/jackify %U\n"))
    }

    @Test fun anOlderJackifyMenuEntryIsRewrittenAndOthersAreLeft() {
        val app = File(dir, "jackify").apply { File(this, "app").mkdirs() }
        File(app, "name").writeText("Jackify\n")
        File(app, UserApps.GITHUB_REPO).writeText("Omni-guides/Jackify\n")
        val entry = File(dir, "droiddeck-appimage-jackify.desktop")
        val old = "[Desktop Entry]\nExec=${AppImageManager.LAUNCHER} ${AppImageManager.GUEST_DIR}/jackify %U\n"
        entry.writeText(old)
        assertTrue(AppImageManager.refreshJackifyMenu(entry, app))
        assertEquals(AppImageManager.menuText(app), entry.readText())
        assertFalse(AppImageManager.refreshJackifyMenu(entry, app))
        File(app, UserApps.GITHUB_REPO).writeText("someone/else\n")
        entry.writeText(old)
        assertFalse(AppImageManager.refreshJackifyMenu(entry, app))
        assertEquals(old, entry.readText())
        entry.delete()
        File(app, UserApps.GITHUB_REPO).writeText("Omni-guides/Jackify\n")
        assertFalse(AppImageManager.refreshJackifyMenu(entry, app))
        assertFalse(entry.exists())
    }

    @Test fun acceptsAnArm64TypeTwoImage() = assertNull(AppImageManager.problem(image(183)))

    @Test fun acceptsAnX86_64ImageForFex() = assertNull(AppImageManager.problem(image(62)))

    @Test fun acceptsAnI386ImageForFex() = assertNull(AppImageManager.problem(image(3)))

    @Test fun refusesOtherProcessors() = assertTrue(AppImageManager.problem(image(40))!!.text == R.string.appimg_wrong_arch)

    @Test fun refusesTypeOne() = assertTrue(AppImageManager.problem(image(183, type = 1))!!.text == R.string.appimg_wrong_type)

    @Test fun refusesAPlainProgram() = assertTrue(AppImageManager.problem(image(183, magic = false))!!.text == R.string.appimg_not_appimage)

    @Test fun refusesSomethingElse() {
        val f = File(dir, "notes.AppImage").apply { writeText("hello, this is not a program at all") }
        assertTrue(AppImageManager.problem(f)!!.text == R.string.appimg_not_linux)
    }

    @Test fun idsAreTidyAndUnique() {
        assertEquals("some-app-1-2-aarch64", AppImageManager.idFor("Some_App-1.2-aarch64.AppImage", emptySet()))
        assertEquals("some-app-2", AppImageManager.idFor("Some App.AppImage", setOf("some-app")))
    }

    @Test fun readsTheMainDesktopGroup() {
        val entry = "[Desktop Entry]\nName=Duck\nName[de]=Ente\nIcon=duck\n[Desktop Action x]\nName=Other\n"
        assertEquals("Duck", AppImageManager.desktopKey(entry, "Name"))
        assertEquals("duck", AppImageManager.desktopKey(entry, "Icon"))
        assertNull(AppImageManager.desktopKey(entry, "Comment"))
    }
}
