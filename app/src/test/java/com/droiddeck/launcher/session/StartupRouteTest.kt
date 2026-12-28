package com.droiddeck.launcher.session

import android.content.Context
import android.content.Intent
import com.droiddeck.launcher.core.SteamIntegration
import com.droiddeck.launcher.frontend.GameLaunchIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StartupRouteTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val sessionPrefs get() = app.getSharedPreferences("session", Context.MODE_PRIVATE)

    @Before
    fun clearPrefs() {
        sessionPrefs.edit().clear().commit()
    }

    @Test
    fun startupSessionRoundTripsAllOptionsAndFallsBackOnInvalidValues() {
        assertEquals(SessionPrefs.STARTUP_OFF, SessionPrefs.startupSession(app))

        for (value in listOf(
            SessionPrefs.STARTUP_STEAM,
            SessionPrefs.STARTUP_DESKTOP,
            SessionPrefs.STARTUP_LIBRARY,
            SessionPrefs.STARTUP_OFF,
        )) {
            SessionPrefs.setStartupSession(app, value)
            assertEquals(value, SessionPrefs.startupSession(app))
        }

        sessionPrefs.edit().putString("startupSession", "unknown-screen").commit()
        assertEquals(SessionPrefs.STARTUP_OFF, SessionPrefs.startupSession(app))

        SessionPrefs.setStartupSession(app, "bogus")
        assertEquals(SessionPrefs.STARTUP_OFF, SessionPrefs.startupSession(app))
    }

    @Test
    fun legacyRunSteamAtStartupMigratesUntilOverwritten() {
        sessionPrefs.edit().putBoolean("runSteamAtStartup", true).commit()
        assertEquals(SessionPrefs.STARTUP_STEAM, SessionPrefs.startupSession(app))

        SessionPrefs.setStartupSession(app, SessionPrefs.STARTUP_LIBRARY)
        assertEquals(SessionPrefs.STARTUP_LIBRARY, SessionPrefs.startupSession(app))
        assertTrue(!sessionPrefs.contains("runSteamAtStartup"))
    }

    @Test
    fun settingsResetRestoresStartupLibraryToNever() {
        assertTrue(SettingsReset.isSessionSetting("startupSession"))
        SessionPrefs.setStartupSession(app, SessionPrefs.STARTUP_LIBRARY)
        assertEquals(SessionPrefs.STARTUP_LIBRARY, SessionPrefs.startupSession(app))

        assertTrue(SettingsReset.resetAll(app, gameProfiles = false))
        assertEquals(SessionPrefs.STARTUP_OFF, SessionPrefs.startupSession(app))
    }

    @Test
    fun libraryOpensOnColdMainAndColdNullActionOnly() {
        assertEquals(
            StartupTarget.LIBRARY,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true),
        )
        assertEquals(
            StartupTarget.LIBRARY,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, null, cold = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = false),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, null, cold = false),
        )
    }

    @Test
    fun libraryDoesNotOverrideDeepLinksRestoresOrActiveSessions() {
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_VIEW, cold = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, GameLaunchIntent.ACTION, cold = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, SteamIntegration.ACTION_SETUP, cold = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, restoredState = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, restarted = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, shortcutLaunch = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, shortcutPicker = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, gameLinkReading = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, hasNavRequest = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, sessionRunning = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_LIBRARY, Intent.ACTION_MAIN, cold = true, launchInFlight = true),
        )
    }

    @Test
    fun steamAndDesktopStartupTargetsRemainUnchanged() {
        assertEquals(
            StartupTarget.STEAM,
            StartupRoute.resolve(SessionPrefs.STARTUP_STEAM, Intent.ACTION_MAIN, cold = true),
        )
        assertEquals(
            StartupTarget.STEAM,
            StartupRoute.resolve(SessionPrefs.STARTUP_STEAM, Intent.ACTION_MAIN, cold = true, hasNavRequest = true),
        )
        assertEquals(
            StartupTarget.DESKTOP,
            StartupRoute.resolve(SessionPrefs.STARTUP_DESKTOP, Intent.ACTION_MAIN, cold = true),
        )
        assertEquals(
            StartupTarget.DESKTOP,
            StartupRoute.resolve(SessionPrefs.STARTUP_DESKTOP, Intent.ACTION_MAIN, cold = true, hasNavRequest = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_OFF, Intent.ACTION_MAIN, cold = true),
        )
        assertEquals(
            StartupTarget.NONE,
            StartupRoute.resolve(SessionPrefs.STARTUP_STEAM, Intent.ACTION_MAIN, cold = true, launchInFlight = true),
        )
    }
}
