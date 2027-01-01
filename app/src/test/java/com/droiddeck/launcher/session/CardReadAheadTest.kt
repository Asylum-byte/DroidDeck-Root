package com.droiddeck.launcher.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class CardReadAheadTest {
    @Test fun onlyGamesOnTheCardAreRead() {
        assertEquals("steamapps/common/A Game", CardReadAhead.cardFolder("/mnt/droiddeck-sd/steamapps/common/A Game/"))
        assertNull(CardReadAhead.cardFolder("/root/.local/share/Steam/steamapps/common/A Game"))
        assertNull(CardReadAhead.cardFolder("/mnt/droiddeck-sd/../../data"))
        assertNull(CardReadAhead.cardFolder("/mnt/droiddeck-sd/"))
        assertNull(CardReadAhead.cardFolder(null))
    }

    @Test fun aFileOverTheBudgetLeavesRoomForTheRest() {
        val sizes = mapOf("sounds" to 400L, "world" to 9_000L, "gone" to 0L, "menu" to 90L, "last" to 20L)
        val files = sizes.keys.map(::File)
        assertEquals(listOf("sounds", "menu"), CardReadAhead.within(files, 500) { sizes.getValue(it.name) }.map { it.name })
    }
}
