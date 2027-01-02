package com.droiddeck.launcher.ui

import androidx.compose.foundation.shape.CircleShape
import com.droiddeck.launcher.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import com.droiddeck.launcher.ui.GlideAlertDialog as AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.HomeApp
import com.droiddeck.launcher.input.SecondScreenDisplay

@Composable
fun ChooseAppDisplayDialog(
    app: HomeApp.LaunchableApp,
    secondaryDisplay: SecondScreenDisplay?,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.main_launch_named, app.label)) },
        text = {
            Text(
                secondaryDisplay?.let { stringResource(R.string.main_choose_screen, it.label) }
                    ?: stringResource(R.string.main_secondary_gone),
            )
        },
        confirmButton = { TextButton(onClick = onPrimary, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.main_primary)) } },
        dismissButton = {
            TextButton(onClick = onSecondary, enabled = secondaryDisplay != null, modifier = Modifier.focusGlide(CircleShape)) {
                Text(stringResource(R.string.main_secondary))
            }
        },
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }, modifier = Modifier.focusGlide(CircleShape)) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
fun RuntimeActionsDialog(onRepair: () -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.runtime_actions_title)) },
        text = { Text(stringResource(R.string.runtime_actions_text)) },
        confirmButton = { TextButton(onClick = onRepair, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.runtime_repair)) } },
        dismissButton = {
            Row {
                TextButton(onClick = onRemove, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.store_remove)) }
                TextButton(onClick = onDismiss, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.common_cancel)) }
            }
        },
    )
}

@Composable
internal fun SettingsFileGroup(host: MenuHost, copying: Boolean, onExport: () -> Unit, onImport: () -> Unit, onCopy: (Boolean) -> Unit) {
    SettingsGroup(stringResource(R.string.setup_group_settings_file)) {
        ActionRow(stringResource(R.string.settings_export), stringResource(R.string.settings_export_hint),
            stringResource(R.string.screen_key_layout_export), onExport, sideBySide = true)
        ActionRow(stringResource(R.string.settings_import), stringResource(R.string.settings_import_hint),
            stringResource(R.string.companion_import_action), onImport, sideBySide = true)
        ToggleRow(host, "settings-copy", stringResource(R.string.settings_copy),
            stringResource(R.string.settings_copy_hint, "DroidDeck/settings.json"), copying, sideBySide = true, onChange = onCopy)
    }
}

@Composable
internal fun SettingsFileDialogs(menu: com.droiddeck.launcher.settings.SettingsFileMenu) {
    val picked = menu.picked
    val found = menu.found
    if (picked != null) SettingsFileDialog(
        picked, stringResource(R.string.settings_import_title), stringResource(R.string.companion_import_action), stringResource(R.string.common_cancel),
        onUse = { menu.use(picked) }, onDecline = menu::dismissPicked, onDismiss = menu::dismissPicked,
    ) else if (found != null && menu.offering()) SettingsFileDialog(
        found, stringResource(R.string.settings_restore_title), stringResource(R.string.common_restore), stringResource(R.string.fm_conflict_skip),
        onUse = { menu.use(found) }, onDecline = menu::decline, onDismiss = menu::askLater,
    )
}

@Composable
internal fun SettingsFileDialog(
    content: com.droiddeck.launcher.settings.SettingsContent, title: String, use: String, decline: String,
    onUse: () -> Unit, onDecline: () -> Unit, onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_import_body, content.device, content.app,
                    android.text.format.DateFormat.getDateFormat(context).format(java.util.Date(content.savedAt))))
                val skipped = content.notUsable + content.otherDevice
                Text(stringResource(R.string.settings_import_count, content.size + skipped))
                if (skipped > 0) Text(stringResource(R.string.settings_import_skipped, skipped))
            }
        },
        confirmButton = { TextButton(onClick = onUse, modifier = Modifier.focusGlide(CircleShape)) { Text(use) } },
        dismissButton = { TextButton(onClick = onDecline, modifier = Modifier.focusGlide(CircleShape)) { Text(decline) } },
    )
}

@Composable
fun ResetSettingsDialog(onConfirm: (gameProfiles: Boolean) -> Unit, onDismiss: () -> Unit) {
    var gameProfiles by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.setup_reset_settings_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.setup_reset_settings_body))
                Row(
                    Modifier.fillMaxWidth().focusGlide().toggleable(gameProfiles, role = Role.Checkbox) { gameProfiles = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = gameProfiles, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.setup_reset_settings_profiles), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm(gameProfiles) }, modifier = Modifier.focusGlide(CircleShape)) {
                Text(stringResource(R.string.setup_reset_settings_button), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.common_cancel)) } },
    )
}
