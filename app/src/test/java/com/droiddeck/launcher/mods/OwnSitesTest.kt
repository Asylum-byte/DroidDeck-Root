package com.droiddeck.launcher.mods

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OwnSitesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun empty() = OwnSites.use(emptyList())

    private fun saved() = OwnSites.decode(context.getSharedPreferences("mod_sites", Context.MODE_PRIVATE).getString("sites", null))

    @Test fun anAddressWithoutASchemeGetsHttps() {
        assertEquals("https://example.com", OwnSites.address("example.com"))
        assertEquals("https://www.example.com/mods", OwnSites.address("  www.example.com/mods "))
        assertEquals("http://example.com/", OwnSites.address("http://example.com/"))
    }

    @Test fun onlyWebAddressesPass() {
        for (bad in listOf("", "   ", "javascript:alert(1)", "file:///sdcard/Download", "intent://scan/#Intent;end", "ftp://example.com",
            "content://media/external", "two words.com", "localhost", "https://", "https://.")) {
            assertNull(bad, OwnSites.address(bad))
        }
    }

    @Test fun everyPresetIsAWebAddress() {
        for (p in OwnSites.PRESETS) assertEquals(p.home, OwnSites.address(p.home))
    }

    @Test fun addedSitesAreSavedAndReadBack() {
        val a = OwnSites.add(context, "", "www.example.com")!!
        val b = OwnSites.add(context, "Example", "https://example.org/files")!!
        assertEquals("example.com", a.name)
        assertEquals("https://example.org/files", b.home)
        assertEquals(listOf(a, b), saved())
        OwnSites.remove(context, a)
        assertEquals(listOf(b), saved())
        assertEquals(listOf(b), OwnSites.list.toList())
    }

    @Test fun theSameHostIsAddedOnce() {
        val first = OwnSites.add(context, "One", "https://example.com/")!!
        assertSame(first, OwnSites.add(context, "Two", "example.com/other"))
        assertEquals(1, OwnSites.list.size)
    }

    @Test fun sitesWithTheSameNameGetTheirOwnKeys() {
        val a = OwnSites.add(context, "Mods", "https://one.example")!!
        val b = OwnSites.add(context, "Mods", "https://two.example")!!
        assertEquals("mods", a.id)
        assertEquals("mods2", b.id)
        assertEquals(b, OwnSites.of(b.key))
    }

    @Test fun aDamagedListLosesOnlyTheDamagedEntries() {
        assertEquals(emptyList<OwnSite>(), OwnSites.decode("not json"))
        assertEquals(emptyList<OwnSite>(), OwnSites.decode(null))
        val list = OwnSites.decode("""[{"id":"a","name":"A","home":"javascript:alert(1)"},{"id":"b","name":"B","home":"https://b.example"},7]""")
        assertEquals(listOf(OwnSite("b", "B", "https://b.example")), list)
    }

    @Test fun downloadsGoToAFolderNamedForTheSite() {
        val site = OwnSite("x", "Lovers: Lab", "https://x.example")
        assertEquals("/sdcard/Download/DroidDeck/Mods/Lovers Lab", OwnSites.folder(File("/sdcard/Download/DroidDeck/Mods"), site).path)
    }
}
