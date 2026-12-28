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

    @Test fun listingKeepsNsfwPackagesAndMarksThem() {
        val list = ThunderstoreSite.parseMods(game, """{"count":2,"next":null,"results":[
            {"namespace":"Maker","name":"Better_Lights","icon_url":"https://cdn.example/i.png","download_count":42,"description":"Lights.","is_nsfw":false},
            {"namespace":"Other","name":"Hidden","is_nsfw":true}]}""")
        assertFalse(list.more)
        assertEquals(2, list.mods.size)
        assertFalse(list.mods[0].rated)
        assertTrue(list.mods[1].rated)
        assertEquals("Maker/Better_Lights", list.mods[0].id)
        assertEquals("Better Lights", list.mods[0].name)
        assertEquals("https://thunderstore.io/c/sample-game/p/Maker/Better_Lights/", list.mods[0].page)
    }

    @Test fun theLatestVersionNamesWhatItNeeds() {
        val files = ThunderstoreSite.parseFiles("""{"latest":{"full_name":"Maker-Better_Lights-1.2.0","version_number":"1.2.0",
            "download_url":"https://thunderstore.io/package/download/Maker/Better_Lights/1.2.0/","dependencies":["Loader-LoaderPack_Sample-5.4.0"]}}""")
        assertEquals("Maker-Better_Lights-1.2.0.zip", files.single().name)
        assertEquals(listOf("LoaderPack Sample"), files.single().needs)
        assertTrue(files.single().url!!.startsWith("https://thunderstore.io/"))
    }
}
