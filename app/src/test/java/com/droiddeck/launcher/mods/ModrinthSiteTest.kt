package com.droiddeck.launcher.mods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModrinthSiteTest {
    private val mods = SiteGame("mod", "Mods")

    @Test fun searchPagesUntilEveryHitIsSeen() {
        val text = """{"hits":[{"project_id":"abc","title":"Sample","author":"Maker","description":"Faster.","slug":"sample","downloads":9}],"offset":0,"limit":20,"total_hits":21}"""
        val list = ModrinthSite.parseMods(mods, text)
        assertTrue(list.more)
        assertEquals("https://modrinth.com/mod/sample", list.mods.single().page)
        assertFalse(ModrinthSite.parseMods(mods, text.replace("\"total_hits\":21", "\"total_hits\":1")).more)
    }

    @Test fun eachVersionOffersItsPrimaryFile() {
        val files = ModrinthSite.parseFiles("""[{"version_number":"1.0","game_versions":["1.21"],"loaders":["fabric"],"files":[
            {"filename":"extra.jar","url":"https://cdn.modrinth.com/extra.jar","size":1,"primary":false,"hashes":{"sha1":"00"}},
            {"filename":"sample.jar","url":"https://cdn.modrinth.com/sample.jar","size":2,"primary":true,"hashes":{"sha1":"11"}}]}]""")
        assertEquals("sample.jar", files.single().name)
        assertEquals("11", files.single().sha1)
        assertEquals("1.0 · 1.21 · fabric", files.single().detail)
    }

    @Test fun theSearchIsSortedAsPicked() {
        assertEquals("downloads", ModrinthSite.index(ModSort.DOWNLOADS))
        assertEquals("newest", ModrinthSite.index(ModSort.NEWEST))
        assertEquals("updated", ModrinthSite.index(ModSort.UPDATED))
    }

    @Test fun versionsAreAskedForTheLoaderAndMinecraftVersionPicked() {
        assertEquals("https://api.modrinth.com/v2/project/AbC123/version", ModrinthSite.versionsUrl("AbC123", emptyMap()))
        assertEquals("https://api.modrinth.com/v2/project/AbC123/version?loaders=%5B%22fabric%22%5D&game_versions=%5B%221.21.1%22%5D",
            ModrinthSite.versionsUrl("AbC123", mapOf(ModrinthSite.LOADER to "fabric", ModrinthSite.GAME_VERSION to "1.21.1")))
    }

    @Test fun theChoicesAreTheProjectsLoadersAndNewestReleases() {
        val filters = ModrinthSite.parseFilters("""{"loaders":["fabric","quilt"],"game_versions":["1.20","1.21-pre1","23w31a","1.21.1","1.9.4","1.21"]}""")
        assertEquals(FileFilter(ModrinthSite.LOADER, listOf("fabric", "quilt")), filters[0])
        assertEquals(FileFilter(ModrinthSite.GAME_VERSION, listOf("1.21.1", "1.21", "1.20", "1.9.4")), filters[1])
        assertTrue(ModrinthSite.parseFilters("""{"loaders":["fabric"],"game_versions":["1.21"]}""").isEmpty())
    }

    @Test fun onlyRequiredDependenciesAreKeptAndNamed() {
        val files = ModrinthSite.parseFiles("""[{"version_number":"1.0","game_versions":["1.21"],"loaders":["fabric"],"dependencies":[
            {"project_id":"P1","dependency_type":"required"},{"project_id":"P2","dependency_type":"optional"},{"project_id":null,"version_id":"V","dependency_type":"required"}],
            "files":[{"filename":"sample.jar","url":"https://cdn.modrinth.com/sample.jar","size":2,"primary":true,"hashes":{"sha1":"11"}}]}]""")
        assertEquals(listOf("P1", "version:V"), files.single().deps)
        assertEquals(mapOf("P1" to "Fabric API"), ModrinthSite.parseTitles("""[{"id":"P1","title":"Fabric API"}]"""))
        assertEquals(mapOf("V" to "P3"), ModrinthSite.parseVersionProjects("""[{"id":"V","project_id":"P3"},{"id":"W","project_id":null}]"""))
    }
}
