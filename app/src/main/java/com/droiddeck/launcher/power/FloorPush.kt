package com.droiddeck.launcher.power

/**
 * Finds a game held slow by a low GPU clock. A frame that just misses the refresh leaves the GPU idle until the next
 * one, so the firmware sees a GPU with time to spare and never speeds it up; a second at a high clock ends that. A game
 * the push does not help is slow for another reason, and is pushed less and less often.
 */
internal class FloorPush {
    private var count = 0L
    private var since = 0L
    private var before = 0.0
    private var wait = FIRST_WAIT_MS
    private var next = 0L

    /** Called about once a second with the frames the game has shown; true when the floor should go back up for a second. */
    fun due(now: Long, frames: Long, target: Double): Boolean {
        val spent = now - since
        if (since != 0L && frames >= count && spent < WINDOW_MS) return false
        val fps = if (since == 0L || frames < count || spent > 2 * WINDOW_MS) 0.0 else (frames - count) * 1000.0 / spent
        since = now
        count = frames
        if (fps < MIN_FPS) {
            before = 0.0
            return false
        }
        if (fps >= target * REACHED) {
            before = 0.0
            wait = FIRST_WAIT_MS
            next = 0L
            return false
        }
        if (before > 0) {
            wait = if (fps > before * HELPED) FIRST_WAIT_MS else (wait * 2).coerceAtMost(LAST_WAIT_MS)
            before = 0.0
            next = now + wait
        }
        if (now < next) return false
        before = fps
        return true
    }

    private companion object {
        const val WINDOW_MS = 4_000L
        const val FIRST_WAIT_MS = 10_000L
        const val LAST_WAIT_MS = 80_000L
        const val MIN_FPS = 10.0
        const val REACHED = 0.95
        const val HELPED = 1.2
    }
}
