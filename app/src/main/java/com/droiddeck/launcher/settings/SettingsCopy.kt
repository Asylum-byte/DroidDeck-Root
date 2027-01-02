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
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Keeps `DroidDeck/settings.json` in shared storage up to date, where it outlives the app. Another installation's file
 * and one edited by hand are never written over before the player has said whether to use them, and even then they are
 * kept as `settings.previous.json`. Other apps can write there, so nothing is read back without asking.
 */
internal object SettingsCopy {
    private const val TAG = "SettingsCopy"
    private const val PREFS = "settings-copy"
    private const val ENABLED = "enabled"
    private const val INSTALL = "install"
    private const val WRITTEN = "written"
    private const val SETTINGS = "settings"
    private const val STATE = "state"

    /** What the last reading of a copy that waits for an answer, or for a newer app, came to. */
    private class Waiting(val key: String, val content: SettingsContent?)

    private var waiting: Waiting? = null
    private val worker = ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "settings-copy") }
        .apply { allowCoreThreadTimeOut(true) }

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

    /** Calls [offer] on the worker thread when the file there is not this installation's own work. */
    fun refreshAsync(context: Context, offer: (SettingsContent) -> Unit = {}) {
        val app = context.applicationContext
        worker.execute {
            runCatching { if (enabled(app) && allowed(app)) refresh(app, file())?.let(offer) }
                .onFailure { Log.w(TAG, "Could not keep the settings copy", it) }
        }
    }

    /** Settings from another installation or an edit while they wait for an answer, else null after bringing [file] up to date. */
    @Synchronized
    fun refresh(context: Context, file: File): SettingsContent? {
        val install = install(context)
        val now = SettingsTransfer.export(context, install)
        val kept = prefs(context)
        replaced(file).let { if (!file.exists() && it.exists()) move(it, file) }
        // The usual case: neither the settings nor the file changed since it was read, so it need not be read again.
        val stamp = state(file)
        val current = fingerprint(settings(now))
        if (file.exists() && kept.getString(STATE, null) == stamp && kept.getString(SETTINGS, null) == current) return null
        val key = "$file $stamp $current"
        waiting?.let { if (it.key == key) return it.content }
        fun wait(content: SettingsContent?) = content.also { waiting = Waiting(key, it) }
        var seen: String? = null
        if (file.exists()) {
            val text = if (file.length() <= SettingsFile.MAX_BYTES) file.readText() else ""
            seen = text
            when (val found = SettingsTransfer.read(context, text)) {
                is SettingsRead.Ready -> {
                    if (found.content.install != install) return wait(found.content)
                    if (settings(JSONObject(text)) == settings(now)) return null.also { remember(context, stamp, text, now) }
                    val written = kept.getString(WRITTEN, null)
                    if (written != null && written != fingerprint(text)) return wait(found.content)
                }
                SettingsRead.TooNew -> return wait(null)
                SettingsRead.NotSettings -> setAside(file)
            }
        }
        write(context, file, now, seen)
        return null
    }

    /** The player used or declined the file found there: this installation's own takes its place. */
    @Synchronized
    fun settle(context: Context, file: File) {
        waiting = null
        if (file.exists()) setAside(file)
        write(context, file, SettingsTransfer.export(context, install(context)))
    }

    private fun settings(json: JSONObject) =
        JSONObject(json, json.keys().asSequence().filter { it != "savedAt" }.toList().toTypedArray()).toString()

    private fun state(file: File) = "${file.length()} ${file.lastModified()}"

    private fun setAside(file: File) {
        move(file, previous(file))
    }

    private fun previous(file: File) = File(file.parentFile, "settings.previous.json")

    private fun fingerprint(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun replaced(file: File) = File(file.parentFile, "${file.name}.old")

    /** [stamp] is the file's [state] from before [text] was read or put in place, so that a later edit shows. */
    private fun remember(context: Context, stamp: String, text: String, content: JSONObject) {
        prefs(context).edit().putString(WRITTEN, fingerprint(text)).putString(SETTINGS, fingerprint(settings(content))).putString(STATE, stamp).commit()
    }

    /** An edit made since the file was [seen] is kept as the previous file. */
    internal fun write(context: Context, file: File, settings: JSONObject, seen: String? = null) {
        val folder = requireNotNull(file.parentFile)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Could not create $folder")
        val pending = File(folder, "${file.name}.new")
        val replaced = replaced(file)
        try {
            val text = settings.toString(2) + "\n"
            pending.writeText(text)
            val stamp = state(pending)
            if (file.exists()) {
                move(file, replaced)
                if (replaced.readText() != seen) move(replaced, previous(file))
            }
            Files.move(pending.toPath(), file.toPath()) // Fails when another app has just saved a file there.
            remember(context, stamp, text, settings)
        } finally {
            pending.delete()
            if (file.exists()) replaced.delete() else if (replaced.exists()) move(replaced, file)
        }
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
