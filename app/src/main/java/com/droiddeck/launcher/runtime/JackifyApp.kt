package com.droiddeck.launcher.runtime

import android.content.Context
import android.content.Intent
import com.droiddeck.launcher.R
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.agent.AgentGuest
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState
import org.json.JSONArray
import org.json.JSONObject

/** Jackify installs Wabbajack modlists on Linux: https://github.com/Omni-guides/Jackify */
object JackifyApp {
    const val NAME = "Jackify"
    const val REPO = "Omni-guides/Jackify"
    const val HELPER = "/usr/local/bin/droiddeck-jackify"
    private const val READY_MS = 120_000L

    fun find(apps: List<UserApps.App>): UserApps.App? =
        apps.firstOrNull { it.kind == UserApps.Kind.APPIMAGE && it.repo.equals(REPO, ignoreCase = true) }

    fun request(): UserApps.Request = UserApps.Request(UserApps.Source.GitHub(REPO), NAME, null)

    internal fun startArgv(app: UserApps.App): List<String>? =
        app.args.firstOrNull()?.takeIf { it.startsWith("/") }?.let { listOf(HELPER, "start", it) }

    // Jackify needs the desktop's Steam command, browser and sign-in link handler, which a game session lacks.
    internal fun blockedBySession(running: Boolean, mode: String): Boolean = running && mode != SessionService.MODE_DESKTOP

    /** Opens the Linux desktop if it isn't open and starts Jackify there. Returns a problem to show, or null. */
    fun open(context: Context, app: UserApps.App): String? {
        val argv = startArgv(app) ?: return context.getString(R.string.jackify_broken)
        if (blockedBySession(SessionState.running, SessionState.mode)) return context.getString(R.string.jackify_close_session)
        if (!SessionState.running) {
            context.startActivity(Intent(context, SessionActivity::class.java)
                .putExtra(SessionService.EXTRA_MODE, SessionService.MODE_DESKTOP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        val deadline = System.currentTimeMillis() + READY_MS
        while (AgentGuest.hello(context) == null && System.currentTimeMillis() < deadline) Thread.sleep(250)
        if (AgentGuest.hello(context) == null) return context.getString(R.string.jackify_desktop_not_ready)
        // The session can change while this waits; Jackify only starts in a desktop session.
        if (!SessionState.running || SessionState.mode != SessionService.MODE_DESKTOP) return context.getString(R.string.jackify_desktop_not_ready)
        val request = JSONObject().put("kind", "exec").put("timeout", 60).put("argv", JSONArray(argv))
        val answer = runCatching { AgentGuest.call(context, request, 70_000, trusted = true) }.getOrNull()
        return if (answer?.optBoolean("ok") == true && answer.optInt("exitCode", -1) == 0) null
        else context.getString(R.string.jackify_start_failed)
    }
}
