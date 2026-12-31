package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.mods.ModDownloads
import com.droiddeck.launcher.mods.ModsSettings
import com.droiddeck.launcher.mods.OwnSites
import com.droiddeck.launcher.mods.SiteProfiles

/** The Mods tab's key for its settings. */
internal const val MODS_SETTINGS = "mods-settings"

/** Where downloads go, whether NSFW mods and sites show, and the sites the user added. */
@Composable
internal fun ModsSettingsSection(modifier: Modifier) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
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
        val separate = remember { SiteProfiles.separate() }
        SettingsGroup(stringResource(R.string.mods_settings_sites)) {
            val shown = OwnSites.shown(nsfw)
            if (shown.isEmpty()) SettingsRow(stringResource(R.string.mods_settings_no_sites), null) {}
            for (site in shown) key(site.id) {
                SettingsRow(site.name, site.home.removePrefix("https://").removeSuffix("/")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(stringResource(R.string.mods_site_edit), compact = true, modifier = Modifier.testTag("mods-edit-open-${site.id}")) {
                            editing = if (editing == site.id) null else site.id
                        }
                        ConfirmButton(stringResource(R.string.mods_site_remove), stringResource(R.string.mods_site_remove_confirm), compact = true) {
                            ModsView.pages.remove(site.id)
                            OwnSites.remove(context, site)
                        }
                    }
                }
                if (editing == site.id) Box(Modifier.padding(horizontal = 16.dp)) {
                    EditOwnSite(site) { edited ->
                        editing = null
                        if (edited != null && !OwnSites.sameHost(edited.home, site.home)) ModsView.pages.remove(site.id)
                    }
                }
            }
            val hidden = OwnSites.list.size - shown.size
            if (hidden > 0) Note(pluralStringResource(R.plurals.mods_settings_sites_hidden, hidden, hidden))
            if (shown.isNotEmpty()) Note(stringResource(if (separate) R.string.mods_site_remove_hint else R.string.mods_site_remove_hint_shared))
        }
        InstalledFromSites()
    }
    if (picking) SyncFolderPicker(stringResource(R.string.mods_settings_folder_pick), "Mods", sharedStorage = true, onDismiss = { picking = false }) { dir ->
        picking = false
        ModsSettings.setFolder(context, dir)
    }
}
