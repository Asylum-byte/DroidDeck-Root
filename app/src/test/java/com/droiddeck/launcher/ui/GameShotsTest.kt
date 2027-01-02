package com.droiddeck.launcher.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.stores.GameInfo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w833dp-h468dp-land", application = android.app.Application::class)
class GameShotsTest {
    @get:Rule val compose = createRobolectricComposeRule()

    private val shots = (0 until 3).map { i ->
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "shot-$i.png")
        val bitmap = android.graphics.Bitmap.createBitmap(320, 180, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF336699.toInt() + i) }
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        file.toURI().toString().let { GameInfo.Shot(it, it) }
    }

    @Test fun aPictureOpensAndTheControllerTurnsAndClosesIt() {
        compose.setContent { DroidDeckTheme { GameShots(shots, 150.dp) } }
        val name = RuntimeEnvironment.getApplication().getString(R.string.store_screenshots)
        compose.onNode(hasContentDescription("$name 2")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 / 3").assertIsDisplayed()

        press(Key.DirectionRight)
        compose.onNodeWithText("3 / 3").assertIsDisplayed()
        press(Key.ButtonL1)
        compose.onNodeWithText("2 / 3").assertIsDisplayed()
        press(Key.ButtonR1)
        compose.onNodeWithText("3 / 3").assertIsDisplayed()

        press(Key.ButtonB)
        compose.onNodeWithText("3 / 3").assertDoesNotExist()
        compose.onNode(hasContentDescription("$name 2")).assertIsDisplayed()
    }

    private fun press(key: Key) {
        compose.onNodeWithTag("shot-viewer").performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }
}
