package com.droiddeck.launcher.frontend

import android.content.Context
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.stores.StoreAchievements.Achievement
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the Steam client last wrote down about a game, readable without a session or a network. */
object SteamActivity {
    enum class Cloud { SYNCED, PENDING, CONFLICT }

    /** The client keeps only some achievements on disk, so [total] can be more than [list] holds. */
    class Achievements(val unlocked: Int, val total: Int, val list: List<Achievement>)

    class Record(val minutes: Int = 0, val cloud: Cloud? = null, val achievements: Achievements? = null, val updateWaiting: Boolean = false)

    fun read(context: Context, appId: Int, manifest: File?): Record {
        val config = AddedGames.accountConfig(SessionPrefs.activeSteamRoot(context)) ?: return Record(updateWaiting = updateWaiting(manifest))
        val app = runCatching { SteamLaunchOptions.appRecord(File(config, "localconfig.vdf").readText(), appId) }.getOrDefault(emptyMap())
        return Record(
            minutes = app["playtime"]?.toIntOrNull() ?: 0,
            cloud = cloud(app["cloud/last_sync_state"]),
            achievements = runCatching { achievements(File(config, "librarycache/${Integer.toUnsignedString(appId)}.json").readText()) }.getOrNull(),
            updateWaiting = updateWaiting(manifest),
        )
    }

    internal fun cloud(state: String?): Cloud? = when (state?.lowercase()) {
        "synchronized" -> Cloud.SYNCED
        "changeslocally", "changesincloud", "pending" -> Cloud.PENDING
        "conflict", "conflictingchanges" -> Cloud.CONFLICT
        else -> null
    }

    private val STATE = Regex("^\\s*\"StateFlags\"\\s*\"(\\d+)\"", RegexOption.MULTILINE)
    private const val INSTALLED = 4
    private const val UPDATE_REQUIRED = 2

    internal fun updateWaiting(manifest: File?): Boolean {
        val flags = manifest?.let { runCatching { it.readText() }.getOrNull() }?.let { STATE.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: return false
        return flags and INSTALLED != 0 && flags and UPDATE_REQUIRED != 0
    }

    internal fun achievements(json: String): Achievements? {
        val sections = JSONArray(json)
        val data = (0 until sections.length()).mapNotNull { sections.optJSONArray(it) }.firstOrNull { it.optString(0) == "achievements" }
            ?.optJSONObject(1)?.optJSONObject("data") ?: return null
        val total = data.optInt("nTotal")
        if (total <= 0) return null
        val list = listOf("vecHighlight", "vecAchievedHidden", "vecUnachieved").flatMap { key ->
            val items = data.optJSONArray(key) ?: JSONArray()
            (0 until items.length()).mapNotNull { items.optJSONObject(it)?.let(::achievement) }
        }.distinctBy { it.id }
        return Achievements(data.optInt("nAchieved").coerceIn(0, total), total, list)
    }

    private fun achievement(o: JSONObject): Achievement? {
        val id = o.optString("strID").ifEmpty { return null }
        val unlocked = o.optBoolean("bAchieved")
        return Achievement(
            id, o.optString("strName").ifEmpty { id }, o.optString("strDescription"), o.optBoolean("bHidden"), unlocked,
            if (unlocked) o.optLong("rtUnlocked") else 0, o.optString("strImage").takeIf { it.startsWith("https://") }, null,
        )
    }
}
