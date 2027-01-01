package com.droiddeck.launcher.frontend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SteamActivityTest {
    private val config = """
        "UserLocalConfigStore" { "Software" { "Valve" { "Steam" { "apps" {
            "7" { "Playtime" "1" }
            "42" { "LastPlayed" "1700000000" "Playtime" "4310" "cloud" { "last_sync_state" "synchronized" } }
        } } } } }
    """

    @Test fun readsAGamesOwnRecord() {
        val record = SteamLaunchOptions.appRecord(config, 42)
        assertEquals("4310", record["playtime"])
        assertEquals("synchronized", record["cloud/last_sync_state"])
        assertTrue(SteamLaunchOptions.appRecord(config, 43).isEmpty())
        assertTrue(SteamLaunchOptions.appRecord("", 42).isEmpty())
    }

    @Test fun namesTheCloudStatesItKnows() {
        assertEquals(SteamActivity.Cloud.SYNCED, SteamActivity.cloud("synchronized"))
        assertEquals(SteamActivity.Cloud.PENDING, SteamActivity.cloud("changeslocally"))
        assertNull(SteamActivity.cloud("disabled"))
        assertNull(SteamActivity.cloud(null))
    }

    @Test fun countsMoreAchievementsThanItLists() {
        val item = { id: String, done: Boolean -> """{"strID":"$id","strName":"Name $id","bAchieved":$done,"rtUnlocked":5,"strImage":"https://a/$id.jpg"}""" }
        val known = SteamActivity.achievements(
            """[["badge",{}],["achievements",{"version":2,"data":{"nAchieved":9,"nTotal":40,"vecHighlight":[${item("a", true)}],"vecUnachieved":[${item("b", false)},${item("a", true)}]}}]]""",
        )!!
        assertEquals(9 to 40, known.unlocked to known.total)
        assertEquals(listOf("a", "b"), known.list.map { it.id })
        assertEquals(0L, known.list[1].unlockedAt)
        assertNull(SteamActivity.achievements("""[["achievementmap",{"data":"[]"}]]"""))
        assertNull(SteamActivity.achievements("""[["achievements",{"data":{"nTotal":0}}]]"""))
    }

    @Test fun onlyAnInstalledGameWaitsForAnUpdate() {
        val manifest = File.createTempFile("appmanifest", ".acf")
        try {
            val waits = { flags: Int -> manifest.writeText("\"AppState\"\n{\n\t\"StateFlags\"\t\t\"$flags\"\n}"); SteamActivity.updateWaiting(manifest) }
            assertTrue(waits(6))
            assertFalse(waits(4))
            assertFalse(waits(2))
            assertFalse(SteamActivity.updateWaiting(null))
        } finally { manifest.delete() }
    }
}
