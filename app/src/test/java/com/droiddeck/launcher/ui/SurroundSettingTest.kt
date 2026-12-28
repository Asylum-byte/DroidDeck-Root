package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import com.droiddeck.launcher.R
import com.droiddeck.launcher.session.SessionService
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w800dp-h600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SurroundSettingTest {
    @get:Rule val compose = createRobolectricComposeRule()

    @Test fun surroundIsOfferedOnlyWhereAndroidHasASpatializer() {
        val surround = mutableStateOf<Boolean?>(null)
        val directAudio = mutableStateOf(true)
        val note = RuntimeEnvironment.getApplication().getString(R.string.mode_surround_directaudio)
        val picks = mutableListOf<Boolean>()
        compose.setContent {
            DroidDeckTheme {
                Column {
                    ModeSheetRows(ModeSettings(mode = SessionService.MODE_STEAM, resolution = "auto", hdr = false, hdrReason = null,
                        touchMode = "auto", suspendPolicy = "auto", oscMode = "auto", directAudio = directAudio.value, surroundSound = surround.value, mic = false),
                        ModeSettingsActions(onResolution = {}, onHdr = {}, onTouch = {}, onSuspendPolicy = {}, onOsc = {}, onInputSettings = {},
                            onDirectAudio = {}, onSurroundSound = { picks += it }, onMic = {}, onDismiss = {}),
                        SheetTab.AUDIO)
                }
            }
        }
        compose.onNodeWithTag("setting-da").assertExists()
        compose.onNodeWithTag("setting-surround").assertDoesNotExist()
        compose.onNodeWithText(note, substring = true).assertDoesNotExist()
        compose.runOnIdle { surround.value = true }
        compose.onNodeWithText(note, substring = true).assertExists()
        compose.onNodeWithTag("setting-surround").performClick()
        compose.runOnIdle { assertEquals(listOf(false), picks); directAudio.value = false }
        compose.onNodeWithText(note, substring = true).assertDoesNotExist()
    }
}
