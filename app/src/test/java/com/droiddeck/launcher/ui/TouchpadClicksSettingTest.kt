package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import com.droiddeck.launcher.gpu.FrameGen
import com.droiddeck.launcher.gpu.Lossless
import com.droiddeck.launcher.input.SecondScreenMode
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
@Config(sdk = [28], qualifiers = "w800dp-h600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TouchpadClicksSettingTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test fun drawerShowsTouchpadClicksOnlyWhenTouchpadIsActiveAndForwardsToggle() {
        val touchActive = mutableStateOf(SessionPrefs.TOUCH_PAD)
        val clicks = mutableStateOf(true)
        val calls = mutableListOf<Boolean>()
        compose.setContent {
            DroidDeckTheme {
                SessionDrawer(true, SessionDrawerPage.CONTROLLER, false, {},
                    actions(touchActive = touchActive.value, touchpadClicks = clicks.value) {
                        calls += it
                        clicks.value = it
                    })
            }
        }
        compose.openSection("controller-touch")
        compose.onNodeWithTag("setting-touchpad-clicks").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(false), calls) }

        for (mode in listOf(SessionPrefs.TOUCH_DIRECT, SessionPrefs.TOUCH_GESTURES, SessionPrefs.TOUCH_OFF)) {
            compose.runOnIdle { touchActive.value = mode }
            compose.onNodeWithTag("setting-touchpad-clicks").assertDoesNotExist()
        }

        compose.runOnIdle { touchActive.value = SessionPrefs.TOUCH_PAD }
        compose.onNodeWithTag("setting-touchpad-clicks").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(false, true), calls) }
    }

    @Test fun modeSheetShowsTouchpadClicksForAutoAndTouchpadModesAndForwardsToggle() {
        val mode = mutableStateOf(SessionService.MODE_STEAM)
        val touchMode = mutableStateOf(SessionPrefs.TOUCH_AUTO)
        val clicks = mutableStateOf(true)
        val calls = mutableListOf<Boolean>()
        compose.setContent {
            DroidDeckTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ModeSheetRows(
                        ModeSettings(
                            mode = mode.value, resolution = "auto", hdr = false, hdrReason = null,
                            touchMode = touchMode.value, touchpadClicks = clicks.value,
                            suspendPolicy = "auto", oscMode = "auto", directAudio = null, mic = null,
                        ),
                        ModeSettingsActions(
                            onResolution = {}, onHdr = {}, onTouch = {},
                            onTouchpadClicks = { calls += it; clicks.value = it },
                            onSuspendPolicy = {}, onOsc = {}, onInputSettings = {},
                            onDirectAudio = {}, onMic = {}, onDismiss = {},
                        ),
                        SheetTab.CONTROLS,
                    )
                }
            }
        }
        compose.onNodeWithTag("setting-touchpad-clicks").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(false), calls) }

        compose.runOnIdle { touchMode.value = SessionPrefs.TOUCH_PAD; mode.value = SessionService.MODE_DESKTOP }
        compose.onNodeWithTag("setting-touchpad-clicks").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(false, true), calls) }

        for (hidden in listOf(SessionPrefs.TOUCH_DIRECT, SessionPrefs.TOUCH_GESTURES, SessionPrefs.TOUCH_OFF)) {
            compose.runOnIdle { touchMode.value = hidden }
            compose.onNodeWithTag("setting-touchpad-clicks").assertDoesNotExist()
        }
    }

    private fun actions(
        touchActive: String,
        touchpadClicks: Boolean,
        onTouchpadClicks: (Boolean) -> Unit,
    ) = DrawerActions(
        steam = true, desktop = false, isHomeApp = false, androidApps = emptyList(), hudOn = false,
        frameGen = FrameGen.Mode.OFF, lossless = Lossless.State.NONE, oscMode = "never",
        suspendPolicy = "auto", backActionsInverted = false,
        touchMode = SessionPrefs.TOUCH_PAD, touchAuto = "direct",
        touchActive = touchActive,
        touchControls = TouchControlsMenu(touchpadClicks = touchpadClicks, onTouchpadClicks = onTouchpadClicks),
        fexPreset = "default", secondScreenMode = SecondScreenMode.NONE,
        secondScreenDisplays = emptyList(), selectedSecondScreenDisplay = 1,
        onHud = {}, onFrameGenPick = {}, onKeyboard = {}, onHardwareKeyboard = {},
        onSteamMenu = null, onQam = null, onOsc = {}, onSuspendPolicy = {}, onBackActionsInverted = {},
        onTouch = {}, onFexPreset = {}, onSecondScreenMode = {}, onSecondScreenDisplay = {},
        onLaunchAndroidApp = { _, _ -> }, onBackground = {}, onShareLogs = {}, onStop = {}, onClose = {},
    )
}
