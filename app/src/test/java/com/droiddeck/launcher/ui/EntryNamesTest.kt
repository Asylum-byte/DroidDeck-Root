package com.droiddeck.launcher.ui

import android.content.Context
import com.droiddeck.launcher.HomeApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EntryNamesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun entries() = androidEntries(
        listOf("a.game", "b.game").map { HomeApp.LaunchableApp(it, it, "$it.Main", null, game = true) }, emptySet(), emptySet(),
    )

    @Test fun aNewNameReplacesTheTitleAndNothingElse() {
        val (a, b) = entries()
        val renamed = renamedEntries(listOf(a, b), mapOf(a.key to "Alpha"))
        assertEquals(listOf("Alpha", "b.game"), renamed.map { it.title })
        assertEquals(a.key, renamed[0].key)
        assertEquals(a.favoriteKey, renamed[0].favoriteKey)
        assertSame(a.app, renamed[0].app)
        assertSame(b, renamed[1])
    }

    @Test fun ratingsBelongToTheNameTheyWereLookedUpFor() {
        val a = entries()[0]
        val renamed = renamedEntries(listOf(a), mapOf(a.key to "Alpha"))[0]
        assertNotEquals(a.scoreKey, renamed.scoreKey)
        assertEquals(renamed.scoreKey, scoreWant(renamed).key)
        assertEquals("Alpha", scoreWant(renamed).title)
        assertEquals(a.scoreKey, renamedEntries(listOf(renamed), mapOf(a.key to a.title))[0].scoreKey)
        assertEquals("steam:1", LibraryEntry("steam:1", "Steam", "Game", null, null, true).scoreKey)
    }

    @Test fun aNameIsSavedTrimmedAndABlankOneRestoresTheAppsOwn() {
        val key = entries()[0].key
        val saved = { app.getSharedPreferences("entry_names", Context.MODE_PRIVATE).getString(key, null) }
        EntryNames.set(app, key, "  Alpha ")
        assertEquals("Alpha", EntryNames.names[key])
        assertEquals("Alpha", saved())
        EntryNames.set(app, key, "  ")
        assertEquals(null, EntryNames.names[key])
        assertEquals(null, saved())
    }
}
