package com.droiddeck.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsRowWidthTest {
    @Test
    fun aWideValueLeavesRoomForTheWidestWordOfTheLabel() {
        assertEquals(320, controlWidthLimit(rowWidth = 400, widestWord = 80))
    }

    @Test
    fun aVeryLongWordTakesAtMostHalfTheRow() {
        assertEquals(200, controlWidthLimit(rowWidth = 400, widestWord = 350))
    }

    @Test
    fun anEmptyLabelLeavesTheWholeRow() {
        assertEquals(400, controlWidthLimit(rowWidth = 400, widestWord = 0))
    }
}
