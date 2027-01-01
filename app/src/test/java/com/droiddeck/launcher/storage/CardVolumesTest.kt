package com.droiddeck.launcher.storage

import android.app.Application
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardVolumesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()

    @Before @After fun reset() {
        StorageState.resetForTest()
        StorageSummary.file(app.filesDir).delete()
    }

    private fun card(name: String = "SD card", free: Long = 40): CardVolume {
        val root = File(tmp.root, name).apply { mkdirs() }
        return CardVolume(name, root, File(root, "Android/data/app/files").apply { mkdirs() }, 100, free)
    }

    private fun game(dir: File?, bytes: Long, workshop: Long = 0) =
        GameUsage(dir.hashCode(), "Game", null, "Card", false, 0L, bytes, 0L, 0L, workshop, emptyList(), gameDir = dir)

    private fun tool(bytes: Long, vararg dirs: File) =
        ToolUsage("tool$bytes", "Tool", bytes, ToolState.IN_USE, ToolReason.PROTON, 0, false, emptyList(), dirs.toList())

    private fun report(games: List<GameUsage> = emptyList(), tools: List<ToolUsage> = emptyList()) = StorageReport(
        at = System.currentTimeMillis(), total = 64, free = 32, buckets = Bucket.entries.associateWith { 0L }, prefixes = 0, shaders = 0,
        workshop = 0, flatpak = 0, games = games, tools = tools, leftovers = emptyList(), logs = emptyList(), logBytes = 0,
        components = emptyList(), flatpakApps = emptyList(), flatpakRuntimes = 0, kept = emptyList(), leftoversChecked = true,
    )

    private fun await(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(done())
    }

    @Test fun movedFilesCountUnderWhatTheyBelongTo() {
        val card = card()
        for (f in listOf("proton/build/a", "caches/tools/1/a", "caches/art/1/a", "caches/steam.zip.1-2/a", "caches/shadercache-1/a", "caches/windows-10/1/a", "steam/steamapps/a")) {
            File(card.appFolder, f).apply { parentFile!!.mkdirs(); writeText("x") }
        }
        assertEquals(mapOf(Bucket.TOOLS to 20L, Bucket.SYSTEM to 20L, Bucket.GAME_DATA to 20L), CardVolumes.moved(card) { 10 })
    }

    @Test fun aCardWithNothingOnItIsEmptyAndOneThatCannotBeReadIsUnknown() {
        val card = card()
        assertEquals(emptyMap<Bucket, Long>(), CardVolumes.moved(card))
        File(card.appFolder, "proton").mkdirs()
        assertNull(CardVolumes.moved(card) { null })
    }

    @Test fun onlyWhatIsOnTheCardCounts() {
        val card = card("1234-5678")
        val other = card("1234-56789")
        val report = report(
            games = listOf(game(File(card.root, "lib/a"), 5, 2), game(File(other.root, "lib/b"), 50), game(null, 500), game(File(card.root, "lib/c"), -1, -1)),
            tools = listOf(tool(3, File(card.root, "lib/t")), tool(30, File(card.root, "lib/u"), File(tmp.root, "inside")), tool(300)),
        )
        assertEquals(
            mapOf(Bucket.GAMES to 5L, Bucket.GAME_DATA to 3L, Bucket.TOOLS to 3L),
            CardVolumes.sizes(card, report, mapOf(Bucket.GAME_DATA to 1L)) { -1 },
        )
    }

    @Test fun theCardShowsBeforeTheScanEndsAndItsFilesOnceMeasured() {
        val card = card()
        val scan = CountDownLatch(1)
        StorageState.cardLister = { listOf(card) }
        StorageState.cardMeasure = { mapOf(Bucket.TOOLS to 7L) }
        StorageState.scanner = { scan.await(); report() }

        StorageState.refresh(app)
        await { StorageState.cards.isNotEmpty() }
        assertTrue(StorageState.scanning)
        assertNull(StorageState.cards.single().sizes)

        scan.countDown()
        await { StorageState.cards.single().sizes != null }
        assertEquals(7L, StorageState.cards.single().droiddeck)
    }

    @Test fun aNewScanKeepsTheSizesUntilTheNextAndDropsACardThatWasTakenOut() {
        val card = card()
        StorageState.cardLister = { listOf(card) }
        StorageState.cardMeasure = { mapOf(Bucket.TOOLS to 7L) }
        StorageState.scanner = { report() }
        StorageState.refresh(app)
        await { StorageState.cards.singleOrNull()?.sizes != null }

        StorageState.cardLister = { listOf(card.copy(free = 10)) }
        StorageState.cardMeasure = { null }
        StorageState.refresh(app, force = true)
        await { !StorageState.scanning && StorageState.cards.single().free == 10L }
        assertEquals(7L, StorageState.cards.single().droiddeck)

        StorageState.cardLister = { emptyList() }
        StorageState.refresh(app, force = true)
        await { !StorageState.scanning && StorageState.cards.isEmpty() }
    }
}
