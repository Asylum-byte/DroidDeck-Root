package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.runtime.ProotFastPath
import java.io.File
import java.io.IOException

internal object SteamDeckIdentity {
    fun sessionBinds(
        context: Context,
        shared: List<String>,
        mode: String,
        arch: String?,
        restoring: Boolean,
        fastPath: Boolean,
    ): List<String> {
        if (mode != SessionService.MODE_STEAM || restoring || !SessionPrefs.steamDeckIdentity(context)) return shared
        val room = if (fastPath) ProotFastPath.MAX_BINDS - shared.size else Int.MAX_VALUE
        val dir = File(context.noBackupFilesDir, "steam-deck-identity")
        return try {
            shared + SteamDeckIdentityFiles.binds(dir, arch, room)
        } catch (e: IOException) {
            Log.w("SteamDeckIdentity", "Could not prepare Steam Deck identity", e)
            shared
        } catch (e: SecurityException) {
            Log.w("SteamDeckIdentity", "Could not access Steam Deck identity", e)
            shared
        }
    }
}
