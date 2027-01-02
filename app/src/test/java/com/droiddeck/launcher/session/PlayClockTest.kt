package com.droiddeck.launcher.session

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayClockTest {
    private val saved = mutableListOf<Pair<String, Long>>()
    private val clock = PlayClock(saveEveryMs = 100) { game, ms -> saved += game to ms }

    @Test fun timeBetweenTwoLooksAtTheSameGameCounts() {
        clock.look("7", 1_000)
        clock.look("7", 1_030)
        clock.finish(1_050)
        assertEquals(listOf("7" to 50L), saved)
    }

    @Test fun aSuspendedSessionAddsNothing() {
        clock.look("7", 0)
        clock.look("7", 30)
        clock.look(null, 60)
        clock.look(null, 9_000)
        clock.look("7", 9_030)
        clock.finish(9_040)
        assertEquals(listOf("7" to 30L, "7" to 10L), saved)
    }

    @Test fun switchingGamesSavesTheFirstAndStartsTheSecondFromNothing() {
        clock.look("7", 0)
        clock.look("7", 40)
        clock.look("8", 70)
        clock.look("8", 90)
        clock.finish(90)
        assertEquals(listOf("7" to 40L, "8" to 20L), saved)
    }

    @Test fun aLongGameIsSavedAsItGoesOn() {
        clock.look("7", 0)
        clock.look("7", 60)
        clock.look("7", 120)
        assertEquals(listOf("7" to 120L), saved)
        clock.finish(130)
        assertEquals(listOf("7" to 120L, "7" to 10L), saved)
    }

    @Test fun nothingRunningSavesNothing() {
        clock.look(null, 0)
        clock.finish(500)
        assertEquals(emptyList<Pair<String, Long>>(), saved)
    }
}
