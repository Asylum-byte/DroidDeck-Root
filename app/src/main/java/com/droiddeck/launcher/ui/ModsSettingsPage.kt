package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.mods.ModDownloads
import com.droiddeck.launcher.mods.ModsSettings

/** The Mods tab's key for its settings. */
internal const val MODS_SETTINGS = "mods-settings"

/** Where downloads go, whether NSFW mods show, and what was installed from the mod sites. */
@Composable
internal fun ModsSettingsSection(modifier: Modifier) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    val nsfw = ModsSettings.nsfw
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("mods-settings-page")) {
        PageHeader(stringResource(R.string.mods_settings_title))
        SettingsGroup(stringResource(R.string.mods_settings_downloads)) {
            SettingsRow(stringResource(R.string.mods_settings_folder), ModDownloads.shownRoot().path) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ModsSettings.folder.value != null) SecondaryButton(stringResource(R.string.mods_settings_folder_default), compact = true,
                        modifier = Modifier.testTag("mods-folder-default")) { ModsSettings.setFolder(context, null) }
                    SecondaryButton(stringResource(R.string.mods_settings_folder_change), compact = true, modifier = Modifier.testTag("mods-folder")) { picking = true }
                }
            }
        }
        SettingsGroup(stringResource(R.string.mods_settings_content)) {
            val label = stringResource(R.string.mods_settings_nsfw)
            SettingsRow(label, stringResource(R.string.mods_settings_nsfw_hint)) {
                ToggleSwitch(nsfw, label = label, modifier = Modifier.testTag("mods-nsfw")) { ModsSettings.setNsfw(context, it) }
            }
        }
        InstalledFromSites()
    }
    if (picking) SyncFolderPicker(stringResource(R.string.mods_settings_folder_pick), "Mods", sharedStorage = true, onDismiss = { picking = false }) { dir ->
        picking = false
        ModsSettings.setFolder(context, dir)
    }
}
