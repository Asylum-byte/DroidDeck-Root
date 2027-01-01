package com.droiddeck.launcher.mods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThunderstoreRulesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun route(path: String, tracking: String, types: String = "", fallback: Boolean = false) =
        """{"route":"$path","defaultFileExtensions":[$types],"trackingMethod":"$tracking","subRoutes":[],"isDefaultLocation":$fallback}"""

    private val routes = listOf(
        route("BepInEx/plugins", "subdir", """".dll"""", fallback = true), route("BepInEx/core", "subdir"), route("BepInEx/patchers", "subdir"),
        route("BepInEx/monomod", "subdir", """".mm.dll""""), route("BepInEx/config", "none"),
    ).joinToString(",")

    private val rules = ThunderstoreRules.parse("""{"games":{
        "sample":{"r2modman":[
          {"gameInstanceType":"server","packageLoader":"bepinex","exeNames":["Server.exe"],"distributions":[{"platform":"steam","identifier":"11"}],"installRules":[$routes]},
          {"gameInstanceType":"game","packageLoader":"bepinex","exeNames":["Sample.exe","Sample.x86_64"],
           "distributions":[{"platform":"steam","identifier":"10"},{"platform":"other","identifier":"x"}],"installRules":[$routes]}]},
        "listed-only":{"r2modman":null}},
        "modloaderPackages":[{"packageId":"Team-LoaderPack","rootFolder":"LoaderPack","loader":"bepinex"},{"packageId":"Team-Flat","rootFolder":"","loader":"bepinex"},
          {"packageId":"Team-Other","rootFolder":"Other","loader":"northstar"}]}""")
    private val game = rules.game("sample")!!

    private fun plan(pkg: String, vararg paths: String) = rules.plan(game, pkg, paths.toList()).files

    @Test fun aGameIsFoundByItsSteamId() {
        assertEquals("sample", rules.ofSteam(10))
        assertNull(rules.ofSteam(11))
        assertNull(rules.game("listed-only"))
        assertEquals(ThunderstoreRules.BEPINEX, game.loader)
    }

    @Test fun aLoadersFolderGoesBesideTheProgram() {
        assertTrue(rules.isLoader("team-loaderpack"))
        assertEquals(
            mapOf("LoaderPack/winhttp.dll" to "winhttp.dll", "LoaderPack/BepInEx/core/BepInEx.dll" to "BepInEx/core/BepInEx.dll"),
            plan("Team-LoaderPack", "LoaderPack/winhttp.dll", "LoaderPack/BepInEx/core/BepInEx.dll", "manifest.json", "icon.png"),
        )
        assertEquals(mapOf("winhttp.dll" to "winhttp.dll"), plan("Team-Flat", "winhttp.dll", "README.md"))
    }

    @Test fun aModsFilesGoWhereR2modmanPutsThem() {
        assertEquals("BepInEx/plugins/A-Mod/Mod.dll", plan("A-Mod", "Mod.dll").values.single())
        assertEquals("BepInEx/plugins/A-Mod/Mod/Mod.dll", plan("A-Mod", "BepInEx/plugins/Mod/Mod.dll").values.single())
        assertEquals("BepInEx/patchers/A-Mod/Patch.dll", plan("A-Mod", "patchers/Patch.dll").values.single())
        assertEquals("BepInEx/monomod/A-Mod/Game.mm.dll", plan("A-Mod", "Game.mm.dll").values.single())
        assertEquals("BepInEx/config/mod.cfg", plan("A-Mod", "config/mod.cfg").values.single())
        assertEquals("BepInEx/plugins/A-Mod/sound.ogg", plan("A-Mod", "Assets/Sounds/sound.ogg").values.single())
        assertEquals(setOf("config/mod.cfg"), rules.plan(game, "A-Mod", listOf("config/mod.cfg", "Mod.dll")).settings)
    }

    @Test fun theLoaderGoesWhereTheWindowsProgramIs() {
        val dir = tmp.newFolder("game")
        assertNull(ThunderstoreRules.programFolder(dir, game))
        File(dir, "Sample.x86_64").writeText("")
        assertNull(ThunderstoreRules.programFolder(dir, game))
        File(dir, "bin").mkdirs()
        File(dir, "bin/sample.exe").writeText("")
        assertEquals("bin", ThunderstoreRules.programFolder(dir, game))
        File(dir, "bin/sample.exe").delete()
        File(dir, "Renamed.exe").writeText("")
        assertEquals("", ThunderstoreRules.programFolder(dir, game))
    }
}
