package com.droiddeck.launcher.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionServiceStretchTest {
    @Test
    fun passesStretchEnvForSteamAndDirectGameLaunches() {
        assertEquals("DD_GAMESCOPE_STRETCH_16X9=1", SessionService.gamescopeStretchEnv(SessionService.MODE_STEAM, null, true))
        assertEquals("DD_GAMESCOPE_STRETCH_16X9=0", SessionService.gamescopeStretchEnv(SessionService.MODE_STEAM, null, false))
        for (program in listOf(NoSteamLaunch.PROTON_RUN, NoSteamLaunch.EPIC, NoSteamLaunch.BATTLENET)) {
            assertEquals("DD_GAMESCOPE_STRETCH_16X9=1", SessionService.gamescopeStretchEnv(SessionService.MODE_RUN, program, true))
            assertEquals("DD_GAMESCOPE_STRETCH_16X9=0", SessionService.gamescopeStretchEnv(SessionService.MODE_RUN, program, false))
        }
    }

    @Test
    fun omitsStretchEnvForEmulatorsNativeAppsAndDesktop() {
        for (program in listOf(null, "", "/usr/bin/retroarch", "/usr/bin/flatpak", "/usr/local/bin/firefox")) {
            assertNull(SessionService.gamescopeStretchEnv(SessionService.MODE_RUN, program, true))
            assertNull(SessionService.gamescopeStretchEnv(SessionService.MODE_RUN, program, false))
        }
        assertNull(SessionService.gamescopeStretchEnv(SessionService.MODE_DESKTOP, null, true))
        assertNull(SessionService.gamescopeStretchEnv(SessionService.MODE_DESKTOP, null, false))
    }
}
