package com.droiddeck.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainThreadWatchTest {
    private val queue = ArrayDeque<Runnable>()
    private val reports = ArrayList<Int>()
    private val watch = MainThreadWatch(post = { queue.addLast(it) }, report = { reports += it })

    private fun answer() {
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }

    @Test fun `a main thread that answers is never reported`() {
        repeat(20) { watch.tick(); answer() }
        assertEquals(emptyList<Int>(), reports)
    }

    @Test fun `one late answer is not a freeze`() {
        watch.tick()
        watch.tick()
        answer()
        watch.tick()
        assertEquals(emptyList<Int>(), reports)
    }

    @Test fun `a freeze is reported twice, and the next one again`() {
        repeat(30) { watch.tick() }
        assertEquals(listOf(2, 5), reports)
        assertEquals(1, queue.size)
        answer()
        repeat(4) { watch.tick() }
        assertEquals(listOf(2, 5, 2), reports)
    }

    @Test fun `the report names the main thread's calls and the app's other threads only`() {
        fun frame(name: String) = StackTraceElement(name, "run", "X.kt", 7)
        val main = Thread("main")
        val stacks = mapOf(
            main to arrayOf(frame("java.lang.Object"), frame("com.droiddeck.launcher.Here")),
            Thread("ours") to arrayOf(frame("java.net.Socket"), frame("com.droiddeck.launcher.Holder")),
            Thread("theirs") to arrayOf(frame("okhttp3.Dispatcher")),
        )
        val text = MainThreadWatch.describe(4, main, stacks)
        assertTrue(text, text.startsWith("the main thread has not answered for 4 s"))
        assertTrue(text, "com.droiddeck.launcher.Here.run(X.kt:7)" in text)
        assertTrue(text, "  ours (NEW)" in text && "com.droiddeck.launcher.Holder" in text)
        assertFalse(text, "theirs" in text)
    }
}
