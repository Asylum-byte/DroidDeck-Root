package com.droiddeck.launcher.input

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [FakeInputWriterTritonTest.Native::class])
class FakeInputWriterTritonTest {
    @get:Rule val folder = TemporaryFolder()

    @After fun releaseRings() {
        FakeInputWriter.releaseAllRingSlots()
    }

    @Test fun anOutputReportIsHandedOutOnceHoweverManyTransportsReadIt() {
        val input = folder.newFolder("input")
        FakeInputWriter.prepareRingSlots(input, 1)
        RandomAccessFile(FakeInputRingPaths.ringFile(input, 0), "rw").use { file ->
            val ring = file.channel.map(FileChannel.MapMode.READ_WRITE, 0, file.length()).order(ByteOrder.LITTLE_ENDIAN)
            assertNull(FakeInputWriter.readTritonOutput(0, 0L))
            publish(ring, 2L, 0x80)
            assertEquals(0x80.toByte(), FakeInputWriter.readTritonOutput(0, 0L)[9])
            assertNull(FakeInputWriter.readTritonOutput(0, 0L))
            publish(ring, 4L, 0x81)
            assertEquals(0x81.toByte(), FakeInputWriter.readTritonOutput(0, 0L)[9])
            assertNull(FakeInputWriter.readTritonOutput(0, 0L))
        }
    }

    private fun publish(ring: ByteBuffer, sequence: Long, reportId: Int) {
        ring.putShort(offset("TRITON_OUTPUT_LENGTH_OFFSET"), 2)
        ring.put(offset("TRITON_OUTPUT_OFFSET"), reportId.toByte())
        ring.putLong(offset("TRITON_OUTPUT_SEQ_OFFSET"), sequence)
    }

    private fun offset(name: String): Int = ReflectionHelpers.getStaticField(FakeInputWriter::class.java, name)

    @Implements(FakeInputWriter::class)
    class Native {
        companion object {
            @JvmStatic @Implementation fun nativeStoreFence() {}
        }
    }
}
