package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.runtime.JackifyApp
import com.droiddeck.launcher.runtime.UserApps
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.store.UserAppsState

internal const val JACKIFY_TAB = "jackify"

@Composable
internal fun JackifyPage(modifier: Modifier) {
    val ctx = LocalContext.current
    val name = JackifyApp.NAME
    LaunchedEffect(Unit) { UserAppsState.refresh(ctx) }
    val app = JackifyApp.find(UserAppsState.items)
    val idle = UserAppsState.working == null
    var opening by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        PageHeader(stringResource(R.string.rail_jackify))
        JackifyNote(stringResource(R.string.jackify_about))
        JackifyNote(stringResource(R.string.jackify_third_party), Modifier.padding(bottom = 12.dp))
        if (app == null) {
            MenuItem(
                stringResource(R.string.content_install_named, name), checked = false, enabled = idle && !SessionState.running,
                detail = stringResource(R.string.jackify_install_detail),
            ) { UserAppsState.add(ctx, JackifyApp.request(), name) }
        } else {
            var checked by remember { mutableStateOf<String?>(null) }
            val checkKey = app.key + "@" + app.version
            LaunchedEffect(checkKey, UserAppsState.checking) {
                if (UserAppsState.checking == null && checked != checkKey) {
                    checked = checkKey
                    UserAppsState.checkUpdate(ctx, app)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                MenuItem(
                    stringResource(R.string.user_apps_open, name), checked = false, enabled = idle && !opening,
                    detail = if (opening) stringResource(R.string.jackify_opening) else app.version, modifier = Modifier.weight(1f),
                ) {
                    opening = true
                    problem = null
                    Thread({
                        val result = JackifyApp.open(ctx, app)
                        android.os.Handler(android.os.Looper.getMainLooper()).post { opening = false; problem = result }
                    }, "jackify-open").start()
                }
                DeleteButton(name, enabled = idle && !SessionState.running) { asking = true }
            }
            val update = (UserAppsState.updates[app.key] as? UserApps.UpdateCheck.Available)?.release
            if (update != null) MenuItem(stringResource(R.string.user_apps_update_to, update.tag), checked = false, enabled = idle && !SessionState.running) {
                UserAppsState.update(ctx, app, update)
            }
            (UserAppsState.updates[app.key] as? UserApps.UpdateCheck.Failed)?.let { failed ->
                MenuItem(stringResource(R.string.user_apps_check_updates), checked = false, enabled = idle && UserAppsState.checking == null, detail = failed.message) {
                    UserAppsState.checkUpdate(ctx, app)
                }
            }
            if (asking) ConfirmDialog(
                title = stringResource(R.string.flathub_remove_title, name),
                text = stringResource(R.string.jackify_remove_note),
                confirm = stringResource(R.string.user_apps_remove),
                onConfirm = { asking = false; UserAppsState.remove(ctx, app) },
                onDismiss = { asking = false },
            )
        }
        problem?.let { JackifyNote(it, Modifier.padding(top = 8.dp), error = true) }
        // Install runs under NAME; update and remove run under the app's own name, which Edit can change.
        val labels = listOfNotNull(name, app?.name)
        if (UserAppsState.working in labels || labels.any { UserAppsState.lastError?.startsWith("$it: ") == true }) UserAppsProgress()
        JackifyNote(stringResource(R.string.jackify_steam_note), Modifier.padding(top = 16.dp))
    }
}

@Composable
private fun JackifyNote(text: String, modifier: Modifier = Modifier, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = if (error) colors.error else colors.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp))
}
