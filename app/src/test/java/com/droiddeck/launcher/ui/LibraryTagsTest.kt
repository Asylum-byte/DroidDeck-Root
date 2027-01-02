package com.droiddeck.launcher.ui

import com.droiddeck.launcher.frontend.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTagsTest {
    private fun game(id: Int, source: String = Library.ADDED) =
        LibraryEntry("app:$id", source, "Game $id", Library.SteamGame(id, "Game $id", null, Library.ADDED, source = source), null, true)

    @Test fun tagsSurviveSaving() {
        val tags = mapOf("app:-5" to setOf("RPG", "Co-op"), "app:-6" to setOf("RPG"))
        assertEquals(tags, decodeTags(encodeTags(tags)))
        assertEquals(emptyMap<String, Set<String>>(), decodeTags(setOf("broken")))
    }

    @Test fun aTypedTagIsTidiedAndJoinsTheOneInUse() {
        assertEquals("To finish", tagFor("  To   finish ", emptyList()))
        assertEquals("RPG", tagFor("rpg", listOf("RPG")))
        assertEquals("a b", tagFor("a\tb", emptyList()))
        assertNull(tagFor("   ", emptyList()))
        assertEquals(30, tagFor("x".repeat(80), emptyList())?.length)
    }

    @Test fun namesAreListedOnceInAlphabeticalOrder() {
        assertEquals(listOf("Action", "co-op", "RPG"), sortedTags(listOf("RPG", "co-op", "RPG", "rpg", "Action")))
        assertEquals(listOf("Board game", "Visual novel"), sortedTags(listOf("Visual novel", "Board game")))
    }

    @Test fun renamingMovesEveryGameAndJoinsATagThatExists() {
        val tags = mapOf("a" to setOf("RPG", "Action"), "b" to setOf("JRPG"), "c" to setOf("Horror"))
        assertEquals(
            mapOf("a" to setOf("Action", "JRPG"), "b" to setOf("JRPG"), "c" to setOf("Horror")), renamedTag(tags, "RPG", "JRPG"),
        )
    }

    @Test fun deletingTakesTheTagOffEveryGame() {
        assertEquals(mapOf("a" to setOf("Action")), withoutTag(mapOf("a" to setOf("RPG", "Action"), "b" to setOf("RPG")), "RPG"))
    }

    @Test fun searchingPutsWordsThatStartWithTheQueryFirst() {
        assertEquals(listOf("RPG", "JRPG"), searchTags(listOf("Action", "JRPG", "RPG"), "rp"))
        assertEquals(listOf("Visual novel"), searchTags(listOf("RPG", "Visual novel"), "nov"))
        assertEquals(listOf("RPG", "Horror"), searchTags(listOf("RPG", "Horror"), " "))
        assertEquals(emptyList<String>(), searchTags(listOf("RPG"), "zzz"))
    }

    @Test fun theFilterCountsOnlyTheGamesThatAreListed() {
        val tags = mapOf("app:-5" to setOf("RPG", "Co-op"), "app:-6" to setOf("RPG"), "app:-7" to setOf("Gone"))
        assertEquals(listOf("Co-op" to 1, "RPG" to 2), tagCounts(listOf(game(-5), game(-6, source = "gog"), game(-8)), tags))
        assertEquals(emptyList<Pair<String, Int>>(), tagCounts(listOf(game(-8)), tags))
        assertEquals(listOf("Co-op" to 1, "Horror" to 0, "RPG" to 1), tagCounts(listOf(game(-5)), tags, picked = setOf("Horror", "RPG")))
    }

    @Test fun aLongTagIsNotCutInsideAnEmoji() {
        assertEquals("a".repeat(28) + "🎮", tagFor("a".repeat(28) + "🎮!", emptyList()))
        assertEquals("a".repeat(29), tagFor("a".repeat(29) + "🎮", emptyList()))
    }

    @Test fun severalTagsKeepTheGamesWithAllOfThemOrWithAny() {
        val picked = setOf("RPG", "Unfinished")
        assertTrue(keepsTags(picked, matchAll = true, own = setOf("RPG", "Unfinished", "Co-op")))
        assertFalse(keepsTags(picked, matchAll = true, own = setOf("RPG")))
        assertTrue(keepsTags(picked, matchAll = false, own = setOf("RPG")))
        assertFalse(keepsTags(picked, matchAll = false, own = setOf("Co-op")))
        assertTrue(keepsTags(emptySet(), matchAll = true, own = emptySet()))
        assertTrue(keepsTags(emptySet(), matchAll = false, own = emptySet()))
    }
}
