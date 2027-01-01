package com.droiddeck.launcher.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.util.Log
import com.droiddeck.launcher.files.AllFilesAccess
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Keeps `DroidDeck/settings.json` in shared storage up to date, where it outlives the app. Another installation's file
 * is never written over before the player has said whether to restore it, and even then it is kept as
 * `settings.previous.json`. Other apps can write there, so nothing is read back without asking.
 */
internal object SettingsCopy {
    private const val TAG = "SettingsCopy"
    private const val PREFS = "settings-copy"
    private const val ENABLED = "enabled"
    private const val INSTALL = "install"
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "settings-copy") }

    fun file(): File = File(Environment.getExternalStorageDirectory(), "DroidDeck/settings.json")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(ENABLED, on).apply()
    }

    fun allowed(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) !AllFilesAccess.missing()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    @Synchronized
    private fun install(context: Context): String = prefs(context).getString(INSTALL, null)
        ?: UUID.randomUUID().toString().also { check(prefs(context).edit().putString(INSTALL, it).commit()) }

    /** Calls [offer] on the worker thread when the file there comes from another installation. */
    fun refreshAsync(context: Context, offer: (SettingsContent) -> Unit = {}) {
        val app = context.applicationContext
        worker.execute {
            runCatching { if (enabled(app) && allowed(app)) refresh(app, file())?.let(offer) }
                .onFailure { Log.w(TAG, "Could not keep the settings copy", it) }
        }
    }

    /** Another installation's settings while they wait for an answer, else null after bringing [file] up to date. */
    @Synchronized
    fun refresh(context: Context, file: File): SettingsContent? {
        val install = install(context)
        val now = SettingsTransfer.export(context, install)
        if (file.exists()) {
            val text = if (file.length() <= SettingsFile.MAX_BYTES) file.readText() else ""
            val found = SettingsFile.read(text, SettingsTransfer.device())
            if (found is SettingsRead.Ready) {
                if (found.content.install != install) return found.content
                if (sameSettings(JSONObject(text), now)) return null
            } else setAside(file)
        }
        write(file, now)
        return null
    }

    /** The player restored or declined the file found there: this installation takes its place. */
    @Synchronized
    fun settle(context: Context, file: File) {
        if (file.exists()) setAside(file)
        write(file, SettingsTransfer.export(context, install(context)))
    }

    private fun sameSettings(a: JSONObject, b: JSONObject): Boolean {
        fun settings(json: JSONObject) = JSONObject(json.toString()).apply { remove("savedAt") }.toString()
        return settings(a) == settings(b)
    }

    private fun setAside(file: File) {
        move(file, File(file.parentFile, "settings.previous.json"))
    }

    private fun write(file: File, settings: JSONObject) {
        val folder = requireNotNull(file.parentFile)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Could not create $folder")
        val pending = File(folder, "${file.name}.new")
        try {
            pending.writeText(settings.toString(2) + "\n")
            move(pending, file)
        } finally {
            pending.delete()
        }
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
