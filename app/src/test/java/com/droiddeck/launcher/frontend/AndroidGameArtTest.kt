package com.droiddeck.launcher.frontend

import com.droiddeck.launcher.HomeApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AndroidGameArtTest {
    private val context get() = RuntimeEnvironment.getApplication()
    @get:Rule val tmp = TemporaryFolder()

    private fun app(serial: Long = 0L) = HomeApp.LaunchableApp("A Game", "com.example.game", "com.example.game.Main", null, game = true, userSerial = serial)

    private fun image(name: String, size: Int): AddedGameArt.Option {
        val file = File(tmp.root, name).apply { writeBytes(ByteArray(size) { 1 }) }
        return AddedGameArt.Option(AddedGameArt.FILE, file.path, file.path)
    }

    @Test fun aChosenCoverIsShownAgainAfterARestartAndEachPieceStaysItsOwn() {
        assertTrue(AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("cover.png", 9)))
        assertTrue(AndroidGameArt.choose(context, app(), AddedGameArt.Slot.WIDE, image("wide.jpg", 5)))
        AndroidGameArt.load(context)
        val art = AndroidGameArt.chosen.getValue(app().key)
        assertEquals(9L, art.cover?.length())
        assertEquals(5L, art.wide?.length())
        assertEquals(listOf(AddedGameArt.FILE, AddedGameArt.FILE), AndroidGameArt.describe(context, app()).map { it.source })
    }

    @Test fun aNewChoiceReplacesTheFormerOne() {
        AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("one.png", 9))
        val former = AndroidGameArt.chosen.getValue(app().key).cover!!
        AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("two.png", 7))
        assertEquals(7L, AndroidGameArt.chosen.getValue(app().key).cover?.length())
        assertFalse(former.exists())
    }

    @Test fun aWorkProfileCopyKeepsItsOwnArt() {
        AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("one.png", 9))
        AndroidGameArt.choose(context, app(10L), AddedGameArt.Slot.COVER, image("two.png", 7))
        AndroidGameArt.reset(context, app(), AddedGameArt.Slot.COVER)
        assertNull(AndroidGameArt.chosen[app().key])
        assertEquals(7L, AndroidGameArt.chosen.getValue(app(10L).key).cover?.length())
    }

    @Test fun resettingGoesBackToTheIcon() {
        AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("one.png", 9))
        AndroidGameArt.reset(context, app(), AddedGameArt.Slot.COVER)
        assertTrue(AndroidGameArt.chosen.isEmpty())
        val cover = AndroidGameArt.describe(context, app()).first()
        assertFalse(cover.chosen)
        assertEquals(AddedGameArt.AUTO, cover.source)
        assertEquals("", AndroidGameArt.chosenSource(context, app(), AddedGameArt.Slot.COVER).second)
    }

    @Test fun anImageThatCannotBeReadChangesNothing() {
        AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("one.png", 9))
        val missing = File(tmp.root, "gone.png").path
        assertFalse(AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, AddedGameArt.Option(AddedGameArt.FILE, missing, missing)))
        assertEquals(9L, AndroidGameArt.chosen.getValue(app().key).cover?.length())
    }

    private fun folder() = File(context.filesDir, "android-art/${app().key}")

    @Test fun choicesMadeAtTheSameTimeLeaveOneImage() {
        val options = (1..8).map { image("$it.png", it) }
        repeat(20) {
            val start = java.util.concurrent.CountDownLatch(1)
            val saves = options.map { Thread { start.await(); AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, it) }.apply { start() } }
            start.countDown()
            saves.forEach { it.join() }
            val cover = AndroidGameArt.chosen.getValue(app().key).cover!!
            assertEquals(listOf(cover.name), folder().list { _, name -> name.startsWith("chosen-") }!!.toList())
            assertEquals(options[cover.length().toInt() - 1].full, AndroidGameArt.chosenSource(context, app(), AddedGameArt.Slot.COVER).second)
        }
    }

    @Test fun aChoiceThatCannotBeSavedKeepsTheFormerOne() {
        val former = image("one.png", 9)
        AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, former)
        File(folder(), "source-${AddedGameArt.Slot.COVER.key}.tmp").mkdirs()
        assertFalse(AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("two.png", 7)))
        AndroidGameArt.load(context)
        assertEquals(9L, AndroidGameArt.chosen.getValue(app().key).cover?.length())
        assertEquals(former.full, AndroidGameArt.chosenSource(context, app(), AddedGameArt.Slot.COVER).second)
    }

    @Test fun anImageThatCannotBeWrittenIsRefused() {
        val blocked = File(tmp.root, "blocked").apply { writeText("") }
        assertNull(AddedGameArt.storeNew(blocked, AddedGameArt.Slot.COVER, image("one.png", 9)))
    }

    @Test fun resettingAlsoDropsAnImageLeftByAnInterruptedChange() {
        AndroidGameArt.choose(context, app(), AddedGameArt.Slot.COVER, image("one.png", 9))
        File(folder(), "chosen-${AddedGameArt.Slot.COVER.key}-0000000000001.png").writeBytes(ByteArray(3))
        AndroidGameArt.reset(context, app(), AddedGameArt.Slot.COVER)
        assertNull(AndroidGameArt.chosen[app().key])
    }
}
