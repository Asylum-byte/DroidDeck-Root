package com.droiddeck.launcher.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayTimeTest {
    private val shortcut = 0x80000005L

    private fun playing(
        mode: String, suspended: Boolean = false, firstFrame: Boolean = true, gameId: String? = null, focused: Long? = null,
    ) = PlayTime.playing(mode, suspended, firstFrame, gameId, focused)

    @Test fun bothFormsOfAShortcutIdNameTheSameGame() {
        val long = java.lang.Long.toUnsignedString((shortcut shl 32) or 0x02000000L)
        assertEquals(shortcut.toString(), PlayTime.key(long))
        assertEquals(shortcut.toString(), PlayTime.key(shortcut.toString()))
        assertNull(PlayTime.key(null))
        assertNull(PlayTime.key("0"))
    }

    @Test fun aGameWithoutSteamIsTheOneTheSessionStarted() {
        assertEquals("7", playing(SessionService.MODE_RUN, gameId = "7", focused = 9))
    }

    @Test fun withSteamOnlyTheGameInFrontCounts() {
        assertEquals("9", playing(SessionService.MODE_STEAM, gameId = "7", focused = 9))
        assertNull(playing(SessionService.MODE_STEAM, gameId = "7", focused = 769))
        assertNull(playing(SessionService.MODE_STEAM, gameId = "7", focused = null))
    }

    @Test fun aSuspendedOrStartingSessionIsNotPlaying() {
        assertNull(playing(SessionService.MODE_RUN, suspended = true, gameId = "7"))
        assertNull(playing(SessionService.MODE_RUN, firstFrame = false, gameId = "7"))
    }

    @Test fun timeIsSplitIntoHoursAndMinutes() {
        assertNull(PlayTime.split(59_999))
        assertEquals(0L to 1L, PlayTime.split(60_000))
        assertEquals(2L to 5L, PlayTime.split(125 * 60_000L))
    }
}
