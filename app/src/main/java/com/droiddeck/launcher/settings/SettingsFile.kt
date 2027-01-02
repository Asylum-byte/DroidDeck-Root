package com.droiddeck.launcher.settings

import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.stores.xbox.XboxCloudSettings
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.math.BigDecimal

/** Brings files of earlier format versions up to date. The step under N turns a version N file into version N + 1. */
internal class SettingsMigrations(private val steps: Map<Int, (JSONObject) -> Unit>) {
    fun upgrade(file: JSONObject, from: Int, to: Int) {
        for (version in from until to) steps[version]?.invoke(file)
    }

    companion object {
        val ALL = SettingsMigrations(emptyMap())

        /** For a setting that got a new name or another group. A file that already has the new one keeps it. */
        fun move(file: JSONObject, group: String, key: String, toGroup: String = group, toKey: String = key, change: (Any) -> Any? = { it }) {
            val settings = file.optJSONObject(SettingsFile.SETTINGS) ?: return
            val old = settings.optJSONObject(group)?.remove(key) ?: return
            val target = settings.optJSONObject(toGroup) ?: JSONObject().also { settings.put(toGroup, it) }
            if (!target.has(toKey)) change(old)?.let { target.put(toKey, it) }
        }

        /** For a setting that no longer exists, so that it is not reported as unknown. */
        fun drop(file: JSONObject, group: String, key: String) {
            file.optJSONObject(SettingsFile.SETTINGS)?.optJSONObject(group)?.remove(key)
        }
    }
}

/** What a settings file holds, checked and typed, before anything on the device changes. */
internal class SettingsContent(
    val device: String,
    val app: String,
    val savedAt: Long,
    val install: String,
    val values: Map<SettingsGroupRules, Map<String, Any>>,
    val environment: GameEnvironment.Config,
    val controls: String?,
    val xboxCloud: Map<String, Any>,
    /** Entries this version does not know, or whose value it cannot use. */
    val notUsable: Int,
    val otherDevice: Int,
) {
    val size: Int
        get() = values.values.sumOf { it.size } + environment.shared.size + environment.games.values.sumOf { it.size } +
            xboxCloud.size + if (controls != null) 1 else 0
}

internal sealed interface SettingsRead {
    class Ready(val content: SettingsContent) : SettingsRead
    object NotSettings : SettingsRead

    /** Saved by a later DroidDeck in a layout this one cannot read. */
    object TooNew : SettingsRead
}

/**
 * The settings file: JSON that a person can read and edit. Unknown groups and keys are skipped, so adding or removing
 * a setting needs no new [VERSION]. Raise it together with a migration step when a setting is renamed or moved, and
 * raise [READABLE_FROM] only when the layout itself changes so that earlier versions would misread the file.
 */
internal object SettingsFile {
    const val VERSION = 1
    const val READABLE_FROM = 1
    const val MAX_BYTES = 8 * 1024 * 1024
    const val SETTINGS = "settings"
    private const val FORMAT = "droiddeck-settings"
    private const val MAX_TEXT = 1_000_000

    fun write(
        device: String,
        app: String,
        savedAt: Long,
        install: String,
        stored: (prefs: String) -> Map<String, *>,
        environment: JSONObject? = null,
        controls: JSONObject? = null,
        xboxCloud: JSONObject? = null,
    ): JSONObject {
        val settings = JSONObject()
        for (group in SettingsCatalog.groups) {
            val entries = JSONObject()
            stored(group.prefs).toSortedMap().forEach { (key, value) ->
                val rule = group.rule(key) ?: return@forEach
                encode(rule.type, value)?.let { entries.put(key, it) }
            }
            if (entries.length() > 0) settings.put(group.name, entries)
        }
        return JSONObject()
            .put("format", FORMAT).put("version", VERSION).put("readableFrom", READABLE_FROM)
            .put("device", device).put("app", app).put("savedAt", savedAt).put("install", install)
            .put(SETTINGS, settings)
            .apply {
                environment?.let { put("gameEnvironment", it) }
                controls?.let { put("controls", it) }
                xboxCloud?.let { put("xboxCloud", it) }
            }
    }

    fun read(
        text: String,
        device: String,
        migrations: SettingsMigrations = SettingsMigrations.ALL,
        version: Int = VERSION,
        controlsUsable: (String) -> Boolean = { true },
    ): SettingsRead {
        val file = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return SettingsRead.NotSettings
        } catch (_: StackOverflowError) {
            return SettingsRead.NotSettings
        }
        val saved = file.optInt("version")
        if (file.optString("format") != FORMAT || saved < 1) return SettingsRead.NotSettings
        if (file.optInt("readableFrom", saved) > version) return SettingsRead.TooNew
        migrations.upgrade(file, saved, version)

        val from = file.optString("device")
        var notUsable = 0
        var otherDevice = 0

        fun part(parent: JSONObject?, key: String): JSONObject? = when (val value = parent?.opt(key)) {
            null -> null
            is JSONObject -> value
            else -> null.also { notUsable++ }
        }
        val values = LinkedHashMap<SettingsGroupRules, Map<String, Any>>()
        val settings = part(file, SETTINGS) ?: JSONObject()
        for (name in settings.keys()) {
            val entries = settings.optJSONObject(name)
            val group = SettingsCatalog.group(name)
            if (entries == null || group == null) {
                notUsable += entries?.length() ?: 1
                continue
            }
            val known = LinkedHashMap<String, Any>()
            for (key in entries.keys()) {
                val rule = group.rule(key)
                val value = rule?.let { decode(it.type, entries.get(key)) }
                when {
                    value == null -> notUsable++
                    rule.sameDevice && from != device -> otherDevice++
                    else -> known[key] = value
                }
            }
            if (known.isNotEmpty()) values[group] = known
        }
        fun variables(values: JSONObject?): Map<String, String?> = buildMap {
            values?.keys()?.forEach { name ->
                val value = values.get(name)
                if (GameEnvironment.validName(name) && (value == JSONObject.NULL || value is String && GameEnvironment.validValue(value))) {
                    val current = GameEnvironment.currentName(name)
                    if (current == name || !values.has(current)) put(current, value as? String)
                } else notUsable++
            }
        }
        val environment = part(file, "gameEnvironment")
        val games = part(environment, "games")
        val config = GameEnvironment.Config(variables(part(environment, "shared")), buildMap {
            games?.keys()?.forEach { scope ->
                if (scope.isEmpty() || !GameEnvironment.validScope(scope)) notUsable++
                else variables(part(games, scope)).takeIf { it.isNotEmpty() }?.let { put(scope, it) }
            }
        })
        val controls = part(file, "controls")?.toString()?.takeIf { controlsUsable(it) || run { notUsable++; false } }
        val xboxCloud = part(file, "xboxCloud")?.let { json ->
            json.keys().asSequence().filter { XboxCloudSettings.accepts(it, json.get(it)) || run { notUsable++; false } }.associateWith(json::get)
        }.orEmpty()
        return SettingsRead.Ready(
            SettingsContent(
                from, file.optString("app"), file.optLong("savedAt"), file.optString("install"), values, config, controls, xboxCloud,
                notUsable, otherDevice,
            ),
        )
    }

    /** Earlier versions stored some settings as text, so a stored value may not have the type of its rule. */
    private fun encode(type: SettingType, value: Any?): Any? = when (type) {
        SettingType.FLAG -> value as? Boolean ?: (value as? String)?.toBooleanStrictOrNull()
        SettingType.INT -> value as? Int ?: (value as? String)?.toIntOrNull()
        SettingType.FLOAT -> (value as? Float ?: (value as? String)?.toFloatOrNull())?.takeIf { it.isFinite() }?.let { BigDecimal(it.toString()) }
        SettingType.TEXT -> value as? String
        SettingType.LIST -> (value as? Set<*>)?.let { set -> JSONArray(set.filterIsInstance<String>().sorted()) }
    }

    private fun decode(type: SettingType, value: Any): Any? = when (type) {
        SettingType.FLAG -> value as? Boolean
        SettingType.INT -> (value as? Number)?.toDouble()?.takeIf { it % 1.0 == 0.0 && it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }?.toInt()
        SettingType.FLOAT -> (value as? Number)?.toFloat()?.takeIf { it.isFinite() }
        SettingType.TEXT -> (value as? String)?.takeIf { it.length <= MAX_TEXT }
        SettingType.LIST -> (value as? JSONArray)?.let { array ->
            (0 until array.length()).map { array.get(it) as? String ?: return null }.toSet()
        }
    }
}
