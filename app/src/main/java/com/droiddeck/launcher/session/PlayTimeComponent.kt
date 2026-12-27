package com.droiddeck.launcher.session

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.droiddeck.launcher.agent.AgentGuest
import com.droiddeck.launcher.core.SessionPart

class PlayTimeComponent : SessionPart() {
    private val clock = PlayClock(SAVE_MS) { game, ms -> PlayTime.add(app(), game, ms) }
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var stopped = false
    private val look = object : Runnable {
        override fun run() {
            synchronized(clock) {
                if (!running) return
                clock.look(playing(), SystemClock.uptimeMillis())
            }
            handler.postDelayed(this, LOOK_MS)
        }
    }

    override fun start() {
        // A cancelled start can stop this part before starting it.
        synchronized(clock) {
            if (stopped) return
            running = true
        }
        handler.post(look)
    }

    override fun stop() {
        synchronized(clock) {
            stopped = true
            if (!running) return
            running = false
            if (SessionState.suspended) clock.look(null, SystemClock.uptimeMillis()) else clock.finish(SystemClock.uptimeMillis())
        }
        handler.removeCallbacks(look)
    }

    private fun playing() = PlayTime.playing(
        SessionState.mode, SessionState.suspended, SessionState.firstFrameSeen, SessionState.gameId, AgentGuest.focusedApp,
    )

    private companion object {
        const val LOOK_MS = 30_000L
        const val SAVE_MS = 5 * 60_000L
    }
}
