package com.droiddeck.launcher.ui

import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import com.droiddeck.launcher.R
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.core.GameResolution
import com.droiddeck.launcher.frontend.Library
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w640dp-h360dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FrontEndSetupResolutionTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private val context get() = RuntimeEnvironment.getApplication()

    private fun showMenu(resolution: GameResolution.Choice) {
        val game = Library.SteamGame(620, "Portal 2", art = null, library = "steam")
        val scope = game.appId.toString()
        val host = MenuHost().apply { open = "game-settings-res" }
        val state = GameSettingsState(context, scope).apply {
            val noSteam = GameEnvironment.withGameNoSteam(GameEnvironment.Config(), scope, true)
            config = GameEnvironment.withGameResolution(noSteam, scope, resolution)
        }
        compose.setContent {
            DroidDeckTheme {
                GameSettingsMenus(host, game, state)
            }
        }
    }

    @Test
    fun savedUltrawideSizeOmittedOnSmallPanelSelectsCustomInsteadOfAspectGroup() {
        showMenu(GameResolution.Fixed(1680, 720))
        compose.onNode(isSelectable() and hasText("21:9") and hasText("1260×540")).assertIsNotSelected()
        compose.onNode(isSelectable() and hasText(context.getString(R.string.mode_res_custom_value, 1680, 720)))
            .assertIsSelected()
    }

    @Test
    fun savedUltrawideSizeListedOnSmallPanelSelectsAspectGroupInsteadOfCustom() {
        showMenu(GameResolution.Fixed(1260, 540))
        compose.onNode(isSelectable() and hasText("21:9") and hasText("1260×540")).assertIsSelected()
        compose.onNode(isSelectable() and hasText(context.getString(R.string.mode_res_custom)))
            .assertIsNotSelected()
    }
}
