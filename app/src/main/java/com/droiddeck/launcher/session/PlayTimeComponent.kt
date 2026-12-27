package com.droiddeck.launcher.session

import android.os.SystemClock
import com.droiddeck.launcher.agent.AgentGuest
import com.droiddeck.launcher.core.SessionPart

class PlayTimeComponent : SessionPart() {
    private val clock = PlayClock(SAVE_MS) { game, ms -> PlayTime.add(app(), game, ms) }
    private var running = false
    private var thread: Thread? = null

    override fun start() {
        running = true
        thread = Thread({
            while (!Thread.currentThread().isInterrupted) {
                synchronized(clock) { if (running) clock.look(playing(), SystemClock.uptimeMillis()) }
                try { Thread.sleep(LOOK_MS) } catch (e: InterruptedException) { break }
            }
        }, "play-time").apply { isDaemon = true; start() }
    }

    override fun stop() {
        synchronized(clock) {
            if (!running) return
            running = false
            if (SessionState.suspended) clock.look(null, SystemClock.uptimeMillis()) else clock.finish(SystemClock.uptimeMillis())
        }
        thread?.interrupt()
        thread = null
    }

    private fun playing() = PlayTime.playing(
        SessionState.mode, SessionState.suspended, SessionState.firstFrameSeen, SessionState.gameId, AgentGuest.focusedApp,
    )

    private companion object {
        const val LOOK_MS = 30_000L
        const val SAVE_MS = 5 * 60_000L
    }
}
