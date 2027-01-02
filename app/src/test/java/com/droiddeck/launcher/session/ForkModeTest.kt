package com.droiddeck.launcher.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ForkModeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun clean() {
        ForkMode.sessionEnded()
        listOf(SessionPrefs::setRootQuietBackground, SessionPrefs::setRootSteamThrottle, SessionPrefs::setRootSoftThrottle)
            .forEach { it(context, false) }
        SessionPrefs.setRootWattTargetTenths(context, 0)
        SessionPrefs.setForkModded(context, true)
    }

    @After fun end() = ForkMode.sessionEnded()

    @Test fun originalSilencesTheGovernorAndKeepsItsSetting() {
        SessionPrefs.setRootWattTargetTenths(context, 55)
        assertTrue(RootSoftThrottle.wanted(context))
        ForkMode.choose(context, false)
        assertFalse(RootSoftThrottle.wanted(context))
        assertEquals(55, SessionPrefs.rootWattTargetTenths(context))
    }

    @Test fun aSessionKeepsTheModeItStartedWith() {
        ForkMode.sessionStarted(context)
        ForkMode.choose(context, false)
        assertTrue(ForkMode.active(context))
        ForkMode.sessionEnded()
        assertFalse(ForkMode.active(context))
    }

    @Test fun moddedTurnsTheFeaturesOnWhenNoneWasSet() {
        ForkMode.choose(context, false)
        ForkMode.choose(context, true)
        assertTrue(SessionPrefs.rootQuietBackground(context) && SessionPrefs.rootSteamThrottle(context) && SessionPrefs.rootSoftThrottle(context))
    }

    @Test fun moddedKeepsTheUsersOwnChoice() {
        SessionPrefs.setRootSteamThrottle(context, true)
        ForkMode.choose(context, false)
        ForkMode.choose(context, true)
        assertFalse(SessionPrefs.rootQuietBackground(context) || SessionPrefs.rootSoftThrottle(context))
    }
}
