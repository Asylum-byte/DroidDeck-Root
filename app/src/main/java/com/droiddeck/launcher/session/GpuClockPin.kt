package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.wayland.WaylandCompositor
import java.io.File

object GpuClockPin {
    private const val TAG = "GpuClockPin"
    private const val KGSL_NODE = "/dev/kgsl-3d0"

    private const val MARKER = "gpu-clock-pinned"

    @Volatile
    private var pinned = false

    @Volatile
    var failed = false
        private set

    var supported: Boolean = File(KGSL_NODE).exists()
        internal set

    internal var turbo: (Boolean) -> Unit = { WaylandCompositor.nativeSetGpuTurbo(it) }

    private var live = false

    var gameOverride by mutableStateOf<Boolean?>(null)
        private set

    @Volatile
    private var boosted = false

    private fun wanted(context: Context) = boosted || (gameOverride ?: SessionPrefs.gpuClockPin(context))

    internal fun directGame(context: Context, mode: String, gameId: String?, program: String?, args: List<String>): String? {
        if (mode != SessionService.MODE_RUN) return null
        return gameId?.takeIf { it.isNotBlank() } ?: NoSteamLaunch.scopeOf(program, args) { code ->
            runCatching { NoSteamLaunch.battleNetTitleScope(context, code) }
                .onFailure { Log.w(TAG, "could not identify the Battle.net title", it) }.getOrNull()
        }
    }

    private fun overrideFor(context: Context, game: String?): Boolean? {
        if (!supported || game.isNullOrEmpty()) return null
        return runCatching { GameEnvironment.gameGpuTopClock(GameEnvironmentStore.read(context), game) }
            .onFailure { Log.w(TAG, "could not read the game's clock setting", it) }.getOrNull()
    }

    fun boost(on: Boolean): Boolean {
        if (boosted == on) return false
        boosted = on
        return true
    }

    @Synchronized
    fun start(context: Context, game: String? = null): String {
        live = true
        gameOverride = overrideFor(context, game)
        return hold(context)
    }

    @Synchronized
    fun switchGame(context: Context, game: String?): String? {
        if (!live) return null
        val next = overrideFor(context, game)
        if (gameOverride == next) return null
        gameOverride = next
        return sync(context)
    }

    private fun hold(context: Context): String {
        failed = false
        if (!wanted(context)) {
            if (pinned) clear(context)
            return "gpu clock: governed"
        }
        if (!supported) return "gpu clock: no $KGSL_NODE, left governed"
        return try {
            File(context.filesDir, MARKER).createNewFile()
            turbo(true)
            pinned = true
            "gpu clock: held at its top"
        } catch (t: Throwable) {
            File(context.filesDir, MARKER).delete()
            Log.w(TAG, "pin", t)
            failed = true
            "gpu clock: pin failed"
        }
    }

    @Synchronized
    fun sync(context: Context): String? {
        if (!live) return null
        return hold(context)
    }

    @Synchronized
    fun stop(context: Context) {
        live = false
        gameOverride = null
        boosted = false
        if (pinned) clear(context)
    }

    @Synchronized
    fun clearLeftover(context: Context) {
        if (File(context.filesDir, MARKER).exists()) clear(context)
    }

    private fun clear(context: Context) {
        if (supported) {
            try {
                turbo(false)
            } catch (t: Throwable) {
                Log.w(TAG, "clear", t)
            }
        }
        pinned = false
        File(context.filesDir, MARKER).delete()
    }
}
