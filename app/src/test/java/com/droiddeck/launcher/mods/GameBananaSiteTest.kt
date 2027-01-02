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
class GameBananaSiteTest {
    @Test fun gameSearchKeepsOnlyGames() {
        val text = """{"_aMetadata":{"_bIsComplete":true},"_aRecords":[
            {"_idRow":101,"_sModelName":"Game","_sName":"Sample Game"},{"_idRow":7,"_sModelName":"Mod","_sName":"Not a game"}]}"""
        assertEquals(listOf(SiteGame("101", "Sample Game")), GameBananaSite.parseGames(text))
    }

    @Test fun ratedModsAreMarkedAndThoseGameBananaHidesAtFirstStayHidden() {
        val text = """{"_aMetadata":{"_bIsComplete":false},"_aRecords":[
            {"_idRow":1,"_sModelName":"Mod","_sName":"Plain","_sProfileUrl":"https://gamebanana.com/mods/1","_aSubmitter":{"_sName":"Maker"},
             "_sInitialVisibility":"show","_aPreviewMedia":{"_aImages":[{"_sBaseUrl":"https://images.example/ss","_sFile220":"a_220.jpg"}]}},
            {"_idRow":2,"_sModelName":"Mod","_sName":"Rated","_sInitialVisibility":"warn","_bHasContentRatings":true,
             "_aPreviewMedia":{"_aImages":[{"_sBaseUrl":"https://images.example/ss","_sFile220":"b_220.jpg"}]}},
            {"_idRow":3,"_sModelName":"Mod","_sName":"Rated, shown","_sInitialVisibility":"show","_bHasContentRatings":true,
             "_aPreviewMedia":{"_aImages":[{"_sBaseUrl":"https://images.example/ss","_sFile220":"c_220.jpg"}]}}]}"""
        val list = GameBananaSite.parseMods(text)
        assertTrue(list.more)
        assertEquals("https://images.example/ss/a_220.jpg", list.mods[0].image)
        assertEquals("Maker", list.mods[0].author)
        assertFalse(list.mods[0].rated)
        assertFalse(list.mods[0].hidden)
        assertTrue(list.mods[1].rated)
        assertTrue(list.mods[1].hidden)
        assertEquals("https://images.example/ss/b_220.jpg", list.mods[1].image)
        assertTrue(list.mods[2].rated)
        assertFalse(list.mods[2].hidden)
        assertEquals("https://images.example/ss/c_220.jpg", list.mods[2].image)
    }

    @Test fun onlyCheckedFilesGetADownload() {
        val text = """{"_aFiles":[
            {"_sFile":"good.zip","_nFilesize":1000,"_sDownloadUrl":"https://gamebanana.com/dl/1","_sMd5Checksum":"abc","_sAnalysisResult":"ok","_sAvResult":"clean"},
            {"_sFile":"pending.zip","_nFilesize":2000,"_sDownloadUrl":"https://gamebanana.com/dl/2","_sAnalysisResult":"","_sAvResult":""}]}"""
        val files = GameBananaSite.parseFiles(text)
        assertEquals("https://gamebanana.com/dl/1", files[0].url)
        assertEquals("abc", files[0].md5)
        assertNull(files[1].url)
    }

    @Test fun theIndexIsSortedAsPickedAndNewestIsGameBananasOwnOrder() {
        assertEquals("&_sSort=Generic_MostDownloaded", GameBananaSite.sortParam(ModSort.DOWNLOADS))
        assertEquals("", GameBananaSite.sortParam(ModSort.NEWEST))
        assertEquals("&_sSort=Generic_LatestUpdated", GameBananaSite.sortParam(ModSort.UPDATED))
        assertFalse(GameBananaSite.searchSorts)
    }

    @Test fun theDescriptionKeepsItsParagraphsWithoutTheHtml() {
        assertEquals("Brighter rooms.\nWorks with v2 & up.\n\nKnown issue", GameBananaSite.about("<p>Brighter rooms.<br>Works with v2 &amp; up.</p><p></p><b>Known</b> issue"))
        val detail = GameBananaSite.parseDetail("""{"_sText":"<p>Sample</p>","_aFiles":[]}""")
        assertEquals("Sample", detail.about)
        assertTrue(detail.files.isEmpty())
    }
}
