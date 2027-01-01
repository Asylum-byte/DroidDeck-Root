package com.droiddeck.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class WaylandLibraryLoadTest {
    /** A second class that loads it can deadlock the app with WaylandCompositor's initializer: see WaylandCompositor.load. */
    @Test fun onlyTheCompositorClassLoadsTheLibrary() {
        val sources = listOf(File("app/src/main/java"), File("src/main/java")).first { it.isDirectory }
        val loaders = sources.walkTopDown()
            .filter { it.extension in setOf("kt", "java") && it.readText().contains("loadLibrary(\"droiddeckwayland\")") }
            .map { it.name }.toList()
        assertEquals(listOf("WaylandCompositor.java"), loaders)
    }
}
