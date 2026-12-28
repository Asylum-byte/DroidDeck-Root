package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.droiddeck.launcher.R
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionService
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1200dp-h752dp-land", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartupSessionPickerTest : NavTabsFixture() {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test
    fun startupPickerListsAndSelectsLibrary() {
        var current by mutableStateOf(SessionPrefs.STARTUP_OFF)
        val picks = mutableListOf<String>()
        compose.setContent {
            DroidDeckTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModeSheetRows(
                        ModeSettings(
                            mode = SessionService.MODE_STEAM,
                            resolution = "auto",
                            hdr = false,
                            hdrReason = null,
                            touchMode = "auto",
                            suspendPolicy = "auto",
                            oscMode = "auto",
                            directAudio = null,
                            mic = null,
                            startupSession = current,
                        ),
                        ModeSettingsActions(
                            onResolution = {},
                            onHdr = {},
                            onTouch = {},
                            onSuspendPolicy = {},
                            onOsc = {},
                            onInputSettings = {},
                            onDirectAudio = {},
                            onMic = {},
                            onStartupSession = {
                                picks += it
                                current = it
                            },
                            onDismiss = {},
                        ),
                        SheetTab.SESSION,
                    )
                }
            }
        }

        val chip = compose.onNodeWithTag("setting-startup-session")
        chip.performScrollTo().performClick()

        compose.onAllNodesWithText(ctx.getString(R.string.common_never)).assertCountEquals(2)
        compose.onNodeWithText(ctx.getString(R.string.rail_steam)).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.rail_desktop)).assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.rail_games)).assertIsDisplayed().performClick()

        compose.runOnIdle {
            assertEquals(listOf(SessionPrefs.STARTUP_LIBRARY), picks)
            assertEquals(SessionPrefs.STARTUP_LIBRARY, current)
        }
        compose.onNode(hasTestTag("setting-startup-session") and hasText(ctx.getString(R.string.rail_games))).assertExists()
    }

    @Test
    fun libraryStartupOpensLibraryPageEvenWhenShelved() {
        place("games", TabPlace.MORE)
        val game = Library.SteamGame(620, "Portal 2", art = null, library = "")
        var s by mutableStateOf(libraryState(listOf(game), navigate = "games"))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DroidDeckTheme { FrontEndScreen(s, actions { s = libraryState(listOf(game)) }, page = null) }
        }
        compose.onNode(hasTestTag("rail-more") and isSelected()).assertExists()
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNode(hasText("Portal 2")).assertExists()
        compose.onNode(hasText(ctx.getString(R.string.content_page_gone))).assertDoesNotExist()
    }

    @Test
    fun libraryStartupOpensLibraryPageEvenWhenHidden() {
        place("games", TabPlace.HIDDEN)
        val game = Library.SteamGame(620, "Portal 2", art = null, library = "")
        var s by mutableStateOf(libraryState(listOf(game), navigate = "games"))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DroidDeckTheme { FrontEndScreen(s, actions { s = libraryState(listOf(game)) }, page = null) }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNode(hasText("Portal 2")).assertExists()
        compose.onNode(hasText(ctx.getString(R.string.content_page_gone))).assertDoesNotExist()
    }

    private fun libraryState(games: List<Library.SteamGame>, navigate: String? = null) = FrontEndState(
        installed = "r9", ready = true, available = null, busy = false, stage = "", percent = -1,
        desktopInstalled = true, offlineAccount = null, frameGenLabel = "", romsDir = null, logsEnabled = false,
        steamGames = games, emulators = emptyList(), running = null, navigate = navigate,
    )

    private fun actions(onNavigated: () -> Unit = {}) = FrontEndActions(
        onNavigated = onNavigated,
        onPlay = {}, onPlayDesktopUi = {}, onSteamGame = {}, onDesktop = {}, onEmulator = {}, onRom = {}, onResume = {},
        onSteamSettings = {}, onDesktopSettings = {}, onInstallPackage = {}, onRemovePackage = {},
        onRuntime = {}, onFrameGenPick = {}, onProtons = {}, onComponents = {},
        onPerformance = {}, onRoms = {}, onFiles = {}, onLogs = {},
        onSetPhantomProcessLimit = { _, _ -> }, onRemoveDesktop = {},
    )
}
