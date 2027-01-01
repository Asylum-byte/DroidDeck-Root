package com.droiddeck.launcher.ui

import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.frontend.SteamActivity
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreAchievements.Achievement
import com.droiddeck.launcher.stores.StoreAchievements.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GamePageTest {
    private val steam = Library.SteamGame(42, "Hollow Valley", null, "internal")
    private val achievement = Achievement("a", "A", "", false, true, 5, null, null)

    @Test fun rowsComeOutEven() {
        assertEquals(listOf(3, 2), balancedRows((1..5).toList(), 3).map { it.size })
        assertEquals(listOf(2, 2), balancedRows((1..4).toList(), 3).map { it.size })
        assertEquals(listOf(3, 2, 2), balancedRows((1..7).toList(), 3).map { it.size })
        assertEquals((1..7).toList(), balancedRows((1..7).toList(), 3).flatten())
        assertTrue(balancedRows(emptyList<Int>(), 3).isEmpty())
    }

    @Test fun aSteamGameIsLookedUpByItsAppId() {
        assertEquals(42L, infoKey(steam, null, null, "Hollow Valley")!!.steamAppId)
        assertEquals(42L, infoKey(null, Store.STEAM, "42", "Hollow Valley")!!.steamAppId)
    }

    @Test fun aGameTheUserNamedNeedsTheSameName() {
        val added = Library.SteamGame(-5, "My Game", null, Library.ADDED, source = Library.ADDED)
        val key = infoKey(added, null, null, "My Game")!!
        assertTrue(key.exactOnly)
        assertEquals(0L, key.steamAppId)
        val shortcut = Library.SteamGame(-6, "My Game", null, Library.STEAM_SHORTCUT)
        assertTrue(infoKey(shortcut, null, null, "My Game")!!.exactOnly)
        assertNull(infoKey(added, null, null, ""))
    }

    @Test fun steamsOwnFilesStandInUntilSteamAnswers() {
        val offline = AchievementsState(null, Reason.UNREACHABLE, false)
        val known = SteamActivity.Record(achievements = SteamActivity.Achievements(9, 40, listOf(achievement)))
        val shown = steamAchievementState(offline, steam, known)!!
        assertEquals(9 to 40, shown.done to shown.total)
        assertNull(steamAchievementState(offline, steam, SteamActivity.Record()))
        val live = AchievementsState(listOf(achievement), null, false)
        assertSame(live, steamAchievementState(live, steam, known))
        assertSame(offline, steamAchievementState(offline, null, null))
    }

    @Test fun aStoresOwnWordsForADatePass() {
        assertEquals("4 Mar, 2017", releasedText("4 Mar, 2017"))
        assertNull(releasedText("2099-01-01T00:00:00Z"))
        assertNull(releasedText(""))
    }
}
