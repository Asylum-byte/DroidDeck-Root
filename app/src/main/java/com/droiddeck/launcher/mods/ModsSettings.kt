package com.droiddeck.launcher.mods

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import com.droiddeck.launcher.nexus.NexusPrefs
import java.io.File

/**
 * The Mods tab's settings. Adult content is DroidDeck's one switch for it, the Nexus Mods section's Show adult mods, so
 * the two never disagree. It is off until the user turns it on.
 */
object ModsSettings {
    private const val FOLDER = "download_folder"
    private var loaded = false

    /** The folder the user picked for downloads, or null for Download/[ModDownloads.DEFAULT]. */
    val folder = mutableStateOf<String?>(null)

    val nsfw: Boolean get() = NexusPrefs.showAdult.value

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("mods", Context.MODE_PRIVATE)

    fun load(context: Context) {
        NexusPrefs.load(context)
        if (loaded) return
        loaded = true
        folder.value = prefs(context).getString(FOLDER, null)?.ifBlank { null }
    }

    fun setNsfw(context: Context, on: Boolean) = NexusPrefs.setShowAdult(context, on)

    /** Saves downloads to [dir], or back to the default with null. */
    fun setFolder(context: Context, dir: File?) {
        folder.value = dir?.path
        prefs(context).edit().apply { if (dir == null) remove(FOLDER) else putString(FOLDER, dir.path) }.apply()
    }
}
