package com.droiddeck.launcher.core

import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Logs what the app is doing when its main thread stops answering. Android shows "isn't responding" after 5 s
 * and keeps its own trace out of an app's reach until the process has ended.
 */
internal class MainThreadWatch(
    private val post: (Runnable) -> Unit = Handler(Looper.getMainLooper()).let { main -> { task -> main.post(task) } },
    private val report: (ticks: Int) -> Unit = ::logStacks,
) {
    @Volatile private var answered = true
    private var missed = 0

    /** Called at a steady pace. Counts calls and not time, so a process Android froze and thawed is not taken for a stuck one. */
    fun tick() {
        if (!answered) {
            missed++
            if (missed in REPORT_AT) report(missed)
            return
        }
        missed = 0
        answered = false
        post(Runnable { answered = true })
    }

    companion object {
        const val TICK_MS = 2000L
        internal val REPORT_AT = setOf(2, 5)
        private const val TAG = "MainThreadWatch"
        private const val FRAMES = 40
        private const val OTHER_FRAMES = 12

        private fun logStacks(ticks: Int) {
            val main = Looper.getMainLooper().thread
            val stacks = Thread.getAllStackTraces()
            Log.e(TAG, describe(ticks * TICK_MS / 1000, main, stacks))
        }

        internal fun describe(seconds: Long, main: Thread, stacks: Map<Thread, Array<StackTraceElement>>): String = buildString {
            append("the main thread has not answered for $seconds s (${main.state})")
            stacks[main].orEmpty().take(FRAMES).forEach { append("\n    at $it") }
            stacks.entries
                .filter { (thread, stack) -> thread !== main && thread !== Thread.currentThread() && stack.any { it.className.startsWith("com.droiddeck.") } }
                .sortedBy { it.key.name }
                .forEach { (thread, stack) ->
                    append("\n  ${thread.name} (${thread.state})")
                    stack.take(OTHER_FRAMES).forEach { append("\n    at $it") }
                }
        }
    }
}
