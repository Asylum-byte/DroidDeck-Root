package com.droiddeck.launcher.session

import com.droiddeck.launcher.core.CpuCores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DisplayCoresTest {
    @get:Rule val folder = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val all = CpuCores.all.toSet()
    private val first = setOf(CpuCores.all.first())
    private val last = setOf(CpuCores.all.last())
    private val masks = HashMap<Int, Set<Int>>()
    private val every = (0..7).toSet()
    private var refuse = 0

    @Before fun clear() {
        app.getSharedPreferences("session", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun program(pid: Int, name: String, vararg threads: Int) {
        folder.newFolder("$pid", "task")
        folder.root.resolve("$pid/comm").writeText("$name\n")
        for (tid in listOf(pid, *threads.toTypedArray())) {
            folder.root.resolve("$pid/task/$tid").mkdir()
            masks[tid] = every
        }
    }

    private fun ticks(pid: Int, value: Long) =
        folder.root.resolve("$pid/stat").writeText("$pid (a) b) S 1 1 1 0 -1 0 0 0 0 0 $value 0 0 0 20 0 1 0 5 0 0\n")

    private val pins by lazy {
        DisplayCores.Pins(folder.root, { masks[it]?.let { cores -> CpuCores.toMask(cores, 8) } }, { tid, mask ->
            if (refuse == 0) masks[tid] = CpuCores.ofMask(mask) intersect every
            refuse
        })
    }

    private fun wanted(cores: Set<Int>, compositor: Set<Int> = cores) = DisplayCores.Wanted(cores, compositor)

    @Test fun theDisplayFollowsTheGameCoresUntilItHasItsOwn() {
        val games = CpuCores.format(first)
        assertEquals(wanted(first), DisplayCores.wanted(false, CpuCores.format(last), games, null))
        assertEquals(wanted(last), DisplayCores.wanted(true, CpuCores.format(last), games, null))
        assertEquals(wanted(all), DisplayCores.wanted(true, "", games, null))
        assertEquals(wanted(emptySet()), DisplayCores.wanted(false, "", CpuCores.format(all), null))
    }

    @Test fun aSteamClientOverrideKeepsTheCompositorUnlessTheDisplayHasItsOwnCores() {
        val games = CpuCores.format(first)
        val client = CpuCores.format(last)
        assertEquals(wanted(first, last), DisplayCores.wanted(false, "", games, client))
        assertEquals(wanted(emptySet(), last), DisplayCores.wanted(false, "", "", client))
        assertEquals(wanted(all), DisplayCores.wanted(true, "", games, client))
    }

    @Test fun onlyTheDisplayProgramsAreBoundWithEveryThread() {
        program(10, "gamescope-wl", 11)
        program(20, "Xwayland", 21, 22)
        program(30, "mangoapp")
        program(40, "gamescopereaper")
        program(50, "game.exe")
        pins.apply(wanted(setOf(3, 4)))
        assertEquals(every, masks[10])
        pins.apply(wanted(setOf(3, 4)))
        for (tid in listOf(10, 11, 20, 21, 22, 30)) assertEquals(setOf(3, 4), masks[tid])
        assertEquals(every, masks[40])
        assertEquals(every, masks[50])
        assertEquals(setOf(3, 4), pins.held)
        assertEquals(every, pins.reachable)
    }

    @Test fun liftingTheRestrictionGivesEveryCoreBack() {
        program(20, "Xwayland", 21)
        pins.apply(wanted(setOf(3)))
        assertEquals(setOf(3), masks[21])
        pins.apply(wanted(emptySet()))
        assertEquals(every, masks[20])
        assertEquals(every, masks[21])
        assertTrue(pins.held.isEmpty())
    }

    @Test fun withoutARestrictionNothingIsBound() {
        program(20, "Xwayland")
        masks[20] = setOf(5)
        pins.apply(wanted(emptySet()))
        assertEquals(setOf(5), masks[20])
    }

    @Test fun everyCoreIsGivenToADesktopThatStartedOnFewer() {
        program(20, "kwin_wayland", 21)
        program(30, "Xwayland")
        for (tid in listOf(20, 21, 30)) masks[tid] = setOf(5)
        pins.apply(wanted(every))
        for (tid in listOf(20, 21, 30)) assertEquals(every, masks[tid])
        assertTrue((pins.reachable - pins.held).isEmpty())
    }

    @Test fun coresOutsideAnInheritedRestrictionStillCountAsReachable() {
        program(20, "kwin_wayland", 21)
        for (tid in listOf(20, 21)) masks[tid] = setOf(4, 5)
        pins.apply(wanted(setOf(4, 5)))
        for (tid in listOf(20, 21)) assertEquals(setOf(4, 5), masks[tid])
        assertEquals(setOf(4, 5), pins.held)
        assertEquals(every, pins.reachable)
    }

    @Test fun aRefusedBindingIsNotTakenForAHeldOne() {
        program(20, "Xwayland")
        refuse = 22
        pins.apply(wanted(setOf(3)))
        assertTrue(pins.held.isEmpty())
    }

    private fun load(game: Set<Int>, used: Long, other: Long = 0): Double {
        program(50, "game.exe")
        program(60, "steam")
        masks[50] = game
        var now = 1_000L
        return DisplayCores.Load(folder.root, { masks[it]?.let { cores -> CpuCores.toMask(cores, 8) } }, { now }, 100.0).use { load ->
            ticks(50, 100)
            ticks(60, 100)
            assertNull(load.sample(setOf(3, 4), every - setOf(3, 4)))
            now += 5_000
            ticks(50, 100 + used)
            ticks(60, 100 + other)
            load.sample(setOf(3, 4), every - setOf(3, 4))!!
        }
    }

    @Test fun aProgramKeptOnTheDisplayCoresFillsThem() = assertEquals(0.9, load(setOf(3, 4), 900), 0.001)

    @Test fun aGameOnMoreCoresFillsTheDisplayCoresToo() = assertEquals(0.95, load(setOf(2, 3, 4, 5, 6, 7), 2_850), 0.001)

    @Test fun workOnEveryCoreIsSharedOut() = assertEquals(0.3, load(setOf(0, 1), 0, 1_200), 0.001)

    @Test fun workOnOtherCoresDoesNotCount() = assertEquals(0.0, load(setOf(0, 1), 900), 0.001)

    @Test fun fullDisplayCoresDoNotCountWhenEveryOtherCoreIsFullToo() = assertEquals(0.0, load(every, 3_900), 0.001)

    @Test fun onlyCoresThatStayFullCountAsCrowded() {
        val crowding = DisplayCores.Crowding()
        repeat(DisplayCores.Crowding.PASSES - 1) { assertFalse(crowding.add("1", 0.95)) }
        assertFalse(crowding.add("1", 0.5))
        repeat(DisplayCores.Crowding.PASSES - 1) { assertFalse(crowding.add("1", 0.95)) }
        assertFalse(crowding.add("2", 0.95))
        assertFalse(crowding.add("2", null))
        repeat(DisplayCores.Crowding.PASSES - 1) { assertFalse(crowding.add("2", 1.0)) }
        assertTrue(crowding.add("2", 1.0))
    }

    @Test fun theChoiceForAGameIsRemembered() {
        assertFalse(SessionPrefs.crowdedDisplayIgnored(app, "480"))
        SessionPrefs.ignoreCrowdedDisplay(app, "480")
        SessionPrefs.ignoreCrowdedDisplay(app, "570")
        assertTrue(SessionPrefs.crowdedDisplayIgnored(app, "480"))
        assertTrue(SessionPrefs.crowdedDisplayIgnored(app, "570"))
        assertFalse(SessionPrefs.crowdedDisplayIgnored(app, "1"))
        assertTrue(SessionPrefs.crowdedDisplayIgnored(app, "game:480"))
        SessionPrefs.ignoreCrowdedDisplay(app, "game:620")
        assertTrue(SessionPrefs.crowdedDisplayIgnored(app, "620"))
        SessionPrefs.ignoreCrowdedDisplay(app, "program:730")
        assertFalse(SessionPrefs.crowdedDisplayIgnored(app, "730"))
    }

    @Test fun usingEveryCoreEndsTheRestriction() {
        SessionPrefs.setGameCpus(app, CpuCores.format(first))
        assertEquals(wanted(first), DisplayCores.wanted(app, steam = true))
        DisplayCores.useEveryCore(app)
        assertEquals(wanted(all), DisplayCores.wanted(app, steam = true))
    }
}
