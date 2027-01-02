package com.droiddeck.launcher.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

class PowerAccessTest {
    private class Recorder(private val answer: (String) -> String?) : PowerWriter {
        override val access = PowerAccess.SERVICE
        val commands = ArrayList<String>()
        override fun exec(command: String): String? { commands += command; return answer(command) }
    }

    @Test fun aScriptIsPackedIntoCommandsThatFit() {
        val writer = Recorder { "" }
        val lines = (1..20).map { "echo $it > /sys/devices/system/cpu/cpufreq/policy0/scaling_max_freq" }
        assertTrue(writer.run(lines.joinToString("\n")))
        assertTrue(writer.commands.size in 2..20)
        assertTrue(writer.commands.all { it.length <= PowerWriter.MAX_COMMAND })
        assertEquals(lines, writer.commands.flatMap { it.split("; ") })
    }

    @Test fun aRunFailsWhenAnyCommandCouldNotRun() {
        val writer = Recorder { if (it.contains("bad")) null else "" }
        assertTrue(!writer.run("echo a\necho bad"))
    }

    @Test fun manyFilesAreReadInBatchesAndSplitBack() {
        val files = (0..9).associate { "/sys/devices/system/cpu/cpufreq/policy$it/scaling_max_freq" to "${it}00" }
        val writer = Recorder { command ->
            Regex("""\$\(cat (\S+) 2>/dev/null\)""").findAll(command).joinToString("|") { files[it.groupValues[1]] ?: "" }
        }
        val out = writer.readMany(files.keys.toList() + "/missing")
        assertEquals(files, out.filterKeys { it != "/missing" })
        assertNull(out["/missing"])
        assertTrue(writer.commands.size > 1)
        assertTrue(writer.commands.all { it.length <= PowerWriter.MAX_COMMAND })
    }

    @Test fun aWriterThatCannotRunReadsNothing() {
        val out = Recorder { null }.readMany(listOf("/a", "/b"))
        assertEquals(mapOf("/a" to null, "/b" to null), out)
    }

    @Test fun everyCommandSharesOneShell() {
        var started = 0
        val shell = CommandShell { started++; ProcessBuilder("sh").redirectErrorStream(true).start() }
        assertEquals("a b", shell.run("echo a b")!!.output.lineSequence().first())
        assertEquals("no newline", shell.run("printf 'no newline'")!!.output.lineSequence().first())
        assertEquals("", shell.run("true")!!.output.trim())
        assertEquals(0, shell.run("x=1\n[ \$x = 1 ]")!!.code)
        assertEquals(3, shell.run("exit 3")!!.code)
        assertEquals("", shell.run("cat")!!.output.trim())
        assertEquals("gone", shell.run("echo \${x:-gone}")!!.output.lineSequence().first())
        assertEquals(1, started)
    }

    @Test fun aShellThatEndedIsStartedAgain() {
        var started = 0
        val shell = CommandShell { started++; ProcessBuilder("sh").redirectErrorStream(true).start() }
        assertNull(shell.run("kill -9 \$\$"))
        assertEquals("back", shell.run("echo back")!!.output.lineSequence().first())
        assertEquals(2, started)
        assertNull(CommandShell { throw java.io.IOException("no su") }.run("id"))
    }

    @Test fun callPoolCapsConcurrentThreadsAndQueuesOverlap() {
        val pool = ServiceWriter.newCallPool(maxThreads = 2)
        val started = CountDownLatch(2)
        val thirdStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val first = pool.submit { started.countDown(); release.await(5, TimeUnit.SECONDS) }
            val second = pool.submit { started.countDown(); release.await(5, TimeUnit.SECONDS) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val third = pool.submit<String> { thirdStarted.countDown(); "queued" }
            val overflow = (1..3).map { pool.submit { release.await(5, TimeUnit.SECONDS) } }
            val rejected = try {
                pool.submit { }
                false
            } catch (_: RejectedExecutionException) {
                true
            }
            assertTrue(rejected)
            assertEquals(1L, thirdStarted.count)
            assertEquals(2, pool.poolSize)
            release.countDown()
            first.get(5, TimeUnit.SECONDS)
            second.get(5, TimeUnit.SECONDS)
            assertEquals("queued", third.get(5, TimeUnit.SECONDS))
            overflow.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals("ok", pool.submit<String> { "ok" }.get(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun queueWaitDoesNotConsumeExecutionTimeout() {
        val pool = ServiceWriter.newCallPool(maxThreads = 1)
        val caller = Executors.newSingleThreadExecutor()
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        try {
            pool.submit {
                blockerStarted.countDown()
                releaseBlocker.await(5, TimeUnit.SECONDS)
            }
            assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))
            val result = caller.submit<String?> {
                ServiceWriter.runCall(pool, 200, TimeUnit.MILLISECONDS) {
                    Thread.sleep(150)
                    "ok"
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (pool.queue.isEmpty() && System.nanoTime() < deadline) Thread.yield()
            assertTrue(pool.queue.isNotEmpty())
            Thread.sleep(120)
            releaseBlocker.countDown()
            assertEquals("ok", result.get(5, TimeUnit.SECONDS))
        } finally {
            releaseBlocker.countDown()
            caller.shutdownNow()
            pool.shutdownNow()
        }
    }
}
