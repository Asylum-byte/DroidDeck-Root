package com.droiddeck.launcher.session

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFileAttributeView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SteamDeckIdentityFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir get() = File(temp.root, "steam-deck-identity")

    @After fun releaseFiles() {
        dir.listFiles()?.forEach { it.setWritable(true) }
    }

    private fun assertReadOnly(file: File) {
        val posix = Files.getFileAttributeView(file.toPath(), PosixFileAttributeView::class.java)
        if (posix == null) assertFalse(file.canWrite())
        else assertFalse(posix.readAttributes().permissions().any { it.name.endsWith("_WRITE") })
    }

    @Test fun clientPropertiesAreExactReadOnlyAndStable() {
        val expected = mapOf(
            "arm64" to mapOf("/proc/device-tree/compatible" to "Valve\u0000", "/proc/device-tree/model" to "Jupiter\u0000"),
            "x86_64" to mapOf("/sys/devices/virtual/dmi/id/sys_vendor" to "Valve\n",
                "/sys/devices/virtual/dmi/id/product_name" to "Jupiter\n"),
        )
        for ((arch, properties) in expected) {
            val binds = SteamDeckIdentityFiles.binds(dir, arch, 2)
            assertEquals(properties, binds.associate {
                it.substringAfterLast(':') to File(it.substringBeforeLast(':')).readText()
            })
            val files = binds.map { File(it.substringBeforeLast(':')) }
            val times = files.map { Files.getLastModifiedTime(it.toPath()) }
            for (file in files) {
                assertEquals(dir.canonicalFile, file.canonicalFile.parentFile)
                assertReadOnly(file)
            }
            assertEquals(binds, SteamDeckIdentityFiles.binds(dir, arch, 3))
            assertEquals(times, files.map { Files.getLastModifiedTime(it.toPath()) })
        }
    }

    @Test fun freshLaunchRepairsChangedPermissionsContentsAndMissingFiles() {
        val binds = SteamDeckIdentityFiles.binds(dir, "arm64", 2)
        val model = File(dir, "model")
        val compatible = File(dir, "compatible")
        assertTrue(model.setWritable(true))
        model.writeText("Damaged\u0000")
        assertTrue(compatible.setWritable(true))
        assertEquals(binds, SteamDeckIdentityFiles.binds(dir, "arm64", 2))
        assertEquals("Jupiter\u0000", model.readText())
        assertReadOnly(model)
        assertReadOnly(compatible)
        assertTrue(model.setWritable(true))
        assertTrue(model.delete())
        assertEquals(binds, SteamDeckIdentityFiles.binds(dir, "arm64", 2))
        assertEquals("Jupiter\u0000", model.readText())
    }

    @Test fun bothMountsMustFitBeforeAnyFilesAreStaged() {
        for (room in 0..1) assertTrue(SteamDeckIdentityFiles.binds(dir, "arm64", room).isEmpty())
        assertTrue(SteamDeckIdentityFiles.binds(dir, null, 2).isEmpty())
        assertFalse(dir.exists())
        assertEquals(2, SteamDeckIdentityFiles.binds(dir, "arm64", 2).size)
    }

    @Test fun unsafeExistingTargetIsPreserved() {
        dir.mkdirs()
        val model = File(dir, "model").apply { mkdir() }
        assertThrows(IOException::class.java) { SteamDeckIdentityFiles.binds(dir, "arm64", 2) }
        assertTrue(model.isDirectory)
        assertFalse(dir.listFiles().orEmpty().any { it.name.startsWith("deck") })
    }
}
