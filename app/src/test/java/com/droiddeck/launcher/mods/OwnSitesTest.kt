package com.droiddeck.launcher.mods

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    }

    @Test fun plainHttpBecomesHttpsBecauseTheAppAllowsNoCleartext() {
        assertEquals("https://example.com/", OwnSites.address("http://example.com/"))
        assertEquals("https://example.com/mods", OwnSites.address("HTTP://example.com/mods"))
        assertEquals("https://example.com", OwnSites.decode("""[{"id":"a","name":"A","home":"http://example.com"}]""").single().home)
    }

    @Test fun onlyWebAddressesPass() {
        for (bad in listOf("", "   ", "javascript:alert(1)", "file:///sdcard/Download", "intent://scan/#Intent;end", "ftp://example.com",
            "content://media/external", "two words.com", "localhost", "https://", "https://.")) {
            assertNull(bad, OwnSites.address(bad))
        }
    }

    @Test fun everyNsfwPresetIsAWebAddressAndMarkedNsfw() {
        for (p in OwnSites.NSFW_PRESETS) {
            assertEquals(p.home, OwnSites.address(p.home))
            assertTrue(p.nsfw)
        }
    }

    @Test fun nsfwSitesAreHiddenUntilAdultContentIsOn() {
        val plain = OwnSites.add(context, "Example", "example.com")!!
        val adult = OwnSites.add(context, "Adult", "adult.example.net", nsfw = true)!!
        assertEquals(listOf(plain), OwnSites.shown(false))
        assertEquals(listOf(plain, adult), OwnSites.shown(true))
        assertEquals(listOf(false, true), saved().map { it.nsfw })
    }

    @Test fun aKnownNsfwSiteIsMarkedFromEitherPage() {
        assertTrue(OwnSites.add(context, "", "loverslab.com")!!.nsfw)
        assertTrue(OwnSites.decode("""[{"id":"ll","name":"LL","home":"https://www.loverslab.com/"}]""").single().nsfw)
        assertFalse(OwnSites.knownNsfw("https://example.com/"))
    }

    @Test fun aSavedSiteAddedAgainFromTheNsfwPageBecomesNsfw() {
        val first = OwnSites.add(context, "Example", "example.com")!!
        val marked = OwnSites.add(context, "Other", "https://example.com/files", nsfw = true)!!
        assertEquals(first.copy(nsfw = true), marked)
        assertEquals(emptyList<OwnSite>(), OwnSites.shown(false))
        assertEquals(listOf(marked), saved())
        assertSame(marked, OwnSites.add(context, "", "example.com"))
        assertTrue(OwnSites.saved("http://example.com/")!!.nsfw)
        assertNull(OwnSites.saved("example.org"))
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

    @Test fun aWwwAddressIsTheSameSite() {
        val adult = OwnSites.add(context, "", "https://www.adult.example", nsfw = true)!!
        assertSame(adult, OwnSites.saved("adult.example"))
        assertSame(adult, OwnSites.add(context, "", "adult.example"))
        assertEquals(listOf(adult), saved())
        val other = OwnSites.add(context, "", "other.example")!!
        assertEquals(OwnSites.Problem.TAKEN, OwnSites.problem(other, "adult.example", nsfwShown = false))
    }

    @Test fun sitesWithTheSameNameGetTheirOwnKeys() {
        val a = OwnSites.add(context, "Mods", "https://one.example")!!
        val b = OwnSites.add(context, "Mods", "https://two.example")!!
        assertEquals("mods", a.id)
        assertEquals("mods2", b.id)
        assertEquals(b, OwnSites.of(b.key))
    }

    @Test fun aRemovedSitesIdIsNotGivenToTheNextSite() {
        val first = OwnSites.add(context, "Mods", "https://one.example")!!
        OwnSites.remove(context, first)
        val next = OwnSites.add(context, "Mods", "https://two.example")!!
        assertEquals("mods", first.id)
        assertEquals("mods2", next.id)
        val older = OwnSite("games", "Games", "https://three.example")
        OwnSites.use(listOf(older))
        OwnSites.remove(context, older)
        assertEquals("games2", OwnSites.add(context, "Games", "https://four.example")!!.id)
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

    @Test fun anEditedSiteKeepsItsIdAndIsSaved() {
        val site = OwnSites.add(context, "Example", "example.com")!!
        val edited = OwnSites.edit(context, site, "Renamed", "mods.example.org", nsfwShown = false)!!
        assertEquals(site.id, edited.id)
        assertEquals("Renamed", edited.name)
        assertEquals("https://mods.example.org", edited.home)
        assertEquals(listOf(edited), saved())
    }

    @Test fun anEditCannotTakeAnotherSitesAddressOrAddAnNsfwSiteWithAdultContentOff() {
        val site = OwnSites.add(context, "Example", "example.com")!!
        OwnSites.add(context, "Other", "other.example.net")
        assertEquals(OwnSites.Problem.TAKEN, OwnSites.problem(site, "https://other.example.net/files", nsfwShown = false))
        assertEquals(OwnSites.Problem.NSFW_OFF, OwnSites.problem(site, "loverslab.com", nsfwShown = false))
        assertEquals(OwnSites.Problem.BAD_ADDRESS, OwnSites.problem(site, "not an address", nsfwShown = true))
        assertNull(OwnSites.problem(site, "example.com/mods", nsfwShown = false))
        assertTrue(OwnSites.edit(context, site, "", "loverslab.com", nsfwShown = true)!!.nsfw)
    }

    @Test
    fun removeWithoutProfilesExpiresTheHomePagesCookiesAtEachPathUpToIt() {
        val lines = SiteProfiles.expiredShared("sid=1; theme=dark", "https://www.mods.example.com/forum/")
        for (name in listOf("sid", "theme")) for (path in listOf("/", "/forum", "/forum/")) {
            assertTrue(lines.contains("$name=; Max-Age=0; Path=$path; Secure"))
            assertTrue(lines.contains("$name=; Max-Age=0; Path=$path; Secure; Domain=mods.example.com"))
            assertTrue(lines.contains("$name=; Max-Age=0; Path=$path; Secure; Domain=www.mods.example.com"))
        }
        assertEquals(24, lines.size)
        assertEquals(emptyList<String>(), SiteProfiles.expiredShared(null, "https://mods.example.com/"))
    }

    @Test fun removeWithoutProfilesExpiresASignInKeptForTheWholeDomain() {
        val lines = SiteProfiles.expiredShared("sid=1", "https://forum.mods.example.co.uk/")
        for (domain in listOf("forum.mods.example.co.uk", "mods.example.co.uk", "example.co.uk", "co.uk")) {
            assertTrue(lines.contains("sid=; Max-Age=0; Path=/; Secure; Domain=$domain"))
        }
        assertEquals(listOf("example.com"), SiteProfiles.parents("mods.example.com"))
        assertEquals(emptyList<String>(), SiteProfiles.parents("example.com"))
        assertEquals(emptyList<String>(), SiteProfiles.parents("192.168.1.20"))
        assertEquals(emptyList<String>(), SiteProfiles.parents("[fe80::1]"))
    }

    @Test fun removeWithoutProfilesLeavesTheDomainAnotherSiteIsUnder() {
        val lines = SiteProfiles.expiredShared("sid=1", "https://forum.mods.example.com/", listOf("files.mods.example.com"))
        assertTrue(lines.contains("sid=; Max-Age=0; Path=/; Secure; Domain=forum.mods.example.com"))
        assertFalse(lines.any { it.endsWith("Domain=mods.example.com") })
        assertFalse(lines.any { it.endsWith("Domain=example.com") })
        val beside = SiteProfiles.expiredShared("sid=1", "https://forum.mods.example.com/", listOf("example.com"))
        assertFalse(beside.any { it.endsWith("Domain=example.com") })
        assertTrue(beside.contains("sid=; Max-Age=0; Path=/; Secure; Domain=mods.example.com"))
    }

    @Test fun removeWithoutProfilesLeavesTheSignInOfASiteUnderTheRemovedOne() {
        val lines = SiteProfiles.expiredShared("sid=1", "https://example.com/", listOf("mods.example.com"))
        assertTrue(lines.contains("sid=; Max-Age=0; Path=/; Secure"))
        assertFalse(lines.any { "Domain=" in it })
        assertEquals(emptyList<String>(), SiteProfiles.expiredShared("sid=1", "https://example.com/", listOf("example.com")))
    }

    @Test fun anEditKeepsTheEarlierAddressesForRemove() {
        val site = OwnSites.add(context, "Example", "example.com")!!
        val once = OwnSites.edit(context, site, "Example", "mods.example.org", nsfwShown = false)!!
        val twice = OwnSites.edit(context, once, "Example", "files.example.net", nsfwShown = false)!!
        assertEquals(listOf("https://example.com", "https://mods.example.org"), twice.before)
        val back = OwnSites.edit(context, twice, "Example", "example.com", nsfwShown = false)!!
        assertEquals(listOf("https://mods.example.org", "https://files.example.net"), back.before)
        assertEquals(listOf(back), saved())
        assertEquals(back.before, OwnSites.decode(OwnSites.encode(listOf(back))).single().before)
        assertEquals(back.before, OwnSites.edit(context, back, "Renamed", "example.com", nsfwShown = false)!!.before)
    }

    @Test fun removeLeavesAnEarlierAddressAnotherSiteIsNowAt() {
        val moved = OwnSites.edit(context, OwnSites.add(context, "A", "old.example.com")!!, "A", "new.example.org", nsfwShown = false)!!
        val beside = OwnSites.add(context, "B", "www.old.example.com")!!
        assertEquals(listOf("https://old.example.com", "https://new.example.org"), SiteProfiles.addresses(moved, emptyList()))
        assertEquals(listOf("https://new.example.org"), SiteProfiles.addresses(moved, listOf(beside.home)))
    }

    @Test fun aHostEndingInTheRootDotIsTheSameHost() {
        assertTrue(OwnSites.knownNsfw("https://www.loverslab.com./"))
        OwnSites.add(context, "Example", "example.com")
        assertEquals("Example", OwnSites.saved("example.com.")?.name)
        assertTrue(OwnSites.sameHost("https://example.com./a", "https://example.com/b"))
    }
}
