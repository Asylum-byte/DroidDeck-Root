package com.droiddeck.launcher.settings

import android.content.Context
import android.os.Build
import android.util.Log
import com.droiddeck.launcher.BuildConfig
import com.droiddeck.launcher.input.InputLibraries
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.stores.xbox.XboxCloudSettings
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Collects the settings of this device into a file and puts a file's settings in place. */
internal object SettingsTransfer {
    private const val TAG = "SettingsTransfer"

    fun device(): String = "${Build.MANUFACTURER} ${Build.MODEL}"

    fun export(context: Context, install: String = ""): JSONObject {
        SessionPrefs.settleReplacedKeys(context)
        val environment = GameEnvironmentStore.read(context)
        return SettingsFile.write(
            device(), BuildConfig.VERSION_NAME, System.currentTimeMillis(), install,
            stored = { stored(context, it) },
            environment = GameEnvironmentStore.encode(environment).takeIf { environment.shared.isNotEmpty() || environment.games.isNotEmpty() },
            controls = runCatching { JSONObject(InputLibraries.stored(context)) }.onFailure { Log.w(TAG, "Could not export the controls", it) }.getOrNull(),
            xboxCloud = XboxCloudSettings.load(context).takeIf { it != XboxCloudSettings() }?.let { JSONObject(it.toJson()) },
        )
    }

    private fun stored(context: Context, prefs: String): Map<String, *> {
        val values = context.getSharedPreferences(prefs, Context.MODE_PRIVATE).all
        if (prefs != "session" || "shaderPrecache" in values) return values
        return SessionPrefs.steamShaderPrecache(context)?.let { values + ("shaderPrecache" to it) } ?: values
    }

    fun read(context: Context, input: InputStream): SettingsRead {
        val bytes = input.use { stream ->
            val all = ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(chunk)
                if (count < 0) break
                all.write(chunk, 0, count)
                if (all.size() > SettingsFile.MAX_BYTES) return SettingsRead.NotSettings
            }
            all.toByteArray()
        }
        return read(context, bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
    }

    fun read(context: Context, text: String): SettingsRead =
        SettingsFile.read(text, device(), controlsUsable = { InputLibraries.usable(context, it) })

    /**
     * The file's settings replace the stored ones. A setting the file does not have stays as it is, since an older
     * file says nothing about newer settings. The app has to restart afterwards: much of it reads its settings once.
     */
    fun apply(context: Context, content: SettingsContent): Boolean {
        var ok = true
        fun part(name: String, action: () -> Boolean) {
            val done = runCatching(action).onFailure { Log.w(TAG, "Could not import $name", it) }.getOrDefault(false)
            if (!done) {
                Log.w(TAG, "$name was not imported")
                ok = false
            }
        }
        // An earlier name still stored here would win over the imported setting, and so would an old word from Steam.
        SessionPrefs.settleReplacedKeys(context)
        content.values.forEach { (group, entries) ->
            part(group.name) {
                if (group.prefs == "session") {
                    (entries["shaderPrecache"] as? Boolean)?.let { SessionPrefs.setShaderPrecache(context, it) }
                    // Sessions follow the launcher's mode until they have their own, which this setter stores.
                    (entries["dualScreenMode"] as? String)?.let { SessionPrefs.setDualScreenMode(context, it) }
                }
                context.getSharedPreferences(group.prefs, Context.MODE_PRIVATE).edit().apply {
                    entries.forEach { (key, value) ->
                        when (value) {
                            is Boolean -> putBoolean(key, value)
                            is Int -> putInt(key, value)
                            is Float -> putFloat(key, value)
                            is String -> putString(key, value)
                            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                        }
                    }
                }.commit()
            }
        }
        content.controls?.let { part("controls") { InputLibraries.merge(context, it) } }
        if (content.xboxCloud.isNotEmpty()) part("xboxCloud") {
            val merged = JSONObject(XboxCloudSettings.load(context).toJson())
            content.xboxCloud.forEach { (key, value) -> merged.put(key, value) }
            XboxCloudSettings.save(context, XboxCloudSettings.decode(merged.toString()))
        }
        part("gameEnvironment") {
            val now = GameEnvironmentStore.read(context)
            val added = content.environment
            GameEnvironmentStore.save(
                context,
                now.copy(
                    shared = now.shared + added.shared,
                    games = now.games + added.games.mapValues { (scope, entries) -> now.games[scope].orEmpty() + entries },
                ),
            )
            true
        }
        Log.i(TAG, "imported ${content.size} settings from ${content.app} (ok: $ok, other device: ${content.otherDevice}, not usable: ${content.notUsable})")
        return ok
    }
}
