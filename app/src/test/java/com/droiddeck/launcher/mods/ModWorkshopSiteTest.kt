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
class ModWorkshopSiteTest {
    @Test fun modsThatAskForTheSiteGetNoDownload() {
        val list = ModWorkshopSite.parseMods("""{"data":[
            {"id":10,"name":"Open Mod","user":{"name":"Maker"},"short_desc":"Short.","thumbnail":{"file":"pic.webp"},"downloads":5,"disable_mod_managers":false,"has_download":true},
            {"id":11,"name":"Site Mod","disable_mod_managers":true,"has_download":true}],"meta":{"current_page":1,"last_page":3}}""")
        assertTrue(list.more)
        assertEquals("https://storage.modworkshop.net/mods/images/thumbnail_pic.webp", list.mods[0].image)
        assertFalse(list.mods[0].siteOnly)
        assertTrue(list.mods[1].siteOnly)
        assertEquals(emptyList<SiteFile>(), ModWorkshopSite.files(SiteGame("1", "Sample"), list.mods[1]))
    }

    @Test fun aFileTakesTheNameItsLinkGives() {
        val files = ModWorkshopSite.parseFiles("""{"data":[{"name":"Main","type":"zip","size":80,"version":"2","desc":"Main File",
            "download_url":"https://storage.modworkshop.net/mods/files/x.zip?filename=Sample%20Mod.zip"}]}""")
        assertEquals("Sample Mod.zip", files.single().name)
        assertEquals("2 · Main File", files.single().detail)
    }

    @Test fun theListIsSortedAsPicked() {
        assertEquals("downloads", ModWorkshopSite.sortName(ModSort.DOWNLOADS))
        assertEquals("published_at", ModWorkshopSite.sortName(ModSort.NEWEST))
        assertEquals("bumped_at", ModWorkshopSite.sortName(ModSort.UPDATED))
    }
}
