package com.droiddeck.launcher.stores

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryScoresTest {
    @Test fun readsTheFilteredReviewSummaryOfEachApp() {
        val body = """
            {"response":{"store_items":[
              {"id":1245620,"appid":1245620,"reviews":{"summary_filtered":{"review_count":843202,"percent_positive":93,"review_score":8}}},
              {"id":3000000,"appid":3000000},
              {"id":42,"reviews":{"summary_filtered":{"review_count":0,"percent_positive":0}}}
            ]}}
        """.trimIndent()
        val got = LibraryScores.parseReviews(body)
        assertEquals(LibraryScores.Reviews(93, 843202), got[1245620L])
        assertTrue(got.containsKey(3000000L) && got[3000000L] == null)
        assertTrue(got.containsKey(42L) && got[42L] == null)
    }

    @Test fun fewReviewsCountForLessThanMany() {
        assertTrue(LibraryScores.steamRating(100, 5) < LibraryScores.steamRating(95, 50_000))
        assertTrue(LibraryScores.steamRating(20, 5) > LibraryScores.steamRating(30, 50_000))
        assertEquals(-1.0, LibraryScores.steamRating(0, 0), 0.0)
    }

    @Test fun aRenamedEntrysScoresAreLookedUpAgain() {
        LibraryScores.metacritic["app:a"] = 0
        LibraryScores.steam["app:a"] = null
        assertTrue(LibraryScores.known("app:a"))
        LibraryScores.forget("app:a")
        assertFalse(LibraryScores.known("app:a"))
    }

    @Test fun scoresFoundForTheOldTitleAreDroppedAfterARename() {
        val found = listOf(Triple("app:b", 80, true to LibraryScores.Reviews(90, 100)))
        val asked = mapOf("app:b" to LibraryScores.revision("app:b"))
        LibraryScores.forget("app:b")
        LibraryScores.store(found, asked)
        assertFalse(LibraryScores.known("app:b"))
        LibraryScores.store(found, mapOf("app:b" to LibraryScores.revision("app:b")))
        assertEquals(80, LibraryScores.metacritic["app:b"])
    }
}
