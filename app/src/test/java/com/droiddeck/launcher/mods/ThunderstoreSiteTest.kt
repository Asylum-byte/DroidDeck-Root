package com.droiddeck.launcher.mods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThunderstoreSiteTest {
    private val game = SiteGame("sample-game", "Sample Game")

    @Test fun communitiesFollowTheNextLink() {
        val (games, next) = ThunderstoreSite.parseCommunities(
            """{"pagination":{"next_link":"https://thunderstore.io/api/experimental/community/?cursor=x"},"results":[{"identifier":"sample-game","name":"Sample Game"}]}""")
        assertEquals(listOf(game), games)
        assertEquals("https://thunderstore.io/api/experimental/community/?cursor=x", next)
        assertNull(ThunderstoreSite.parseCommunities("""{"pagination":{"next_link":null},"results":[]}""").second)
    }

    @Test fun anNsfwPackageIsMarkedAndHiddenUntilAskedFor() {
        val list = ThunderstoreSite.parseMods(game, """{"count":2,"next":null,"results":[
            {"namespace":"Maker","name":"Better_Lights","icon_url":"https://cdn.example/i.png","download_count":42,"description":"Lights.","is_nsfw":false},
            {"namespace":"Other","name":"Hidden","is_nsfw":true}]}""")
        assertFalse(list.more)
        assertEquals(2, list.mods.size)
        assertFalse(list.mods[0].rated)
        assertFalse(list.mods[0].hidden)
        assertTrue(list.mods[1].rated)
        assertTrue(list.mods[1].hidden)
        assertEquals("Maker/Better_Lights", list.mods[0].id)
        assertEquals("Better Lights", list.mods[0].name)
        assertEquals("https://thunderstore.io/c/sample-game/p/Maker/Better_Lights/", list.mods[0].page)
    }

    @Test fun nsfwPackagesAreAskedForOnlyWithAdultContentOn() {
        val game = SiteGame("lethal-company", "Lethal Company")
        assertFalse("nsfw" in ThunderstoreSite.listing(game, "", 0, nsfw = false))
        assertTrue(ThunderstoreSite.listing(game, "", 0, nsfw = true).endsWith("&nsfw=true"))
    }

    @Test fun theLatestVersionNamesWhatItNeeds() {
        val files = ThunderstoreSite.parseFiles("""{"latest":{"full_name":"Maker-Better_Lights-1.2.0","version_number":"1.2.0",
            "download_url":"https://thunderstore.io/package/download/Maker/Better_Lights/1.2.0/","dependencies":["Loader-LoaderPack_Sample-5.4.0"]}}""")
        assertEquals("Maker-Better_Lights-1.2.0.zip", files.single().name)
        assertEquals(listOf("LoaderPack Sample"), files.single().needs)
        assertTrue(files.single().url!!.startsWith("https://thunderstore.io/"))
    }

    @Test fun theListingIsSortedAsPicked() {
        val game = SiteGame("lethal-company", "Lethal Company")
        assertTrue("ordering=most-downloaded" in ThunderstoreSite.listing(game, "", 0, nsfw = false))
        assertTrue("ordering=newest" in ThunderstoreSite.listing(game, "", 0, nsfw = false, sort = ModSort.NEWEST))
        assertTrue("ordering=last-updated" in ThunderstoreSite.listing(game, "", 0, nsfw = false, sort = ModSort.UPDATED))
    }

    @Test fun aDependencyIsReadOnlyInThunderstoresOwnForm() {
        assertEquals(ThunderstoreSite.Dependency("BepInEx", "BepInExPack", "5.4.2100"), ThunderstoreSite.Dependency.parse("BepInEx-BepInExPack-5.4.2100"))
        assertEquals(ThunderstoreSite.Dependency("Old-Team", "Pack", "1.0.0"), ThunderstoreSite.Dependency.parse("Old-Team-Pack-1.0.0"))
        for (bad in listOf("BepInEx-BepInExPack", "a/b-c-1.0.0", "a-b-1.0.0/../x", "a-b-1.0", "a-b-latest", "")) assertNull(bad, ThunderstoreSite.Dependency.parse(bad))
    }

    @Test fun aFileKeepsTheDependenciesAsThunderstoreNamesThem() {
        val file = ThunderstoreSite.fileOf(org.json.JSONObject("""{"full_name":"Maker-Better_Lights-1.2.0","version_number":"1.2.0",
            "download_url":"https://thunderstore.io/package/download/Maker/Better_Lights/1.2.0/","dependencies":["Loader-LoaderPack_Sample-5.4.0"]}"""))
        assertEquals(listOf("Loader-LoaderPack_Sample-5.4.0"), file.deps)
        assertTrue(ThunderstoreSite.downloadsNeeds)
    }

    @Test fun eachPackageComesOnceAtTheHighestVersionNamed() {
        fun pack(name: String, vararg deps: String) = SiteFile("$name.zip", "https://thunderstore.io/$name/", 0, deps = deps.toList())
        val files = listOf(
            pack("Team-Lib-1.0.0", "Team-Old-1.0.0"), pack("Team-Lib-2.0.0"), pack("Team-Old-1.0.0"),
            pack("Team-Mod-1.0.0", "Team-Lib-2.0.0", "Team-Picked-9.0.0"),
        ).associateBy { it.name.removeSuffix(".zip") }
        val asked = mutableListOf<String>()
        val picked = pack("Team-Picked-1.0.0", "Team-Lib-1.0.0", "Team-Mod-1.0.0")
        val out = ThunderstoreSite.resolve(picked) { d -> "${d.namespace}-${d.name}-${d.version}".let { asked += it; files.getValue(it) } }
        assertEquals(listOf("Team-Lib-2.0.0.zip", "Team-Mod-1.0.0.zip"), out.map { it.name })
        assertEquals(asked.distinct(), asked)
        assertTrue(ThunderstoreSite.newer("1.10.0", "1.9.9"))
        assertFalse(ThunderstoreSite.newer("1.0.0", "1.0.0"))
    }

    @Test fun aLongChainOfUpgradesStillSettles() {
        fun pack(name: String, vararg deps: String) = SiteFile("$name.zip", "https://thunderstore.io/$name/", 0, deps = deps.toList())
        val libs = (1..10).map { "Team-Lib$it" }
        val files = (libs.mapIndexed { i, lib -> pack("$lib-2.0.0", *listOfNotNull(libs.getOrNull(i + 1)?.let { "$it-2.0.0" }).toTypedArray()) } +
            libs.map { pack("$it-1.0.0") } + pack("Team-Trigger-1.0.0", "Team-Lib1-2.0.0")).associateBy { it.name.removeSuffix(".zip") }
        val picked = pack("Team-Picked-1.0.0", *(libs.map { "$it-1.0.0" } + "Team-Trigger-1.0.0").toTypedArray())
        val out = ThunderstoreSite.resolve(picked) { d -> files.getValue("${d.namespace}-${d.name}-${d.version}") }
        assertEquals(libs.map { "$it-2.0.0.zip" } + "Team-Trigger-1.0.0.zip", out.map { it.name })
    }

    @Test fun versionsThatKeepChangingBackAndForthAreAnError() {
        fun pack(name: String, vararg deps: String) = SiteFile("$name.zip", "https://thunderstore.io/$name/", 0, deps = deps.toList())
        val files = listOf(pack("Team-A-1.0.0", "Team-B-2.0.0"), pack("Team-A-2.0.0"), pack("Team-B-1.0.0"), pack("Team-B-2.0.0", "Team-A-2.0.0"))
            .associateBy { it.name.removeSuffix(".zip") }
        val asked = mutableListOf<String>()
        val picked = pack("Team-Picked-1.0.0", "Team-A-1.0.0", "Team-B-1.0.0")
        val error = runCatching { ThunderstoreSite.resolve(picked) { d -> "${d.namespace}-${d.name}-${d.version}".let { asked += it; files.getValue(it) } } }
        assertTrue(error.exceptionOrNull() is SiteError)
        assertEquals(asked.distinct(), asked)
    }
}
