package com.droiddeck.launcher.runtime

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class GuestWorkersLaunchTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aLaunchIsLaidOutAsTheWorkerReadsIt() {
        val mask = byteArrayOf(0x38, 0, 0, 0, 0, 0, 0, 0)
        val launch = ByteBuffer.wrap(GuestWorker.launchBytes("/home", listOf("/bin/a", "é"), listOf("K=v"), intArrayOf(1, 900), -2, mask))
            .order(ByteOrder.nativeOrder())
        val strings = "/home\u0000/bin/a\u0000é\u0000K=v\u0000".toByteArray()
        assertEquals(listOf(8 + 8 + strings.size, 2, 8, 2, 1, -2, 1, 900), List(8) { launch.getInt() })
        assertArrayEquals(mask, ByteArray(8).also { launch.get(it) })
        assertArrayEquals(strings, ByteArray(launch.remaining()).also { launch.get(it) })
    }

    @Test
    fun aStringEndsAtItsFirstNulAsItWouldInAnExec() {
        val launch = GuestWorker.launchBytes("", listOf("a\u0000b"), emptyList(), IntArray(0), 0, null)
        assertArrayEquals("\u0000a\u0000".toByteArray(), launch.copyOfRange(24, launch.size))
    }

    @Test
    fun aWorkerInTheWrongGroupIsNotUsedAndOneThatCannotBeReadIs() {
        val group = folder.newFile()
        group.writeText("3:cpuset:/top-app\n2:cpu:/foreground\n")
        assertFalse(GuestWorker.placed(group))
        group.writeText("3:cpuset:/top-app\n2:cpu:/top-app\n")
        assertTrue(GuestWorker.placed(group))
        assertTrue(GuestWorker.placed(File(folder.root, "gone")))
    }
}
