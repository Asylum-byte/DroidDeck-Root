package com.droiddeck.launcher.hud

import kotlin.math.exp

/** Battery energy per displayed frame, averaged over the last few seconds. */
internal class FrameEnergy {
    private var lastNs = 0L
    private var joules = 0.0
    private var frames = 0.0

    /** Null while the battery does not power the device, or without a power reading or frames. */
    fun sample(nowNs: Long, watts: Float, onBattery: Boolean, displayedFps: Float): Float? {
        if (!onBattery || watts <= 0f || displayedFps <= 0f) {
            reset()
            return null
        }
        val seconds = (nowNs - lastNs) / 1e9
        if (lastNs == 0L || seconds > GAP_S) {
            joules = 0.0
            frames = 0.0
        }
        val step = if (lastNs == 0L || seconds > GAP_S) FIRST_STEP_S else seconds.coerceAtLeast(0.0)
        lastNs = nowNs
        val keep = exp(-step / AVERAGE_S)
        joules = joules * keep + watts * step
        frames = frames * keep + displayedFps * step
        return (1000.0 * joules / frames).toFloat()
    }

    fun reset() {
        lastNs = 0L
        joules = 0.0
        frames = 0.0
    }

    private companion object {
        const val AVERAGE_S = 5.0
        const val FIRST_STEP_S = 0.5
        const val GAP_S = 3.0
    }
}
