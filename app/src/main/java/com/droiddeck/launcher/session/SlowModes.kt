package com.droiddeck.launcher.session

import android.app.GameManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.R

/** Android's own settings that can hold a session's speed down. */
internal enum class SlowMode(@StringRes val notice: Int) {
    BATTERY_SAVER(R.string.slow_toast_saver),
    GAME_MODE(R.string.slow_toast_game_mode),
    BOTH(R.string.slow_toast_both),
}

internal object SlowModes {
    var current by mutableStateOf<SlowMode?>(null)
    var saverSettingsOpen by mutableStateOf(false)
    private var told = false

    fun of(batterySaver: Boolean, batteryGameMode: Boolean): SlowMode? = when {
        batterySaver && batteryGameMode -> SlowMode.BOTH
        batterySaver -> SlowMode.BATTERY_SAVER
        batteryGameMode -> SlowMode.GAME_MODE
        else -> null
    }

    fun shouldTell(mode: SlowMode?): Boolean {
        if (mode == null || told) return false
        told = true
        return true
    }

    @MainThread
    fun newSession(context: Context) {
        told = false
        refresh(context)
    }

    fun saverSettingsIntent() = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)

    @MainThread
    fun refresh(context: Context) {
        val saver = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        val batteryGameMode = Build.VERSION.SDK_INT >= 31 &&
            context.getSystemService(GameManager::class.java)?.gameMode == GameManager.GAME_MODE_BATTERY
        val mode = of(saver, batteryGameMode)
        current = mode
        saverSettingsOpen = saverSettingsIntent().resolveActivity(context.packageManager) != null
        if (mode != null && SessionState.running && shouldTell(mode)) {
            Toast.makeText(context.applicationContext, mode.notice, Toast.LENGTH_LONG).show()
        }
    }
}
