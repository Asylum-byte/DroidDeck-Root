package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.session.SessionService

/** Steam's audio settings on a device whose Android has a spatializer. */
@Composable
internal fun SteamAudioSettings() = PreviewHost {
    Column(Modifier.padding(24.dp)) {
        ModeSheetRows(
            ModeSettings(mode = SessionService.MODE_STEAM, resolution = "auto", hdr = false, hdrReason = null, touchMode = "auto",
                suspendPolicy = "auto", oscMode = "auto", directAudio = true, surroundSound = true, mic = false),
            ModeSettingsActions(onResolution = {}, onHdr = {}, onTouch = {}, onSuspendPolicy = {}, onOsc = {}, onInputSettings = {},
                onDirectAudio = {}, onMic = {}, onDismiss = {}),
            SheetTab.AUDIO,
        )
    }
}

@DroidDeckPreviews @Composable private fun SteamAudioSettingsPreview() = SteamAudioSettings()
