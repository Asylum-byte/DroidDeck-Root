package com.droiddeck.launcher.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NexusLayoutTest {
    private fun game(vararg folders: String) = java.nio.file.Files.createTempDirectory("game").toFile().apply {
        for (f in folders) java.io.File(this, f).mkdirs()
        deleteOnExit()
    }

    private fun placed(dir: java.io.File, vararg paths: String, archive: String = "mod.zip") =
        (NexusLayout.plan("", paths.toList(), archive, dir) as NexusLayout.Plan.Files).files

    @Test
    fun unrealPaksGoInTheProjectsModsFolder() {
        val dir = game("Engine/Binaries", "SparkingZERO/Content/Paks", "SparkingZERO/Binaries/Win64")
        assertEquals(
            mapOf(
                "Cool/goku_P.pak" to "SparkingZERO/Content/Paks/~mods/goku_P.pak",
                "Cool/extra/hair_P.utoc" to "SparkingZERO/Content/Paks/~mods/extra/hair_P.utoc",
            ),
            placed(dir, "Cool/goku_P.pak", "Cool/extra/hair_P.utoc", "Cool/readme.txt", "Cool/preview.png"),
        )
        assertEquals("SparkingZERO/Content/Paks/~mods/a/b.pak", placed(dir, "~mods/a/b.pak").values.single())
        assertEquals("SparkingZERO/Content/Paks/LogicMods/b.pak", placed(dir, "x/LogicMods/b.pak").values.single())
        assertEquals("SparkingZERO/Content/Paks/~mods/b.pak", placed(dir, "Mod/SparkingZERO/Content/Paks/~mods/b.pak").values.single())
        assertEquals("SparkingZERO/Binaries/Win64/dwmapi.dll", placed(dir, "Binaries/Win64/dwmapi.dll").values.single())
    }

    @Test
    fun unrealPluginsGoInTheProjectsModsAndAsiFilesInPlugins() {
        val dir = game("SparkingZERO/Content/Paks")
        val pak = "Content/Paks/Windows/TurlesSparkingZERO-Windows.pak"
        val expected = setOf("SparkingZERO/Mods/Turles/Turles.uplugin", "SparkingZERO/Mods/Turles/$pak", "SparkingZERO/Binaries/Win64/plugins/Turles.asi")
        assertEquals(expected, placed(dir, "SparkingZERO/Mods/Turles/Turles.uplugin", "SparkingZERO/Mods/Turles/$pak",
            "SparkingZERO/Binaries/Win64/plugins/Turles.asi", "README.txt").values.toSet())
        assertEquals(expected, placed(dir, "Turles/Turles.uplugin", "Turles/$pak", "PUT_THIS_IN_plugins/Turles.asi", "README.txt").values.toSet())
    }

    @Test
    fun codeOfAnUnrealModWithNoPlaceOfItsOwnKeepsTheArchivesLayout() {
        val dir = game("Game/Content/Paks")
        assertEquals(mapOf("a.pak" to "a.pak", "hook.dll" to "hook.dll"), placed(dir, "a.pak", "hook.dll"))
    }

    @Test
    fun aPakWithNoUnrealFolderStaysWhereTheArchiveHasIt() {
        assertEquals("re_chunk_000.pak.patch_004.pak", placed(game(), "re_chunk_000.pak.patch_004.pak").values.single())
        assertEquals("natives/STM/x.tex", placed(game(), "Mod/natives/STM/x.tex").values.single())
    }

    @Test
    fun aFolderTheGameHasIsNotTakenForAWrapper() {
        assertEquals("Levels/a.bin", placed(game("levels"), "Levels/a.bin").values.single())
        assertEquals("a.bin", placed(game(), "Levels/a.bin").values.single())
    }

    @Test
    fun aModIniFolderGoesInModsAndNeedsTheGamesLoader() {
        val plan = NexusLayout.plan("", listOf("Modern Sonic/mod.ini", "Modern Sonic/Data/a.gif"), "m.zip", game()) as NexusLayout.Plan.Files
        assertEquals(mapOf("Modern Sonic/mod.ini" to "mods/Modern Sonic/mod.ini", "Modern Sonic/Data/a.gif" to "mods/Modern Sonic/Data/a.gif"), plan.files)
        assertEquals(true, plan.loader)
    }

    @Test
    fun payday2ScriptsGoInModsAndReplacedFilesInOverrides() {
        val dir = game("assets").apply { java.io.File(this, "payday2_win32_release.exe").writeText("") }
        assertEquals("mods/HUD/lua/a.lua", placed(dir, "HUD/mod.txt", "HUD/lua/a.lua")["HUD/lua/a.lua"])
        assertEquals("assets/mod_overrides/Gold AK/units/a.texture", placed(dir, "Gold AK/units/a.texture").values.single())
        assertEquals("assets/mod_overrides/Gold AK/units/a.texture", placed(dir, "units/a.texture", "guis/b.texture", archive = "Gold AK.zip")["units/a.texture"])
        assertEquals("assets/mod_overrides/X/a.texture", placed(dir, "mod_overrides/X/a.texture").values.single())
    }

    private fun files(domain: String, vararg paths: String, archive: String = "mod.7z") =
        (NexusLayout.plan(domain, paths.toList(), archive) as NexusLayout.Plan.Files).files

    @Test
    fun scriptExtenderGoesInTheGameFolderWithItsDataMerged() {
        val placed = files(
            "skyrimspecialedition",
            "skse64_2_03_01/skse64_loader.exe", "skse64_2_03_01/skse64_1_7_104.dll", "skse64_2_03_01/readme.txt",
            "skse64_2_03_01/Data/Scripts/SKSE.pex",
        )
        assertEquals("skse64_loader.exe", placed["skse64_2_03_01/skse64_loader.exe"])
        assertEquals("Data/Scripts/SKSE.pex", placed["skse64_2_03_01/Data/Scripts/SKSE.pex"])
    }

    @Test
    fun looseDataContentGoesUnderData() {
        val placed = files("skyrimspecialedition", "SKSE/Plugins/versionlib-1-7-104-0.bin")
        assertEquals("Data/SKSE/Plugins/versionlib-1-7-104-0.bin", placed.values.single())
    }

    @Test
    fun aWrappingFolderComesOffBeforePluginsGoUnderData() {
        val plan = NexusLayout.plan("fallout4", listOf("Cool Mod 1.2/CoolMod.esp", "Cool Mod 1.2/CoolMod - Main.ba2"), "x.zip") as NexusLayout.Plan.Files
        assertEquals(setOf("Data/CoolMod.esp", "Data/CoolMod - Main.ba2"), plan.files.values.toSet())
        assertEquals(listOf("CoolMod.esp"), plan.plugins())
    }

    @Test
    fun morrowindLoadsFromDataFiles() {
        val plan = NexusLayout.plan("morrowind", listOf("textures/a.dds", "Better.esp"), "x.zip") as NexusLayout.Plan.Files
        assertEquals(setOf("Data Files/textures/a.dds", "Data Files/Better.esp"), plan.files.values.toSet())
        assertEquals(listOf("Better.esp"), plan.plugins("Data Files"))
        assertEquals("Data Files/meshes/b.nif", files("morrowind", "Data Files/meshes/b.nif", "MWSE.dll").getValue("Data Files/meshes/b.nif"))
    }

    @Test
    fun aLowercaseDataFolderMapsToData() {
        assertEquals("Data/meshes/a.nif", files("skyrimspecialedition", "data/meshes/a.nif").values.single())
    }

    @Test
    fun smapiModsGoInModsUnderTheirOwnFolder() {
        val placed = files("stardewvalley", "ContentPatcher/manifest.json", "ContentPatcher/ContentPatcher.dll",
            "ContentPatcher/[CP] Pack/manifest.json")
        assertEquals("Mods/ContentPatcher/manifest.json", placed["ContentPatcher/manifest.json"])
        assertEquals("Mods/ContentPatcher/[CP] Pack/manifest.json", placed["ContentPatcher/[CP] Pack/manifest.json"])
    }

    @Test
    fun aSmapiModWithoutAFolderIsNamedAfterItsArchive() {
        assertEquals("Mods/Lookup Anything/manifest.json", files("stardewvalley", "manifest.json", archive = "Lookup Anything-541-1-40.zip")["manifest.json"])
    }

    @Test
    fun otherGamesKeepTheArchiveLayoutBelowItsWrapper() {
        val placed = files("cyberpunk2077", "MyMod/archive/pc/mod/x.archive", "MyMod/r6/scripts/y.reds")
        assertEquals(setOf("archive/pc/mod/x.archive", "r6/scripts/y.reds"), placed.values.toSet())
    }

    @Test
    fun anInstallerWithOptionsIsNotGuessed() {
        assertSame(NexusLayout.Plan.Choices, NexusLayout.plan("skyrimspecialedition", listOf("fomod/ModuleConfig.xml", "00 Core/a.esp"), "a.7z"))
    }

    @Test
    fun macArchiveJunkIsLeftOut() {
        assertEquals(listOf("Data/a.esp"), files("skyrimspecialedition", "__MACOSX/._a.esp", "a.esp", ".DS_Store").values.toList())
    }

    @Test
    fun pluginsKeepTheirPlaceAndGoBackToTheirEarlierState() {
        val before = "*Unofficial Skyrim Special Edition Patch.esp\r\ncoolmod.esp\r\n*Last.esp\r\n"
        assertEquals(NexusLedger.Before.INACTIVE, NexusLayout.pluginState(before, "CoolMod.esp", starred = true))
        assertEquals(NexusLedger.Before.ABSENT, NexusLayout.pluginState(before, "Other.esp", starred = true))
        val on = NexusLayout.withPluginState(before, "CoolMod.esp", NexusLedger.Before.ACTIVE, starred = true)
        assertEquals("*Unofficial Skyrim Special Edition Patch.esp\r\n*CoolMod.esp\r\n*Last.esp\r\n", on)
        assertEquals("*Unofficial Skyrim Special Edition Patch.esp\r\nCoolMod.esp\r\n*Last.esp\r\n",
            NexusLayout.withPluginState(on, "CoolMod.esp", NexusLedger.Before.INACTIVE, starred = true))
        assertEquals("*Unofficial Skyrim Special Edition Patch.esp\r\n*Last.esp\r\n",
            NexusLayout.withPluginState(on, "CoolMod.esp", NexusLedger.Before.ABSENT, starred = true))
        assertEquals("Mod.esp\r\n", NexusLayout.withPluginState("", "Mod.esp", NexusLedger.Before.ACTIVE, starred = false))
    }

    @Test
    fun aScriptExtenderWithLooseDataFilesPutsThemInData() {
        val placed = files("skyrimspecialedition", "skse64_loader.exe", "skse64_1_6.dll", "Scripts/SKSE.pex", "SKSE.esp", "skse64.ba2")
        assertEquals("skse64_loader.exe", placed["skse64_loader.exe"])
        assertEquals("skse64_1_6.dll", placed["skse64_1_6.dll"])
        assertEquals("Data/Scripts/SKSE.pex", placed["Scripts/SKSE.pex"])
        assertEquals("Data/SKSE.esp", placed["SKSE.esp"])
        assertEquals("Data/skse64.ba2", placed["skse64.ba2"])
    }

    @Test
    fun searchesReadNexusLinksAndModNumbers() {
        assertEquals(30379, NexusMods.modLink("https://www.nexusmods.com/skyrimspecialedition/mods/30379?tab=files"))
        assertEquals(32444, NexusMods.modLink(" 32444 "))
        assertNull(NexusMods.modLink("address library"))
    }

    @Test
    fun bbcodeBecomesPlainText() {
        assertEquals("Description\n\nUse the all-in-one file & go.",
            NexusMods.plainText("[color=#ff7700][size=4][b]Description[/b][/size][/color]<br />\n[url=https://x]Use[/url] the all-in-one file &amp; go."))
    }

    @Test
    fun steamNamesAreTriedPlainAndWithoutTheirSeriesPrefix() {
        assertEquals(listOf("The Elder Scrolls V: Skyrim Special Edition", "Skyrim Special Edition", "The Elder Scrolls V", "Elder Scrolls V: Skyrim Special Edition"),
            NexusGames.candidates("The Elder Scrolls V: Skyrim Special Edition"))
        assertEquals(listOf("Stardew Valley"), NexusGames.candidates("Stardew Valley™"))
    }
}
