package com.droiddeck.launcher.session

import com.droiddeck.launcher.ui.DrawerPages
import com.droiddeck.launcher.ui.SessionDrawerPage
import com.droiddeck.launcher.ui.sessionDrawerPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SlowModesTest {
    @Test fun messageFollowsWhatIsOn() {
        assertNull(SlowModes.of(batterySaver = false, batteryGameMode = false))
        assertEquals(SlowMode.BATTERY_SAVER, SlowModes.of(batterySaver = true, batteryGameMode = false))
        assertEquals(SlowMode.GAME_MODE, SlowModes.of(batterySaver = false, batteryGameMode = true))
        assertEquals(SlowMode.BOTH, SlowModes.of(batterySaver = true, batteryGameMode = true))
    }

    @Test fun toldOncePerSession() {
        val context = RuntimeEnvironment.getApplication()
        SlowModes.newSession(context)
        assertFalse(SlowModes.shouldTell(null))
        assertTrue(SlowModes.shouldTell(SlowMode.GAME_MODE))
        assertFalse(SlowModes.shouldTell(SlowMode.BOTH))
        SlowModes.newSession(context)
        assertTrue(SlowModes.shouldTell(SlowMode.BATTERY_SAVER))
    }

    @Test fun aHiddenPerformancePageIsThereWhileANoticePointsToIt() {
        val context = RuntimeEnvironment.getApplication()
        try {
            DrawerPages.setHidden(context, SessionDrawerPage.HUD, true)
            SlowModes.current = null
            assertFalse(SessionDrawerPage.HUD in sessionDrawerPages())
            SlowModes.current = SlowMode.BATTERY_SAVER
            assertTrue(SessionDrawerPage.HUD in sessionDrawerPages())
        } finally {
            SlowModes.current = null
            DrawerPages.reset(context)
        }
    }
}
