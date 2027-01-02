package com.droiddeck.launcher.stores

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GameInfoTest {
    private val steam = """{"42":{"success":true,"data":{"type":"game","name":"Hollow Valley","short_description":"A &amp; B",
        "about_the_game":"<p>Long text</p>","developers":["Dev"],"publishers":["Pub","Pub Two"],"controller_support":"full",
        "genres":[{"id":"1","description":"Action"}],"categories":[{"id":2,"description":"Single-player"},{"id":22,"description":"Steam Achievements"}],
        "screenshots":[{"path_thumbnail":"https://a/t.jpg","path_full":"https://a/f.jpg"},{"path_thumbnail":"http://a/t.jpg","path_full":"http://a/f.jpg"}],
        "release_date":{"coming_soon":false,"date":"4 Mar, 2017"}}}}"""

    @Test fun readsASteamPage() {
        val info = GameInfo.parseSteam(42, steam)!!
        assertEquals("A & B", info.summary)
        assertEquals("Long text", info.about.trim())
        assertEquals("Pub, Pub Two", info.publisher)
        assertEquals("4 Mar, 2017", info.released)
        assertEquals(listOf("Action"), info.genres)
        assertEquals(listOf("Single-player"), info.modes)
        assertEquals(GameInfo.Pad.FULL, info.pad)
        assertEquals(listOf(GameInfo.Shot("https://a/t.jpg", "https://a/f.jpg")), info.shots)
        assertEquals(42L, info.steamAppId)
    }

    @Test fun anotherGamesSteamPageSaysNothing() {
        assertTrue(GameInfo.parseSteam(42, steam, "Racing Cars", 2)!!.isEmpty)
        assertEquals(42L, GameInfo.parseSteam(42, steam, "Hollow Valley", 3)!!.steamAppId)
    }

    @Test fun aRemovedSteamPageIsEmptyAndABrokenAnswerIsNot() {
        assertTrue(GameInfo.parseSteam(42, """{"42":{"success":false}}""")!!.isEmpty)
        assertNull(GameInfo.parseSteam(42, "<html>busy</html>"))
    }

    @Test fun readsAGogPage() {
        val info = GameInfo.parseGog(
            """{"description":"<b>Good</b> game","_embedded":{"product":{"globalReleaseDate":"2015-05-19T00:00:00+03:00"},"developers":[{"name":"Dev"}],
            "publisher":{"name":"Pub"},"tags":[{"name":"RPG"}],"features":[{"id":"single","name":"Single-player"},{"id":"cloud_saves","name":"Cloud saves"},{"id":"controller_support","name":"Controller"}],
            "screenshots":[{"_links":{"self":{"href":"https://images.gog.com/x_{formatter}.jpg"}}}]}}""",
        )!!
        assertEquals("Good game", info.about.trim())
        assertEquals("2015-05-19T00:00:00+03:00", info.released)
        assertEquals(listOf("Single-player"), info.modes)
        assertEquals(GameInfo.Pad.FULL, info.pad)
        assertEquals("https://images.gog.com/x_1600.jpg", info.shots.single().full)
    }

    @Test fun readsAnXboxPage() {
        val info = GameInfo.parseXbox(JSONObject("""{"LocalizedProperties":[{"ShortDescription":"","ProductDescription":"Text","DeveloperName":"Dev","PublisherName":"Pub",
            "Images":[{"ImagePurpose":"Poster","Uri":"//a/p"},{"ImagePurpose":"Screenshot","Uri":"//a/s"}]}],"Properties":{"Category":"Shooter","Categories":null}}"""))
        assertEquals("Text", info.about)
        assertEquals(listOf("Shooter"), info.genres)
        assertEquals("https://a/s?w=1920&q=90", info.shots.single().full)
    }

    @Test fun steamFillsOnlyWhatTheStoreLeavesOut() {
        val page = GameInfo.parseSteam(42, steam)!!
        val own = GameInfo.Info(about = "Own text", developer = "Own dev")
        val filled = own.filledFrom(page)
        assertEquals("Own text", filled.about)
        assertEquals("", filled.summary)
        assertEquals("Own dev", filled.developer)
        assertEquals(1, filled.shots.size)
        assertTrue(filled.viaSteam)
        assertEquals(own, own.filledFrom(null))
    }

    @Test fun survivesTheDisk() {
        val info = GameInfo.parseSteam(42, steam)!!.copy(viaSteam = true)
        assertEquals(info, GameInfo.fromJson(JSONObject(GameInfo.toJson(info).toString())))
    }

    @Test fun readsCompatibility() {
        assertEquals(GameInfo.Deck.VERIFIED, GameInfo.deckRating("""{"success":1,"results":{"resolved_category":3}}"""))
        assertNull(GameInfo.deckRating("""{"success":1,"results":{"resolved_category":0}}"""))
        assertNull(GameInfo.deckRating("""{"success":1,"results":[]}"""))
        assertEquals("gold", GameInfo.protonTier("""{"tier":"gold"}"""))
        assertEquals("", GameInfo.protonTier("""{"tier":"pending"}"""))
        assertEquals("", GameInfo.protonTier(null))
    }

    @Test fun aKeyNamesOneFile() {
        assertEquals("steam-42", GameInfo.Key(Store.STEAM, "42", "X", steamAppId = 42).name)
        assertEquals("epic-a_b", GameInfo.Key(Store.EPIC, "a/b", "X").name)
        assertTrue('/' !in GameInfo.Key(null, null, "../My Game/2").name)
    }
}
