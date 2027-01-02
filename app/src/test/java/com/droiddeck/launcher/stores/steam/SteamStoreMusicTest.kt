package com.droiddeck.launcher.stores.steam

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SteamStoreMusicTest {
    @Test
    fun libraryItemsIncludeMusicButNotOtherTypes() {
        val games = JSONArray()
            .put(JSONObject().put("appId", 1).put("name", "Game").put("type", "game"))
            .put(JSONObject().put("appId", 2).put("name", "Soundtrack").put("type", "music"))
            .put(JSONObject().put("appId", 3).put("name", "Tool").put("type", "tool"))
        val items = SteamStore.items(games, emptyMap())
        assertEquals(listOf("1", "2"), items.map { it.id })
        assertTrue(items[1].extra["type"] == "music")
        assertFalse(items[0].extra.containsKey("type"))
    }

    @Test
    fun planRecordsMusicInstallNamespace() {
        val music = SteamStore.Plan.of(JSONObject().put("ok", true).put("installDir", "Soundtrack").put("music", true))
        assertTrue(music?.music == true)
        val game = SteamStore.Plan.of(JSONObject().put("ok", true).put("installDir", "Game"))
        assertFalse(game?.music == true)
        assertNull(SteamStore.Plan.of(JSONObject().put("ok", true).put("installDir", "../bad").put("music", true)))
    }
}
