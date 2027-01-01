package com.droiddeck.launcher.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeckyChannelTest {
    private fun release(tag: String, prerelease: Boolean) =
        DeckyManager.Release(tag, prerelease, "PluginLoader-arm64", "https://example.invalid/$tag", null, null, 1, 183)

    @Test fun stableSkipsPrereleasesAndPrereleaseTakesTheNewestTag() {
        val pre = release("v3.4.0-pre1", true)
        val stable = release("v3.3.0", false)
        val channels = DeckyManager.ReleaseChannels(listOf(stable), listOf(pre), listOf(pre, stable))

        assertEquals("v3.3.0", DeckyManager.latest(channels, DeckyManager.BRANCH_STABLE)?.tag)
        assertEquals("v3.4.0-pre1", DeckyManager.latest(channels, DeckyManager.BRANCH_PRERELEASE)?.tag)
    }

    @Test fun prereleaseFollowsAStableThatShippedAfterTheLastPrerelease() {
        val stable = release("v3.3.0", false)
        val pre = release("v3.3.0-pre1", true)
        val channels = DeckyManager.ReleaseChannels(listOf(stable), listOf(pre), listOf(stable, pre))

        assertEquals("v3.3.0", DeckyManager.latest(channels, DeckyManager.BRANCH_PRERELEASE)?.tag)
    }

    @Test fun eachSteamClientGetsTheDeckyItShows() {
        val november = 1793740892L
        val december = 1798075442L
        assertEquals(true, DeckyManager.shows(november, "v3.3.1"))
        assertEquals(false, DeckyManager.shows(november, "v4.0.0"))
        assertEquals(false, DeckyManager.shows(december, "v3.3.1"))
        assertEquals(true, DeckyManager.shows(december, "v4.0.1-pre1"))
        assertEquals(true, DeckyManager.shows(0L, "v4.0.0"))
    }

    @Test fun theSteamBuildIsTheNewestInstalledClient() {
        val packages = java.nio.file.Files.createTempDirectory("steam-package").toFile()
        try {
            assertEquals(0L, DeckyManager.steamBuild(packages))
            fun manifest(name: String, version: String) = java.io.File(packages, name).writeText("\"linuxarm64\"\n{\n\t\"version\"\t\t\"$version\"\n\t\"ok\"\n}\n")
            manifest("steam_client_steamdeck_stable_linuxarm64.manifest", "1793740892")
            assertEquals(1793740892L, DeckyManager.steamBuild(packages))
            manifest("steam_client_linux_arm64_stable_linuxarm64.manifest", "1798075442")
            manifest("steam_client_linux_arm64_stable_linuxarm64.installed", "1999999999")
            assertEquals(1798075442L, DeckyManager.steamBuild(packages))
        } finally {
            packages.deleteRecursively()
        }
    }

    @Test fun stableHasNothingWhenOnlyPrereleasesExist() {
        val pre = release("v3.4.0-pre1", true)
        assertNull(DeckyManager.latest(DeckyManager.ReleaseChannels(emptyList(), listOf(pre), listOf(pre)), DeckyManager.BRANCH_STABLE))
    }
}
