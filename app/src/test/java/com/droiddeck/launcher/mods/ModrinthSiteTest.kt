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
}
