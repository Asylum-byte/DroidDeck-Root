package com.droiddeck.launcher.ui

import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.ui.platform.LocalView
import com.droiddeck.launcher.mods.OwnSite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModsOwnSitesTest {
    @get:Rule val compose = createRobolectricComposeRule()

    private fun fields(view: View): List<EditText> = when (view) {
        is EditText -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { fields(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun nextInTheNameMovesToTheAddress() {
        var root: View? = null
        compose.setContent {
            root = LocalView.current
            DroidDeckTheme { EditOwnSite(OwnSite("sample", "Sample", "https://example.com/")) {} }
        }
        compose.waitForIdle()
        val (name, address) = fields(root!!).also { assertEquals(2, it.size) }
        compose.runOnUiThread {
            assertTrue(name.requestFocus())
            name.onEditorAction(EditorInfo.IME_ACTION_NEXT)
        }
        compose.waitForIdle()
        assertTrue(address.isFocused)
    }
}
