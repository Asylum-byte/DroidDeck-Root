package com.droiddeck.launcher.ui

import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerActionsSizeTest {
    /** Android passes at most 255 argument slots, `this` included. Past that the session screen does not load; no JVM test notices. */
    @Test fun theConstructorFitsAndroidsArgumentLimit() {
        val slots = DrawerActions::class.java.declaredConstructors.maxOf { constructor ->
            1 + constructor.parameterTypes.sumOf { type -> if (type == Long::class.java || type == Double::class.java) 2L else 1L }
        }
        assertTrue("$slots argument slots: group some of DrawerActions' parameters", slots <= 255)
    }
}
