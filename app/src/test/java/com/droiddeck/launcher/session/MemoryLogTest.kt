package com.droiddeck.launcher.session

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MemoryLogTest {
    @After fun reset() {
        MemoryLog.stop()
        SessionState.suspended = false
    }

    @Test fun processesCountFilePagesAndReadMapsOnSchedule() {
        val proc = java.nio.file.Files.createTempDirectory("proc").toFile()
        try {
            fun process(pid: String, name: String, uid: Int, maps: String) = java.io.File(proc, pid).apply { mkdirs() }.let {
                java.io.File(it, "status").writeText("Name:\t$name\nUid:\t$uid\t$uid\nVmRSS:\t    9000 kB\nRssAnon:\t    1000 kB\nRssFile:\t    8000 kB\nVmSwap:\t      20 kB\n")
                java.io.File(it, "maps").writeText(maps)
            }
            process("10", "Game Name.exe", 7, "1000-2000 rw-s 0 00:00 1 /dev/kgsl-3d0\n")
            process("11", "other", 8, "")
            var now = 0L
            val mapped = MemoryReadout.MappedGpu(keepMs = 55_000) { now }
            assertEquals(listOf(MemoryLog.Usage("Game Name.exe", 9000, 20, 4)), MemoryLog.processes(mapped, proc, 7))
            java.io.File(proc, "10/maps").writeText("1000-3000 rw-s 0 00:00 1 /dev/kgsl-3d0\n")
            assertEquals(4L, MemoryLog.processes(mapped, proc, 7).single().gpuMappedKb)
            now = 55_000
            assertEquals(8L, MemoryLog.processes(mapped, proc, 7).single().gpuMappedKb)
        } finally {
            proc.deleteRecursively()
        }
    }

    @Test fun detailNamesGpuCountersAndLargestProcessesFirst() {
        val meminfo = "MemTotal: 11395116 kB\nGPUUsed: 819200 kB\nKGSLCached: 3276800 kB\n"
        val processes = listOf(
            MemoryLog.Usage("steam", 140_000L, 0L),
            MemoryLog.Usage("hlvr", 400_000L, 3_000_000L, 2_097_152L),
            MemoryLog.Usage("steamwebhelper", 300_000L, 10_000L, 512L),
            MemoryLog.Usage("monado-service", 50_000L, 0L, 307_200L),
        )
        assertEquals(
            "gpu used 800 | kgsl cached 3200 | largest (resident+swapped MB): hlvr 390+2929, steamwebhelper 292+9, " +
                "steam 136+0, monado-service 48+0 | GPU mapped MB: hlvr 2048, monado-service 300",
            MemoryLog.detail(meminfo, processes),
        )
    }

    @Test fun samplingFollowsSuspendAndResume() {
        val samples = AtomicInteger()
        val tickFinished = Semaphore(0)
        val advance = Semaphore(0)
        fun assertSamplesAfterTick(expected: Int) {
            assertTrue("Memory logger didn't finish its tick", tickFinished.tryAcquire(5, TimeUnit.SECONDS))
            assertEquals(expected, samples.get())
        }

        SessionState.suspended = true
        MemoryLog.start(sample = { samples.incrementAndGet() }, awaitNextTick = {
            tickFinished.release()
            advance.acquire()
        })
        assertSamplesAfterTick(0)

        SessionState.suspended = false
        advance.release()
        assertSamplesAfterTick(1)

        SessionState.suspended = true
        advance.release()
        assertSamplesAfterTick(1)

        SessionState.suspended = false
        advance.release()
        assertSamplesAfterTick(2)
    }
}
