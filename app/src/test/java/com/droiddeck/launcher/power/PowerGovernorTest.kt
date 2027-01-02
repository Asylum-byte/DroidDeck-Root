package com.droiddeck.launcher.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerGovernorTest {
    private fun governor() = AutoGovernor(bounds = intArrayOf(10, 10, 8), floors = intArrayOf(0, 0, 0))

    private fun ok(pressure: Double = 0.3) = AutoSample(60.0, 0.0, doubleArrayOf(pressure, pressure, pressure), 60.0)
    private fun slow(pressure: DoubleArray = doubleArrayOf(0.9, 0.5, 0.5)) = AutoSample(40.0, 0.0, pressure, 60.0)

    @Test fun startsAtTheBounds() {
        assertEquals(listOf(10, 10, 8), governor().ceilings.toList())
    }

    @Test fun highTargetsKeepTheOriginalProbeOrderAndRecovery() {
        for (fps in listOf(61, 90, 120)) {
            val original = AutoGovernor(intArrayOf(15, 15, 13), intArrayOf(7, 7, 4))
            val pinned = AutoGovernor(intArrayOf(15, 15, 13), intArrayOf(7, 7, 4), pinnedCpus = setOf(0, 1))
            repeat(180) { tick ->
                val speed = if (tick in 114..122) fps * 0.8 else fps.toDouble()
                val sample = AutoSample(speed, 0.0, doubleArrayOf(1.0, 1.0, 0.5), 60.0)
                assertEquals(original.tick(sample, fps, Bias.COOL), pinned.tick(sample, fps, Bias.COOL))
                assertEquals(original.ceilings.toList(), pinned.ceilings.toList())
                assertEquals(original.status, pinned.status)
            }
        }
    }

    @Test fun pinnedClustersTakeTurnsBeforeAnIdleGpuAndKeepTheirFloors() {
        val g = AutoGovernor(intArrayOf(15, 15, 13), intArrayOf(7, 7, 4), pinnedCpus = setOf(0, 1))
        val held = AutoSample(30.0, 0.0, doubleArrayOf(1.0, 1.0, 0.5), 60.0)
        repeat(47) { g.tick(held, 30, Bias.COOL) }
        assertEquals(listOf(7, 7, 13), g.ceilings.toList())
        repeat(6) { g.tick(held, 30, Bias.COOL) }
        assertEquals(listOf(7, 7, 12), g.ceilings.toList())
    }

    @Test fun aFailedProbeKeepsItsLearnedFloorAndPersistentMissesRestoreBothClusters() {
        val g = AutoGovernor(intArrayOf(10, 10, 8), intArrayOf(5, 5, 3),
            initial = intArrayOf(8, 8, 6), pinnedCpus = setOf(0, 1))
        repeat(5) { g.tick(ok(), 60, Bias.COOL) }
        assertEquals(listOf(6, 8, 6), g.ceilings.toList())
        assertTrue(g.tick(slow(), 60, Bias.COOL))
        assertEquals(listOf(8, 8, 6), g.ceilings.toList())
        assertTrue(g.tick(slow(), 60, Bias.COOL))
        assertEquals(listOf(10, 10, 6), g.ceilings.toList())
        repeat(24) { g.tick(ok(), 60, Bias.COOL) }
        assertEquals(listOf(8, 5, 6), g.ceilings.toList())
    }

    @Test fun maxBiasAndMarginalFramesKeepTheRegularProbeOrder() {
        for ((bias, sample) in listOf(
            Bias.MAX to ok(1.0),
            Bias.EVEN to AutoSample(58.0, 0.0, doubleArrayOf(0.5, 1.0), 60.0),
            Bias.COOL to AutoSample(60.0, 0.02, doubleArrayOf(0.5, 1.0), 60.0),
        )) {
            val g = AutoGovernor(intArrayOf(10, 10), intArrayOf(5, 5), pinnedCpus = setOf(1))
            repeat(bias.holdSeconds) { g.tick(sample, 60, bias) }
            assertEquals(listOf(9, 10), g.ceilings.toList())
        }
    }

    @Test fun pinnedCpusRespectBatteryProtection() {
        val g = AutoGovernor(intArrayOf(10, 10), intArrayOf(5, 5), pinnedCpus = setOf(1))
        repeat(Bias.EVEN.holdSeconds) { g.tick(ok(), 60, Bias.EVEN) }
        assertEquals(listOf(10, 8), g.ceilings.toList())
        repeat(5) { g.tick(AutoSample(25.0, 0.5, doubleArrayOf(1.0, 1.0), 60.0, 43.0), 60, Bias.EVEN, 40) }
        assertEquals(AutoStatus.THERMAL, g.status)
        assertTrue(g.ceilings[1] <= 8)
    }

    @Test fun lowersOneResourceOnceTheGameHasBeenSteady() {
        val g = governor()
        repeat(Bias.COOL.holdSeconds - 1) { assertEquals(false, g.tick(ok(), 60, Bias.COOL)) }
        assertTrue(g.tick(ok(), 60, Bias.COOL))
        assertEquals(1, g.ceilings.indices.count { g.ceilings[it] < intArrayOf(10, 10, 8)[it] })
        assertEquals(AutoStatus.LOWERING, g.status)
    }

    @Test fun cutsTwoStepsWhereThereIsPlentyOfRoom() {
        val g = governor()
        repeat(Bias.COOL.holdSeconds) { g.tick(AutoSample(60.0, 0.0, doubleArrayOf(0.1, 0.9, 0.9), 60.0), 60, Bias.COOL) }
        assertEquals(8, g.ceilings[0])
    }

    @Test fun undoesACutThatCostFramesAndDoesNotRepeatIt() {
        val g = governor()
        repeat(Bias.COOL.holdSeconds) { g.tick(ok(0.45), 60, Bias.COOL) }
        val cut = g.ceilings.indices.first { g.ceilings[it] < intArrayOf(10, 10, 8)[it] }
        val before = intArrayOf(10, 10, 8)[cut]
        assertTrue(g.tick(slow(), 60, Bias.COOL))
        assertEquals(before, g.ceilings[cut])
        assertEquals(AutoStatus.RAISING, g.status)
        repeat(60) { g.tick(ok(0.45), 60, Bias.COOL) }
        assertTrue(g.ceilings[cut] >= before)
    }

    @Test fun raisesTheMostPressedResourceWhenBehind() {
        val g = AutoGovernor(intArrayOf(10, 10, 8), intArrayOf(0, 0, 0), initial = intArrayOf(4, 4, 4))
        assertTrue(g.tick(AutoSample(40.0, 0.0, doubleArrayOf(0.2, 0.99, 0.3), 60.0), 60, Bias.COOL))
        assertEquals(listOf(4, 5, 4), g.ceilings.toList())
    }

    @Test fun maxBiasRaisesTwoSteps() {
        val g = AutoGovernor(intArrayOf(10, 10, 8), intArrayOf(0, 0, 0), initial = intArrayOf(4, 4, 4))
        g.tick(AutoSample(40.0, 0.0, doubleArrayOf(0.2, 0.99, 0.3), 60.0), 60, Bias.MAX)
        assertEquals(6, g.ceilings[1])
    }

    @Test fun lateFramesCountAsBehindEvenAtTheTargetRate() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(0), initial = intArrayOf(4))
        assertTrue(g.tick(AutoSample(60.0, 0.5, doubleArrayOf(0.9), 60.0), 60, Bias.COOL))
        assertEquals(5, g.ceilings[0])
    }

    @Test fun anUnreachableTargetIsReportedAndNothingMoves() {
        val g = AutoGovernor(intArrayOf(3, 3), intArrayOf(0, 0))
        repeat(AutoGovernor.UNREACHABLE_S + 2) { g.tick(slow(doubleArrayOf(1.0, 1.0)), 60, Bias.COOL) }
        assertEquals(AutoStatus.UNREACHABLE, g.status)
        assertEquals(listOf(3, 3), g.ceilings.toList())
    }

    @Test fun neverLeavesItsBounds() {
        val g = AutoGovernor(intArrayOf(5, 5), intArrayOf(2, 2))
        repeat(400) { g.tick(ok(0.05), 60, Bias.MAX) }
        assertTrue(g.ceilings.all { it in 2..5 })
        assertEquals(listOf(2, 2), g.ceilings.toList())
        repeat(100) { g.tick(slow(doubleArrayOf(1.0, 1.0)), 60, Bias.MAX) }
        assertTrue(g.ceilings.all { it in 2..5 })
    }

    @Test fun menusAndLoadingScreensAreIgnored() {
        val g = governor()
        repeat(50) { assertEquals(false, g.tick(AutoSample(0.0, 0.0, doubleArrayOf(0.0, 0.0, 0.0), 60.0), 60, Bias.COOL)) }
        assertEquals(listOf(10, 10, 8), g.ceilings.toList())
    }

    @Test fun aHotChipLosesAStepEvenWhileFramesHold() {
        val g = governor()
        var moved = false
        repeat(AutoGovernor.THERMAL_HOLD_S + 1) { moved = g.tick(AutoSample(60.0, 0.0, doubleArrayOf(0.5, 0.5, 0.5), 92.0), 60, Bias.COOL) || moved }
        assertTrue(moved)
        assertEquals(AutoStatus.THERMAL, g.status)
        assertEquals(1, g.ceilings.indices.count { g.ceilings[it] < intArrayOf(10, 10, 8)[it] })
    }

    @Test fun slowFramesDoNotUndoAHotChipCutUntilItCools() {
        for (bias in Bias.entries) {
            val g = AutoGovernor(intArrayOf(10), intArrayOf(7), thermalGuardC = 82.0)
            val hot = AutoSample(40.0, 0.4, doubleArrayOf(1.0), 82.0)
            repeat(AutoGovernor.THERMAL_HOLD_S * 4) { tick ->
                g.tick(hot, 60, bias)
                assertEquals(maxOf(7, 10 - (tick + 1) / AutoGovernor.THERMAL_HOLD_S), g.ceilings.single())
            }
            assertEquals(AutoStatus.THERMAL, g.status)
            assertTrue(g.tick(slow(), 60, bias))
            assertEquals(AutoStatus.RAISING, g.status)
        }
    }

    @Test fun aBriefChipSpikeDoesNotBlockFrameRecovery() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(6), initial = intArrayOf(7))
        assertTrue(g.tick(AutoSample(40.0, 0.4, doubleArrayOf(1.0), 92.0), 60, Bias.MAX))
        assertEquals(9, g.ceilings.single())
        assertTrue(g.tick(slow(), 60, Bias.MAX))
        assertEquals(10, g.ceilings.single())
    }

    @Test fun holdingPaceAfterCoolingClearsTheThermalStatus() {
        val g = governor()
        repeat(AutoGovernor.THERMAL_HOLD_S) {
            g.tick(AutoSample(60.0, 0.0, doubleArrayOf(0.5, 0.5, 0.5), 92.0), 60, Bias.COOL)
        }
        assertEquals(AutoStatus.THERMAL, g.status)
        g.tick(ok(), 60, Bias.COOL)
        assertEquals(AutoStatus.HOLDING, g.status)
    }

    @Test fun aWarmBatteryLowersClocksAndBlocksRaising() {
        val g = AutoGovernor(intArrayOf(10, 10), intArrayOf(0, 0), initial = intArrayOf(6, 6))
        var moved = false
        repeat(AutoGovernor.THERMAL_HOLD_S + 1) {
            moved = g.tick(AutoSample(40.0, 0.5, doubleArrayOf(1.0, 1.0), 60.0, batteryC = 41.0), 60, Bias.MAX, batteryLimitC = 40) || moved
        }
        assertTrue(moved)
        assertEquals(AutoStatus.THERMAL, g.status)
        assertTrue(g.ceilings.all { it <= 6 })
        assertTrue(g.tick(AutoSample(40.0, 0.5, doubleArrayOf(1.0, 1.0), 60.0, batteryC = 38.0), 60, Bias.MAX, batteryLimitC = 40))
    }
}
