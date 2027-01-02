package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Per-game live frame limit and the running-game tracking the root features hang off. Clock limits per game live in
 * upstream's Power settings now (RootPowerBridge); older entries here kept them in the first four fields, which are
 * ignored.
 */
object RootGameProfiles {
    private const val TAG = "RootGameProfiles"
    private const val PREFS = "root-game-profiles"
    const val INHERIT = -1
    /** Written by droiddeck-game-env in the guest's XDG_RUNTIME_DIR while a game runs. */
    private const val GAME_FILE = "droiddeck-game"
    private const val POLL_MS = 2000L

    /**
     * Live frame limits a game profile can ask for (0 = none): the rates that divide a common panel refresh
     * rate. LiveFpsLimit snaps anything else down to the nearest rate this panel can hold.
     */
    val FPS_LIMITS = listOf(0, 30, 36, 40, 45, 48, 60, 72, 90, 120)

    data class Profile(val fpsLimit: Int = INHERIT) {
        val empty: Boolean get() = fpsLimit == INHERIT
    }

    /** fpsLimit is the live frame limit (gamescope), applied without restarting the game; 0 = none. */
    data class Effective(val fpsLimit: Int = 0)

    fun get(context: Context, scope: String): Profile {
        val raw = prefs(context).getString(scope, null) ?: return Profile()
        val parts = raw.split(',').map { it.trim().toIntOrNull() ?: INHERIT }
        return Profile(if (parts.size >= 5) parts[4] else parts.singleOrNull() ?: INHERIT)
    }

    fun set(context: Context, scope: String, profile: Profile) {
        prefs(context).edit().apply {
            if (profile.empty) remove(scope) else putString(scope, "-1,-1,-1,-1,${profile.fpsLimit}")
        }.apply()
    }

    fun effective(context: Context, scope: String?): Effective =
        Effective(scope?.let { get(context, it) }?.fpsLimit?.takeIf { it != INHERIT } ?: 0)

    @Volatile private var watcher: Thread? = null
    @Volatile private var gameFile: File? = null

    /** What the running session currently has applied; trials change it without saving a profile. */
    @Volatile var applied: Effective? = null
        private set

    @Synchronized
    fun applyNow(context: Context, next: Effective): String {
        // The governor may be holding a lower limit; the profile's own limit only replaces it when it is lower still.
        val held = RootSoftThrottle.fpsLimit
        val limit = if (held > 0 && (next.fpsLimit == 0 || held < next.fpsLimit)) held else next.fpsLimit
        val frames = if (limit != LiveFpsLimit.current) {
            if (LiveFpsLimit.set(context, limit)) (if (limit > 0) "frames <= ${LiveFpsLimit.current}" else "frame limit off") else "frame limit not available"
        } else "frame limit unchanged"
        applied = next
        return frames
    }

    /** The running game's FPS limit (its profile's live limit, else the DXVK/VKD3D variable), so the display can follow it. */
    private fun publishFpsLimit(context: Context, scope: String?) {
        val fps = scope?.let { s ->
            runCatching {
                get(context, s).fpsLimit.takeIf { it > 0 }?.let { return@runCatching it }
                val config = GameEnvironmentStore.read(context)
                val vars = config.shared + config.games[s].orEmpty()
                listOf("VKD3D_FRAME_RATE", "DXVK_FRAME_RATE").firstNotNullOfOrNull { vars[it]?.trim()?.toIntOrNull()?.takeIf { n -> n in 15..240 } }
            }.getOrNull()
        } ?: 0
        if (fps != SessionState.gameFpsLimit) {
            SessionState.gameFpsLimit = fps
            SessionState.onGameFpsLimit?.invoke()
        }
    }

    fun runningScope(context: Context): String? =
        if (!SessionState.running) null else runCatching { File(context.filesDir, ".wayland-rt/$GAME_FILE").readText().trim() }.getOrNull()
            ?.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }

    /** Follows the running game and switches the root settings to its profile, and back when it exits. */
    @Synchronized
    fun watch(context: Context, runtimeDir: File, report: (String) -> Unit) {
        unwatch()
        val app = context.applicationContext
        val file = File(runtimeDir, GAME_FILE)
        file.delete()
        gameFile = file
        if (!ForkMode.active(app)) {
            clearLastLimit(app)
            return
        }
        applied = effective(app, null)
        watcher = Thread({
            var current: String? = null
            var polls = 0
            while (!Thread.currentThread().isInterrupted) {
                val scope = runCatching { file.readText().trim() }.getOrNull()?.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }
                if (scope != current) {
                    current = scope
                    publishFpsLimit(app, scope)
                    runCatching { RootSteamThrottle.game(app, scope != null) }
                    val next = effective(app, scope)
                    if (next != applied) report("game profile ${scope ?: "none (global)"}: ${applyNow(app, next)}")
                    else Log.i(TAG, "game ${scope ?: "-"}: no frame limit of its own")
                }
                // A limit that could not be set at game start (guest agent not up yet) is tried again now and then.
                if (++polls % 5 == 0) applied?.fpsLimit?.takeIf { it > 0 && LiveFpsLimit.current == 0 && RootSoftThrottle.fpsLimit == 0 }
                    ?.let { LiveFpsLimit.set(app, it) }
                if (polls % 5 == 0) runCatching { LiveFpsLimit.settle(app) }
                try { Thread.sleep(POLL_MS) } catch (_: InterruptedException) { break }
            }
        }, "root-game-profiles").apply { isDaemon = true; start() }
    }

    /** In Original mode the one thing left to do: take a limit an earlier modded session left out of Steam's settings. */
    private fun clearLastLimit(app: Context) {
        if (!SessionPrefs.liveLimitLeft(app)) return
        watcher = Thread({
            while (!Thread.currentThread().isInterrupted && SessionPrefs.liveLimitLeft(app)) {
                try { Thread.sleep(POLL_MS * 5) } catch (_: InterruptedException) { break }
                runCatching { LiveFpsLimit.settle(app) }
            }
        }, "root-limit-cleanup").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun unwatch() {
        watcher?.interrupt()
        watcher = null
        applied = null
        SessionState.gameFpsLimit = 0
        LiveFpsLimit.reset()
        runCatching { RootSteamThrottle.stop() }
        // The guest's cleanup child dies with the session, so the marker is removed here too.
        gameFile?.delete()
        gameFile = null
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
