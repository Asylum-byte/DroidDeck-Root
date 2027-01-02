package com.droiddeck.launcher.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land", application = android.app.Application::class)
class ValueChipWidthTest {
    @get:Rule val compose = createRobolectricComposeRule()

    private fun width(text: String) =
        compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot().width.value

    @Test fun aChipInAScrollingRowKeepsItsText() {
        compose.setContent {
            DroidDeckTheme {
                CompositionLocalProvider(LocalChipMinWidth provides 0.dp) {
                    Row {
                        Box(Modifier.width(400.dp)) { ValueChip("Most popular", false) {} }
                        Row(Modifier.width(300.dp).horizontalScroll(rememberScrollState())) {
                            ValueChip("Most  popular", false) {}
                        }
                    }
                }
            }
        }
        assertTrue(width("Most popular") > 1f)
        assertTrue(width("Most  popular") >= width("Most popular"))
    }

    @Test fun aLongChipStaysInsideANarrowRow() {
        compose.setContent {
            DroidDeckTheme {
                CompositionLocalProvider(LocalChipMinWidth provides 0.dp) {
                    Box(Modifier.width(120.dp)) { ValueChip("A very long version name that cannot fit", false) {} }
                }
            }
        }
        assertEquals(true, width("A very long version name that cannot fit") in 1f..120f)
    }
}
