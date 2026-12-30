package com.droiddeck.launcher

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMemoryTrimTest {
    @Test
    fun clearsCachesAtRunningLowAndHigherTrimLevels() {
        assertFalse(App.shouldClearCachesOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertTrue(App.shouldClearCachesOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(App.shouldClearCachesOnTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(App.shouldClearCachesOnTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertTrue(App.shouldClearCachesOnTrim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertTrue(App.shouldClearCachesOnTrim(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertTrue(App.shouldClearCachesOnTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun coilMemoryPercentIsBelowDefaultQuarterHeap() {
        assertTrue(App.COIL_MEMORY_PERCENT > 0.0)
        assertTrue(App.COIL_MEMORY_PERCENT < 0.25)
    }
}
