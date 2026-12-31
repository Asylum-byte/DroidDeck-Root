package com.droiddeck.launcher.files

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.ui.createRobolectricComposeRule
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// Compose packs a single dimension into at most 18 bits (262143px), so a fixed document-height
// box throws while a naturally sized one composes. The editor relies on the latter.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TextEditorTallLayoutTest {
    @get:Rule val compose = createRobolectricComposeRule()

    private val tallDocument = buildString {
        repeat(20_000) { append("line ").append(it).append('\n') }
    }

    @Test
    fun naturallySizedTallDocumentComposes() {
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Box(Modifier.fillMaxWidth()) {
                        BasicTextField(
                            value = tallDocument,
                            onValueChange = {},
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun fixedHeightBeyondTheConstraintsLimitFails() {
        var failed = false
        try {
            compose.setContent { Box(Modifier.fillMaxWidth().height(300_000.dp)) }
            compose.waitForIdle()
        } catch (expected: IllegalArgumentException) {
            failed = true
        }
        assertTrue("a 300000px fixed height must exceed the representable limit", failed)
    }

    @Test
    fun overLimitDocumentOpensInReadingMode() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "tall-reading.txt").apply { writeText(tallDocument) }
        compose.setContent {
            MaterialTheme {
                TextEditorScreen(
                    file = file,
                    onExit = {},
                )
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("line 5")).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun narrowingAnEditableDocumentSwitchesToReadingMode() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "narrowed-reading.txt").apply { writeText("word ".repeat(60_000)) }
        var width by mutableStateOf(3_000.dp)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.requiredWidth(width)) { TextEditorScreen(file = file, onExit = {}) }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        width = 100.dp
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()
        }
        width = 3_000.dp
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun nextReturnsToTheOnlyMatchInReadingMode() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "single-match.txt").apply { writeText(tallDocument) }
        compose.setContent { MaterialTheme { TextEditorScreen(file = file, onExit = {}) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("line 5")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(context.getString(R.string.fm_edit_find)).performClick()
        compose.onNode(hasSetTextAction() and hasText(context.getString(R.string.fm_edit_find))).performTextInput("line 19999")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("line 19998")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("line 19998")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription(context.getString(R.string.fm_edit_find_next)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("line 19998")).fetchSemanticsNodes().isNotEmpty() }
    }
}
