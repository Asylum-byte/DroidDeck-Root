package com.droiddeck.launcher.settings

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.R
import com.droiddeck.launcher.files.AllFilesAccess
import com.droiddeck.launcher.files.InAppFilePicker
import com.droiddeck.launcher.stores.StoresState
import com.droiddeck.launcher.stores.download.StoreDownloadService

/** Exporting, importing and restoring settings from the launcher. Its pickers register with the activity, so create it with it. */
internal class SettingsFileMenu(private val activity: ComponentActivity, private val busy: () -> Boolean) {
    /** A file the player picked, waiting for a yes. */
    var picked by mutableStateOf<SettingsContent?>(null)
        private set

    /** A copy in shared storage from an earlier installation, or edited by hand. */
    var found by mutableStateOf<SettingsContent?>(null)
        private set
    private var later by mutableStateOf(false)
    private var pickedCopy = false

    /** Counts the answers, so that a check that began before one does not ask again. */
    private var answers = 0
    private var answering by mutableStateOf(false)

    var copying by mutableStateOf(false)
        private set

    private val exportPicker = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) background {
            val saved = runCatching {
                val text = SettingsTransfer.export(activity).toString(2)
                checkNotNull(activity.contentResolver.openOutputStream(uri, "wt")).use { it.write(text.toByteArray()) }
            }.onFailure { android.util.Log.w(TAG, "Could not export the settings", it) }.isSuccess
            toast(if (saved) R.string.settings_export_done else R.string.settings_export_failed)
        }
    }

    private val importPicker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = if (result.resultCode == Activity.RESULT_OK) InAppFilePicker.pickedFile(result.data) else null
        if (file != null) background {
            when (val read = runCatching { SettingsTransfer.read(activity, file.inputStream()) }.getOrDefault(SettingsRead.NotSettings)) {
                is SettingsRead.Ready -> {
                    val copy = runCatching { file.canonicalFile == SettingsCopy.file().canonicalFile }.getOrDefault(false)
                    activity.runOnUiThread { pickedCopy = copy; picked = read.content }
                }
                SettingsRead.NotSettings -> toast(R.string.settings_import_invalid)
                SettingsRead.TooNew -> toast(R.string.settings_import_too_new)
            }
        }
    }

    private val storagePermission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    fun export() {
        try {
            exportPicker.launch("DroidDeck-settings.json")
        } catch (_: ActivityNotFoundException) {
            toast(R.string.settings_export_failed)
        }
    }

    fun pickImport() {
        if (blocked()) return toast(R.string.settings_import_blocked)
        importPicker.launch(
            InAppFilePicker.buildIntent(
                activity, listOf("json"), activity.getString(R.string.settings_import),
                SettingsCopy.file().parentFile?.takeIf { it.isDirectory }?.path,
            ),
        )
    }

    /** Whether the earlier installation's settings can be offered now; using them restarts the app. */
    fun offering(): Boolean = found != null && picked == null && !later && !blocked()

    fun use(content: SettingsContent) {
        if (blocked()) return toast(R.string.settings_import_blocked)
        val copy = content === found || content === picked && pickedCopy
        picked = null
        answer(copy) {
            if (!SettingsTransfer.apply(activity.applicationContext, content)) toast(R.string.settings_import_partial)
            restartDue = true
        }
    }

    /** Runs [action] and, when the [copy] in shared storage was what the player decided about, puts a new one there. */
    private fun answer(copy: Boolean, action: () -> Unit = {}) {
        if (copy) found = null
        answers++
        answering = true
        background {
            val done = runCatching(action).onFailure { android.util.Log.w(TAG, "Could not import the settings", it) }.isSuccess
            if (done && copy) runCatching { SettingsCopy.settle(activity.applicationContext, SettingsCopy.file()) }
                .onFailure { android.util.Log.w(TAG, "Could not replace the settings copy", it) }
            activity.runOnUiThread {
                answers++
                answering = false
                restartWhenDue()
            }
        }
    }

    fun dismissPicked() {
        picked = null
    }

    fun decline() = answer(copy = true)

    fun askLater() {
        later = true
    }

    fun keepCopy(on: Boolean) {
        SettingsCopy.setEnabled(activity, on)
        if (on && !SettingsCopy.allowed(activity)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) AllFilesAccess.open(activity)
            else storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        refresh()
    }

    fun refresh() {
        restartWhenDue()
        copying = SettingsCopy.enabled(activity) && SettingsCopy.allowed(activity)
        val asked = answers
        SettingsCopy.refreshAsync(activity) { content -> activity.runOnUiThread { if (asked == answers && !answering) found = content } }
    }

    private fun blocked() = busy() || answering || StoresState.latestDownloads.any { it.isActive }

    /** A session or download that began during the import goes first; the launcher asks again when it returns. */
    private fun restartWhenDue() {
        if (restartDue && !blocked()) restart()
    }

    private fun restart() {
        val launch = activity.packageManager.getLaunchIntentForPackage(activity.packageName) ?: return
        activity.startActivity(
            Intent.makeRestartActivityTask(launch.component).putExtra(StoreDownloadService.EXTRA_NAV, "setup:launcher"),
        )
        Runtime.getRuntime().exit(0)
    }

    private fun toast(text: Int) = activity.runOnUiThread { Toast.makeText(activity, text, Toast.LENGTH_LONG).show() }

    private fun background(action: () -> Unit) {
        Thread(action, "settings-file").start()
    }

    private companion object {
        const val TAG = "SettingsFileMenu"

        /** Imported settings that this process has not started with yet. */
        @Volatile var restartDue = false
    }
}
