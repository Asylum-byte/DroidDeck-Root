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
class ModSiteTest {
    private val names = listOf("Skyrim Special Edition", "The Elder Scrolls V: Skyrim", "PAYDAY 2", "PAYDAY 3", "Lethal Company")

    @Test fun theSameNameWinsOverANameInsideIt() {
        assertEquals("Lethal Company", ModSites.match("Lethal Company™", names) { it })
        assertEquals("PAYDAY 2", ModSites.match("PAYDAY 2", names) { it })
    }

    @Test fun aSeriesNameSteamAddsStillMatches() {
        assertEquals("Skyrim Special Edition", ModSites.match("The Elder Scrolls V: Skyrim Special Edition", names) { it })
        assertEquals("Skyrim Special Edition", ModSites.match("The Elder Scrolls V: Skyrim Special Edition", names.reversed()) { it })
    }

    @Test fun aSequelIsNotTakenForTheGameItFollows() {
        assertNull(ModSites.match("Dark Souls", listOf("Dark Souls II", "Dark Souls III")) { it })
        assertNull(ModSites.match("Left 4 Dead", listOf("Left 4 Dead 2")) { it })
        assertNull(ModSites.match("Hollow Knight", listOf("Hollow Knight: Silksong")) { it })
        assertNull(ModSites.match("Subnautica", listOf("Subnautica: Below Zero")) { it })
        assertEquals("Mass Effect: Legendary Edition", ModSites.match("Mass Effect", listOf("Mass Effect: Legendary Edition")) { it })
        assertEquals("Dark Souls Remastered", ModSites.match("Dark Souls", listOf("Dark Souls III", "Dark Souls Remastered")) { it })
    }

    @Test fun noGameIsTakenForItsSequelOrTheGameBeforeIt() {
        assertNull(ModSites.match("Dark Souls III", listOf("Dark Souls")) { it })
        assertNull(ModSites.match("Borderlands 3", listOf("Borderlands")) { it })
        assertNull(ModSites.match("Dark Souls", listOf("Dark Souls II: Scholar of the First Sin")) { it })
        assertNull(ModSites.match("Dark Souls II: Scholar of the First Sin", listOf("Dark Souls")) { it })
        assertEquals("Dark Souls Remastered", ModSites.match("Dark Souls", listOf("Dark Souls II: Scholar of the First Sin", "Dark Souls Remastered")) { it })
        assertEquals("Skyrim Special Edition", ModSites.match("The Elder Scrolls V: Skyrim Special Edition", listOf("Skyrim Special Edition")) { it })
    }

    @Test fun gamesWithDifferentNumbersAreDifferentGames() {
        assertNull(ModSites.match("Dark Souls III", listOf("Dark Souls II")) { it })
        assertNull(ModSites.match("Dark Souls II", listOf("Dark Souls III")) { it })
        assertNull(ModSites.match("Civilization VI", listOf("Civilization V")) { it })
        assertNull(ModSites.match("Sid Meier's Civilization VI", listOf("Civilization V")) { it })
        assertNull(ModSites.match("Civilization V", listOf("Sid Meier's Civilization VI")) { it })
        assertNull(ModSites.match("Civilization", listOf("Sid Meier's Civilization VI")) { it })
        assertNull(ModSites.match("Final Fantasy", listOf("Final Fantasy XIV")) { it })
        assertNull(ModSites.match("Half-Life", listOf("Half-Life2")) { it })
        assertEquals("Dark Souls III", ModSites.match("Dark Souls III", listOf("Dark Souls II", "Dark Souls III")) { it })
        assertEquals("Civilization VI", ModSites.match("Sid Meier's Civilization VI", listOf("Civilization V", "Civilization VI")) { it })
    }

    @Test fun shortNamesDoNotMatchByContainment() {
        assertNull(ModSites.match("PAYDAY", names) { it })
        assertNull(ModSites.match("Hades", names) { it })
        assertNull(ModSites.match("™", names) { it })
    }

    @Test fun everySiteNeedsNoKey() {
        assertEquals(listOf("gamebanana", "thunderstore", "modworkshop"), ModSites.ALL.map { it.key })
        assertTrue(ModHttp.agent.startsWith("DroidDeck/"))
    }

    @Test fun aGameFoundByNameListsTheClosestNamesFirst() {
        val games = listOf(SiteGame("1", "Hades II"), SiteGame("2", "Hades"), SiteGame("3", "Terraria"))
        assertEquals(listOf("2", "1"), ModSites.named("hades", games).map { it.id })
        assertEquals(emptyList<SiteGame>(), ModSites.named("  ", games))
    }
}
