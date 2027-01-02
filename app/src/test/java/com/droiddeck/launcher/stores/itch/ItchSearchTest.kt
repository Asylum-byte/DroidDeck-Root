package com.droiddeck.launcher.stores.itch

import org.junit.Assert.assertEquals
import org.junit.Test

class ItchSearchTest {
    @Test fun searchUrlEncodesQueryAndHandlesBlank() {
        assertEquals("https://itch.io/search?q=celeste", ItchApi.searchUrl("celeste"))
        assertEquals("https://itch.io/search?q=hollow+knight", ItchApi.searchUrl("  hollow knight  "))
        assertEquals("https://itch.io/search?q=c%2B%2B+%26+rust%3F", ItchApi.searchUrl("c++ & rust?"))
        assertEquals("https://itch.io/search", ItchApi.searchUrl(""))
        assertEquals("https://itch.io/search", ItchApi.searchUrl("   "))
    }
}
