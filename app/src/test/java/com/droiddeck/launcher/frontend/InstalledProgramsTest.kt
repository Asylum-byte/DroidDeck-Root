package com.droiddeck.launcher.frontend

import com.droiddeck.launcher.storage.SteamStorage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InstalledProgramsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefix by lazy { tmp.newFolder("compatdata", "2147483650", "pfx") }
    private val desktop = "users/Public/Desktop"

    private fun file(path: String, data: ByteArray = ByteArray(8)): File =
        File(prefix, "drive_c/$path").apply { parentFile!!.mkdirs(); writeBytes(data) }

    /** A shortcut with its target in the link info and its arguments as Unicode, as Windows installers write them. */
    private fun link(target: String, arguments: String = ""): ByteArray {
        val path = target.toByteArray(Charsets.ISO_8859_1) + 0
        val info = 28 + path.size + 1
        val text = arguments.toByteArray(Charsets.UTF_16LE)
        val b = ByteBuffer.allocate(0x4C + info + if (arguments.isEmpty()) 0 else 2 + text.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 0x4C).putInt(4, 0x00021401).putInt(20, 0x2 or 0x80 or if (arguments.isEmpty()) 0 else 0x20)
        b.position(0x4C)
        b.putInt(info).putInt(28).putInt(1).putInt(0).putInt(28).putInt(0).putInt(28 + path.size).put(path).put(0)
        if (arguments.isNotEmpty()) b.putShort(arguments.length.toShort()).put(text)
        return b.array()
    }

    private fun found(install: () -> Unit): List<InstalledPrograms.Program> {
        InstalledPrograms.start(app, prefix)
        install()
        return InstalledPrograms.found(InstalledPrograms.take(app)!!) { File(it) }
    }

    @Test fun newShortcutsAreThePrograms() {
        file("Program Files/Old/old.exe")
        file("$desktop/Old.lnk", link("C:\\Program Files\\Old\\old.exe"))
        val programs = found {
            file("Program Files/New Game/Bin/Game.exe")
            file("Program Files/New Game/unins000.exe")
            file("windows/system32/notepad.exe")
            file("$desktop/New Game.lnk", link("C:\\program files\\new game\\bin\\GAME.EXE", "-windowed"))
            file("ProgramData/Microsoft/Windows/Start Menu/Programs/New/New Game.lnk", link("C:\\Program Files\\New Game\\Bin\\Game.exe"))
            file("ProgramData/Microsoft/Windows/Start Menu/Programs/New/Uninstall.lnk", link("C:\\Program Files\\New Game\\unins000.exe"))
            file("$desktop/Notepad.lnk", link("C:\\windows\\system32\\notepad.exe"))
        }
        assertEquals(listOf("New Game"), programs.map { it.name })
        assertEquals("Game.exe", programs.single().exe.name)
        assertEquals("-windowed", programs.single().arguments)
    }

    @Test fun aFolderIsOfferedOnceWithTheProgramOnTheDesktop() {
        val programs = found {
            for (name in listOf("Suite/Main.exe", "Suite/Config.exe", "Suite/bin/Tool.exe", "Other/Other.exe")) file("Program Files/$name")
            val menu = "ProgramData/Microsoft/Windows/Start Menu/Programs"
            file("$menu/Config.lnk", link("C:\\Program Files\\Suite\\Config.exe"))
            file("$menu/Tool.lnk", link("C:\\Program Files\\Suite\\bin\\Tool.exe"))
            file("$menu/Other.lnk", link("C:\\Program Files\\Other\\Other.exe"))
            file("$desktop/Suite.lnk", link("C:\\Program Files\\Suite\\Main.exe"))
        }
        assertEquals(setOf("Suite", "Other"), programs.mapTo(HashSet()) { it.name })
    }

    @Test fun anInstallerWithoutShortcutsIsFoundByItsFolder() {
        file("Program Files/Old/old.exe")
        val programs = found { file("Program Files (x86)/Tool/Tool.exe") }
        assertEquals(listOf("Tool" to "Tool.exe"), programs.map { it.name to it.exe.name })
        assertTrue(found {}.isEmpty())
        assertNull(InstalledPrograms.take(app))
    }

    @Test fun aNewPrefixAloneOffersNothing() {
        assertTrue(found {
            file("Program Files (x86)/Steam/steam.exe")
            file("Program Files/Internet Explorer/iexplore.exe")
            file("windows/system32/steam.exe")
        }.isEmpty())
    }

    @Test fun theLibraryEntryStaysInItsPrefix() {
        val options = InstalledPrograms.launchOptions("/root/.local/share/Steam/steamapps/compatdata/2147483650", "-windowed")
        assertEquals(2147483650L, SteamStorage.sharedPrefixId(options))
        assertTrue(options.endsWith("%command% -windowed"))
        assertEquals("480", SteamStorage.sharedPrefix(InstalledPrograms.launchOptions("/lib/steamapps/compatdata/480", "")))
    }

    @Test fun anUpdateGoesWhereTheFirstVersionWent() {
        val id = InstalledPrograms.prefixId(File("/d/setup_game_1.0.exe"))
        assertEquals(id, InstalledPrograms.prefixId(File("/other/setup_game_2.3.1.exe")))
        assertEquals(id, SteamStorage.shortcutId(id.toString()))
    }

    @Test fun installersAreToldFromGames() {
        fun exe(name: String, text: String = "") = File(tmp.root, name).apply { writeBytes("MZ$text".toByteArray()) }
        for (name in listOf("setup.exe", "setup_witcher_3.exe", "GameInstaller.exe", "app.msi")) assertTrue(name, WindowsInstaller.looksLike(exe(name)))
        assertTrue(WindowsInstaller.looksLike(exe("Thing-1.2.exe", "....Nullsoft.NSIS.exehead")))
        for (name in listOf("Game.exe", "Reinstalled.exe", "Setupia.exe")) assertFalse(name, WindowsInstaller.looksLike(exe(name)))
    }
}
