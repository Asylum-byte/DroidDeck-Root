package com.droiddeck.launcher.session

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.stores.Store
import java.util.Locale

/** How long each game ran in DroidDeck. Steam keeps no total for the games it did not sell. */
object PlayTime {
    private const val FILE = "play_time"
    private const val MINUTE_MS = 60_000L
    private const val STEAM_UI_APP = 769L

    /** The 32-bit app id both launch paths share: Steam runs a shortcut by a 64-bit id that carries it in its upper half. */
    internal fun key(id: String?): String? {
        val value = id?.toULongOrNull()?.takeIf { it > 0uL } ?: return null
        val app = if (value > UInt.MAX_VALUE.toULong()) value shr 32 else value
        return app.takeIf { it > 0uL && it != STEAM_UI_APP.toULong() }?.toString()
    }

    internal fun playing(mode: String, suspended: Boolean, firstFrame: Boolean, gameId: String?, focusedApp: Long?): String? = when {
        suspended || !firstFrame -> null
        mode == SessionService.MODE_RUN -> key(gameId)
        mode == SessionService.MODE_STEAM -> key(focusedApp?.toString())
        else -> null
    }

    fun add(context: Context, key: String, ms: Long) {
        if (ms <= 0) return
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit().putLong(key, prefs.getLong(key, 0L) + ms).apply()
    }

    /** Null for the games Steam counts itself, and for Battle.net titles, which all run under their launcher's id. */
    fun of(context: Context, game: Library.SteamGame): Long? {
        if (game.library != Library.ADDED && game.library != Library.STEAM_SHORTCUT) return null
        if (game.source == Store.BATTLENET.id) return null
        return key(game.profileKey)?.let { context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getLong(it, 0L) }
    }

    internal fun split(ms: Long): Pair<Long, Long>? = (ms / MINUTE_MS).takeIf { it > 0 }?.let { it / 60 to it % 60 }

    fun label(ms: Long, locale: Locale = Locale.getDefault()): String? {
        val (hours, minutes) = split(ms) ?: return null
        val parts = listOfNotNull(
            Measure(hours, MeasureUnit.HOUR).takeIf { hours > 0 },
            Measure(minutes, MeasureUnit.MINUTE).takeIf { minutes > 0 },
        )
        return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT).formatMeasures(*parts.toTypedArray())
    }
}
