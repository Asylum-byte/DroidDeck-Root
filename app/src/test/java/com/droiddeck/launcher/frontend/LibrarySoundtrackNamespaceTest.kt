package com.droiddeck.launcher.frontend

import com.droiddeck.launcher.session.SessionPrefs
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibrarySoundtrackNamespaceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun manifest(appId: Int, name: String, namespace: String? = null): String = buildString {
        append("\"AppState\"\n{\n")
        append("\t\"appid\"\t\t\"$appId\"\n")
        append("\t\"name\"\t\t\"$name\"\n")
        append("\t\"StateFlags\"\t\t\"4\"\n")
        append("\t\"installdir\"\t\t\"$name\"\n")
        if (namespace != null) append("\t\"DroidDeckNamespace\"\t\t\"$namespace\"\n")
        append("}\n")
    }
    @Test
    fun aSoundtrackIsListedFromItsOwnFolderWhenAGameOfTheSameNameExists() {
        SessionPrefs.setGameStorage(app, SessionPrefs.GAME_STORAGE_OFF, "")
        val apps = File(SessionPrefs.steamRoot(app, "x86_64"), "steamapps").apply { mkdirs() }
        File(apps, "common/Soundtrack").mkdirs()
        File(apps, "music/Soundtrack").mkdirs()
        File(apps, "appmanifest_990430.acf").writeText(manifest(990430, "Soundtrack", namespace = "music"))
        assertEquals(emptyList<String>(), Library.steamGames(app, arch = "x86_64").map { it.name })
        val soundtrack = Library.soundtracks(app, arch = "x86_64").single()
        assertEquals("Soundtrack", soundtrack.name)
        assertEquals(File(apps, "music/Soundtrack"), soundtrack.gameFiles)
        assertTrue(soundtrack.soundtrack)
    }
    @Test
    fun aManifestWithoutANamespaceStillPrefersTheCommonFolder() {
        SessionPrefs.setGameStorage(app, SessionPrefs.GAME_STORAGE_OFF, "")
        val apps = File(SessionPrefs.steamRoot(app, "x86_64"), "steamapps").apply { mkdirs() }
        File(apps, "common/Pair").mkdirs()
        File(apps, "music/Pair").mkdirs()
        File(apps, "appmanifest_440.acf").writeText(manifest(440, "Pair"))
        val game = Library.steamGames(app, arch = "x86_64").single()
        assertEquals("Pair", game.name)
        assertEquals(File(apps, "common/Pair"), game.gameFiles)
        assertEquals(emptyList<String>(), Library.soundtracks(app, arch = "x86_64").map { it.name })
    }
}
