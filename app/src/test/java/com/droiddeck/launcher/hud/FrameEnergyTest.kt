package com.droiddeck.launcher.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameEnergyTest {
    private val energy = FrameEnergy()
    private var now = 1_000_000_000L

    private fun run(seconds: Int, watts: Float, fps: Float, onBattery: Boolean = true): Float? {
        var last: Float? = null
        repeat(seconds * 2) {
            now += 500_000_000L
            last = energy.sample(now, watts, onBattery, fps)
        }
        return last
    }

    @Test fun powerOverFramesIsMillijoulesPerFrame() {
        assertEquals(100f, run(1, 6f, 60f)!!, 0.01f)
        assertEquals(100f, run(20, 6f, 60f)!!, 0.01f)
    }

    @Test fun aChangeSettlesWithinSeconds() {
        run(20, 6f, 60f)
        val soon = run(1, 6f, 30f)!!
        assertTrue("$soon moves without jumping", soon > 100f && soon < 150f)
        assertEquals(200f, run(30, 6f, 30f)!!, 1f)
    }

    @Test fun nothingIsShownWithoutBatteryPowerOrFrames() {
        assertNull(run(1, 6f, 60f, onBattery = false))
        assertNull(run(1, 0f, 60f))
        assertNull(run(1, 6f, 0f))
    }

    @Test fun readingsFromBeforeThePlugOrAPauseDoNotCount() {
        run(20, 6f, 60f)
        run(1, 6f, 60f, onBattery = false)
        assertEquals(50f, run(1, 3f, 60f)!!, 0.01f)
        now += 60_000_000_000L
        assertEquals(200f, energy.sample(now, 6f, true, 30f)!!, 0.01f)
    }
}
