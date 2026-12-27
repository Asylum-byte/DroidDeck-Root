package com.droiddeck.launcher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.droiddeck.launcher.core.RedmagicPerformance
import com.droiddeck.launcher.core.RedmagicPerformance.AppMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RedmagicAppModeTest {
    @get:Rule val compose = createRobolectricComposeRule()

    private val picked = mutableListOf<Int>()

    private fun show(held: AppMode?, paired: Boolean = true) = compose.setContent {
        MaterialTheme { RedmagicAppModeChoices("Some Game", paired, held, writing = false, onPick = { picked += it }) {} }
    }

    private fun choice(mode: Int) = compose.onNodeWithTag("redmagic-app-mode-$mode")

    @Test fun theModeRedmagicHoldsIsSelectedAndOnlyAnotherOneIsWritten() {
        show(AppMode.Held(RedmagicPerformance.BALANCE.toString(), diablo = false))
        choice(RedmagicPerformance.BALANCE).assertIsSelected().performClick()
        choice(RedmagicPerformance.RISE).assertIsNotSelected().performClick()
        assertEquals(listOf(RedmagicPerformance.RISE), picked)
    }

    @Test fun diabloIsLeftToRedmagic() {
        show(AppMode.Held(RedmagicPerformance.RISE.toString(), diablo = true))
        choice(RedmagicPerformance.RISE).assertDoesNotExist()
        compose.onNodeWithText("Diablo is on for Some Game", substring = true).assertExists()
    }

    @Test fun aGameRedmagicDoesNotListHasNothingToPick() {
        show(AppMode.NotListed)
        choice(RedmagicPerformance.ECO).assertDoesNotExist()
        compose.onNodeWithText("RedMagic has no mode listed for Some Game", substring = true).assertExists()
    }

    @Test fun withoutPairingNothingCanBePicked() {
        show(AppMode.Held(RedmagicPerformance.ECO.toString(), diablo = false), paired = false)
        choice(RedmagicPerformance.ECO).assertDoesNotExist()
    }
}
