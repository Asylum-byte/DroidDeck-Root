package com.droiddeck.launcher.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.droiddeck.launcher.input.ControllerPrefs
import com.droiddeck.launcher.session.SessionPrefs

class ControllerActions(val onMapping: () -> Unit)

@Composable
internal fun rememberControllerSettings(): ControllerPrefs.Settings {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(ControllerPrefs.read(context)) }
    DisposableEffect(context) {
        val prefs = ControllerPrefs.prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> settings = ControllerPrefs.read(context) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return settings
}

@Composable
internal fun rememberDrawerCornerTap(): Boolean =
    rememberSessionSwitch(SessionPrefs.DRAWER_CORNER_TAP, SessionPrefs::drawerCornerTap)

@Composable
internal fun rememberSteamMenuSwipes(): Boolean =
    rememberSessionSwitch(SessionPrefs.STEAM_MENU_SWIPES, SessionPrefs::steamMenuSwipes)

@Composable
private fun rememberSessionSwitch(name: String, read: (Context) -> Boolean): Boolean {
    val context = LocalContext.current
    val prefs = remember(context) { SessionPrefs.sessionPrefs(context) }
    var enabled by remember(prefs, name) { mutableStateOf(read(context)) }
    DisposableEffect(prefs, name) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == name) enabled = read(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        enabled = read(context)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}
