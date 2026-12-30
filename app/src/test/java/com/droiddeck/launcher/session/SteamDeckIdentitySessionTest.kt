package com.droiddeck.launcher.session

import android.app.Application
import android.content.Context
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.runtime.LinuxRuntimeRootPrefixTest
import com.droiddeck.launcher.runtime.NativeGuest
import com.droiddeck.launcher.runtime.ProotFastPath
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class,
    shadows = [LinuxRuntimeRootPrefixTest.Uname::class])
class SteamDeckIdentitySessionTest {
    private val context = RuntimeEnvironment.getApplication()
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val dir = File(context.noBackupFilesDir, "steam-deck-identity")
    private val shared = listOf("/proc", "/sys", "/card:/mnt/lib", "/host/layer:/npu")
    private val root = LinuxRuntime.rootDir(context)

    @After fun releaseFiles() {
        dir.listFiles()?.forEach { it.setWritable(true) }
    }

    private fun launch(
        enabled: Boolean, arch: String? = "arm64", mode: String = "steam",
        restoring: Boolean = false, fastPath: Boolean = false, required: List<String> = shared,
    ): List<String> {
        prefs.edit().putBoolean("steamDeckIdentity", enabled).commit()
        LinuxRuntime.rememberSessionBinds(required)
        return SteamDeckIdentity.sessionBinds(context, required, mode, arch, restoring, fastPath)
    }

    @Test fun selectedClientGetsItsOwnTwoFilesInBothLaunchEnvironments() {
        val expected = mapOf(
            "arm64" to mapOf("/proc/device-tree/compatible" to "Valve\u0000", "/proc/device-tree/model" to "Jupiter\u0000"),
            "x86_64" to mapOf("/sys/devices/virtual/dmi/id/sys_vendor" to "Valve\n",
                "/sys/devices/virtual/dmi/id/product_name" to "Jupiter\n"),
        )
        for ((arch, properties) in expected) {
            val specs = launch(true, arch, fastPath = true)
            assertEquals(shared, specs.take(shared.size))
            val identity = specs.drop(shared.size)
            assertEquals(properties, identity.associate {
                it.substringAfterLast(':') to File(it.substringBeforeLast(':')).readText()
            })
            identity.forEach {
                val file = File(it.substringBeforeLast(':'))
                assertEquals(dir.canonicalFile, file.canonicalFile.parentFile)
            }
            val command = LinuxRuntime.commandWithBinds(context, root, specs, listOf("/bin/true"))
            assertEquals(specs, command.zipWithNext().filter { it.first == "-b" }.map { it.second })
            val key = requireNotNull(ProotFastPath.key(root, specs))
            assertTrue("PROOT_FP_BINDS=" + specs.joinToString("|") in ProotFastPath.guestEnv(root, specs, key))
            val native = NativeGuest.sessionEnvironment(root, specs, "/bin/true").getValue("DDNATV_BINDS")
            identity.forEach { assertTrue(it in native.split('|')) }
            assertEquals(shared, LinuxRuntime.lastBinds(context))
            assertEquals(specs, launch(true, arch))
        }
    }

    @Test fun disabledDesktopStandaloneAndRestoreDoNotStageOrRemoveFiles() {
        assertEquals(shared, launch(false))
        assertEquals(shared, launch(true, mode = "desktop"))
        assertEquals(shared, launch(true, mode = "run"))
        assertEquals(shared, launch(true, restoring = true))
        assertEquals(shared, launch(true, arch = null))
        assertFalse(dir.exists())
        val identity = launch(true).drop(shared.size)
        assertEquals(2, identity.size)
        assertEquals(shared, launch(false))
        assertEquals(shared, launch(false, restoring = true))
        assertEquals(shared, launch(true, "x86_64", restoring = true))
        identity.forEach { assertTrue(File(it.substringBeforeLast(':')).isFile) }
    }

    @Test fun optionalIdentityFitsOnlyAsAPairAfterRequiredMounts() {
        for (room in 0..3) {
            val required = shared + List(ProotFastPath.MAX_BINDS - shared.size - room) { "/host/$it:/guest/$it" }
            val specs = launch(true, fastPath = true, required = required)
            assertEquals(required, specs.take(required.size))
            assertEquals(if (room >= 2) 2 else 0, specs.size - required.size)
            assertNotNull(ProotFastPath.key(root, specs))
        }
    }

    @Test fun stagingFailureLeavesRequiredMountsUsable() {
        dir.mkdirs()
        File(dir, "model").mkdir()
        assertEquals(shared, launch(true))
        assertEquals(shared, LinuxRuntime.lastBinds(context))
    }
}
