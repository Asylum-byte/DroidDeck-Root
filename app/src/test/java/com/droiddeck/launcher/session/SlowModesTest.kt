package com.droiddeck.launcher.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowModesTest {
    @Test fun messageFollowsWhatIsOn() {
        assertNull(SlowModes.of(batterySaver = false, batteryGameMode = false))
        assertEquals(SlowMode.BATTERY_SAVER, SlowModes.of(batterySaver = true, batteryGameMode = false))
        assertEquals(SlowMode.GAME_MODE, SlowModes.of(batterySaver = false, batteryGameMode = true))
        assertEquals(SlowMode.BOTH, SlowModes.of(batterySaver = true, batteryGameMode = true))
    }

    @Test fun toldOncePerSession() {
        assertFalse(SlowModes.shouldTell(null, "first"))
        assertFalse(SlowModes.shouldTell(SlowMode.GAME_MODE, null))
        assertTrue(SlowModes.shouldTell(SlowMode.GAME_MODE, "first"))
        assertFalse(SlowModes.shouldTell(SlowMode.BOTH, "first"))
        assertTrue(SlowModes.shouldTell(SlowMode.BATTERY_SAVER, "second"))
    }
}
