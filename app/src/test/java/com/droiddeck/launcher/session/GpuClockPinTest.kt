package com.droiddeck.launcher.session

import com.droiddeck.launcher.core.GameEnvironment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class GpuClockPinTest {
    private val context = RuntimeEnvironment.getApplication()

    private val calls = mutableListOf<Boolean>()
    private val node = GpuClockPin.supported
    private val turbo = GpuClockPin.turbo

    @After fun stop() {
        GpuClockPin.stop(context)
        GpuClockPin.supported = node
        GpuClockPin.turbo = turbo
        SessionPrefs.setGpuClockPin(context, false)
    }

    private fun fakeGpu() {
        GpuClockPin.supported = true
        GpuClockPin.turbo = { calls += it }
    }

    private fun saveProfiles() {
        GameEnvironmentStore.save(context, GameEnvironment.Config()
            .withEntries("42", mapOf(GameEnvironment.GPU_TOP_CLOCK to "1"))
            .withEntries("43", mapOf(GameEnvironment.GPU_TOP_CLOCK to "0")))
    }

    @Test fun aDirectLaunchHoldsTheClockWithoutChangingTheDefaultOrTheNextSession() {
        fakeGpu()
        saveProfiles()
        assertEquals("gpu clock: held at its top", GpuClockPin.start(context, "42"))
        assertFalse(SessionPrefs.gpuClockPin(context))
        GpuClockPin.stop(context)
        assertNull(GpuClockPin.gameOverride)
        assertNull(GpuClockPin.switchGame(context, "42"))
        assertEquals("gpu clock: governed", GpuClockPin.start(context))
        assertEquals(listOf(true, false), calls)
    }

    @Test fun aGameCanReleaseAGlobalHoldAndStillGetATemporaryMenuBoost() {
        fakeGpu()
        saveProfiles()
        SessionPrefs.setGpuClockPin(context, true)
        assertEquals("gpu clock: governed", GpuClockPin.start(context, "43"))
        GpuClockPin.boost(true)
        assertEquals("gpu clock: held at its top", GpuClockPin.sync(context))
        GpuClockPin.boost(false)
        assertEquals("gpu clock: governed", GpuClockPin.sync(context))
        assertEquals("gpu clock: held at its top", GpuClockPin.switchGame(context, null))
        assertTrue(SessionPrefs.gpuClockPin(context))
        assertEquals(listOf(true, false, true), calls)
    }

    @Test fun changingSteamGamesAndReturningToSteamUseTheCurrentDefault() {
        fakeGpu()
        saveProfiles()
        GpuClockPin.start(context)
        assertEquals("gpu clock: held at its top", GpuClockPin.switchGame(context, "42"))
        assertNull(GpuClockPin.switchGame(context, "42"))
        assertEquals("gpu clock: governed", GpuClockPin.switchGame(context, "43"))
        SessionPrefs.setGpuClockPin(context, true)
        assertEquals("gpu clock: governed", GpuClockPin.sync(context))
        assertEquals("gpu clock: held at its top", GpuClockPin.switchGame(context, "44"))
        assertNull(GpuClockPin.gameOverride)
        assertNull(GpuClockPin.switchGame(context, null))
        assertEquals(listOf(true, false, true), calls)
    }

    @Test fun aDirectProtonCommandUsesItsAppOrPrefixUnlessTheLauncherProvidesAnId() {
        fakeGpu()
        saveProfiles()
        val run = SessionService.MODE_RUN
        val args = listOf("--app", "42")
        val scope = GpuClockPin.directGame(context, run, null, NoSteamLaunch.PROTON_RUN, args)
        assertEquals("42", scope)
        assertEquals("gpu clock: held at its top", GpuClockPin.start(context, scope))
        assertEquals("43", GpuClockPin.directGame(context, run, "", NoSteamLaunch.PROTON_RUN, listOf("--prefix", "43")))
        assertEquals("44", GpuClockPin.directGame(context, run, "44", NoSteamLaunch.PROTON_RUN, args))
        assertNull(GpuClockPin.directGame(context, run, null, "/bin/echo", args))
        assertNull(GpuClockPin.directGame(context, SessionService.MODE_STEAM, "42", NoSteamLaunch.PROTON_RUN, args))
    }

    @Test fun aProfileCannotStartTheHoldWhilePowerIsManagingClocks() {
        fakeGpu()
        saveProfiles()
        GpuClockPin.start(context, "43")
        GpuClockPin.stop(context)
        assertNull(GpuClockPin.switchGame(context, "42"))
        assertTrue(calls.isEmpty())
        assertEquals("gpu clock: held at its top", GpuClockPin.start(context, "42"))
        assertEquals(listOf(true), calls)
    }

    @Test fun aToggleOutsideASessionSaysNothing() {
        SessionPrefs.setGpuClockPin(context, true)
        assertNull(GpuClockPin.sync(context))
    }

    @Test fun aToggleMidSessionReportsTheHoldWithTheStartWording() {
        SessionPrefs.setGpuClockPin(context, false)
        val started = GpuClockPin.start(context)
        assertEquals("gpu clock: governed", started)
        SessionPrefs.setGpuClockPin(context, true)
        val held = GpuClockPin.sync(context)
        assertEquals("gpu clock: no /dev/kgsl-3d0, left governed", held)
        SessionPrefs.setGpuClockPin(context, false)
        assertEquals(started, GpuClockPin.sync(context))
    }

    @Test fun aBoostHoldsTheClockOnlyWhileItLasts() {
        fakeGpu()
        assertEquals("gpu clock: governed", GpuClockPin.start(context))
        assertTrue(GpuClockPin.boost(true))
        assertEquals("gpu clock: held at its top", GpuClockPin.sync(context))
        assertFalse(GpuClockPin.boost(true))
        assertTrue(GpuClockPin.boost(false))
        assertEquals("gpu clock: governed", GpuClockPin.sync(context))
        assertEquals(listOf(true, false), calls)
    }

    @Test fun endingABoostKeepsTheHoldTheUserTurnedOn() {
        fakeGpu()
        SessionPrefs.setGpuClockPin(context, true)
        GpuClockPin.start(context)
        GpuClockPin.boost(true)
        GpuClockPin.sync(context)
        GpuClockPin.boost(false)
        assertEquals("gpu clock: held at its top", GpuClockPin.sync(context))
        assertFalse(false in calls)
    }

    @Test fun aBoostOutsideASessionDoesNothing() {
        fakeGpu()
        GpuClockPin.boost(true)
        assertNull(GpuClockPin.sync(context))
        assertTrue(calls.isEmpty())
    }

    @Test fun aBoostDoesNotOutliveItsSession() {
        fakeGpu()
        GpuClockPin.start(context)
        GpuClockPin.boost(true)
        GpuClockPin.sync(context)
        GpuClockPin.stop(context)
        assertEquals("gpu clock: governed", GpuClockPin.start(context))
        assertEquals(listOf(true, false), calls)
    }

    @Test fun aBoostWithoutTheGpuNodeLeavesTheClockGoverned() {
        GpuClockPin.supported = false
        GpuClockPin.turbo = { calls += it }
        GpuClockPin.start(context)
        GpuClockPin.boost(true)
        assertEquals("gpu clock: no /dev/kgsl-3d0, left governed", GpuClockPin.sync(context))
        assertTrue(calls.isEmpty())
    }
}
