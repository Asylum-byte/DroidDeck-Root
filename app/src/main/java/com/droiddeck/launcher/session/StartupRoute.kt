package com.droiddeck.launcher.session

import android.content.Intent

internal enum class StartupTarget {
    NONE,
    STEAM,
    DESKTOP,
    LIBRARY,
}

internal object StartupRoute {
    fun resolve(
        startupSession: String,
        action: String?,
        cold: Boolean,
        restoredState: Boolean = false,
        restarted: Boolean = false,
        shortcutLaunch: Boolean = false,
        shortcutPicker: Boolean = false,
        gameLinkReading: Boolean = false,
        hasNavRequest: Boolean = false,
        sessionRunning: Boolean = false,
        launchInFlight: Boolean = false,
    ): StartupTarget {
        if (restoredState || restarted || shortcutLaunch || shortcutPicker || gameLinkReading) {
            return StartupTarget.NONE
        }
        if (action != Intent.ACTION_MAIN && !(cold && action == null)) {
            return StartupTarget.NONE
        }
        if (launchInFlight) {
            return StartupTarget.NONE
        }
        return when (startupSession) {
            SessionPrefs.STARTUP_STEAM -> StartupTarget.STEAM
            SessionPrefs.STARTUP_DESKTOP -> StartupTarget.DESKTOP
            SessionPrefs.STARTUP_LIBRARY -> if (cold && !sessionRunning && !hasNavRequest) StartupTarget.LIBRARY else StartupTarget.NONE
            else -> StartupTarget.NONE
        }
    }
}
