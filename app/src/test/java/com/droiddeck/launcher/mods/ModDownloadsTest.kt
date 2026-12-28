package com.droiddeck.launcher.mods

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModDownloadsTest {
    @Test fun eachSiteAndGameGetsItsOwnFolder() {
        val dir = ModDownloads.folder(File("/sdcard/Download/DroidDeck/Mods"), GameBananaSite, SiteGame("1", "Sample: Game / Two"))
        assertEquals("/sdcard/Download/DroidDeck/Mods/GameBanana/Sample Game Two", dir.path)
    }

    @Test fun namesLoseCharactersFoldersCannotHold() {
        assertEquals("a b", ModDownloads.safe("a\u0000/b"))
        assertEquals("Mod", ModDownloads.safe("..."))
        assertEquals("file.zip", ModDownloads.safe("file.zip"))
    }

    @Test fun digestsMatchTheSitesHashes() {
        val file = File.createTempFile("mod", ".bin").apply { writeText("abc"); deleteOnExit() }
        assertEquals("900150983cd24fb0d6963f7d28e17f72", ModHttp.digest(file, "MD5"))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", ModHttp.digest(file, "SHA-1"))
    }
}
