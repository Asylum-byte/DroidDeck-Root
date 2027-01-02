package com.droiddeck.launcher.session

/** Adds up the time between two looks at the session that both found the same game running. */
internal class PlayClock(private val saveEveryMs: Long, private val save: (String, Long) -> Unit) {
    private var game: String? = null
    private var seenAt = 0L
    private var unsaved = 0L

    fun look(playing: String?, now: Long) {
        val last = game
        if (last != null && last == playing) {
            unsaved += (now - seenAt).coerceAtLeast(0L)
            if (unsaved >= saveEveryMs) flush()
        } else {
            flush()
            game = playing
        }
        seenAt = now
    }

    fun finish(now: Long) {
        look(game, now)
        flush()
        game = null
    }

    private fun flush() {
        val played = game
        if (played != null && unsaved > 0) save(played, unsaved)
        unsaved = 0L
    }
}
