package com.droiddeck.launcher.runtime

import android.content.Context
import android.content.Intent
import com.droiddeck.launcher.R
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.agent.AgentGuest
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.stores.steam.SteamClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Jackify installs Wabbajack modlists on Linux: https://github.com/Omni-guides/Jackify */
object JackifyApp {
    const val NAME = "Jackify"

    /**
     * Whether a Proton that Jackify can use is installed. Jackify takes only a Proton with `files/bin/wine`
     * (`wine_utils_proton.py`), in compatibilitytools.d or a Steam library; DroidDeck's ARM64 builds keep theirs in
     * `files/bin-arm64`, and its x86-64 build has `files/bin/wine`.
     */
    fun protonFound(context: Context): Boolean {
        val tools = File(LinuxRuntime.rootDir(context), "root/.local/share/Steam/compatibilitytools.d")
        val libraries = runCatching { SteamClient.libraries(context, SteamClient.X86_64).map { File(it.host, "steamapps/common") } }.getOrDefault(emptyList())
        return protonIn(listOf(tools) + libraries)
    }

    /** A link is checked as a link: one into the Linux userland points at a path that only exists there. */
    internal fun protonIn(dirs: List<File>): Boolean = dirs.any { dir ->
        dir.listFiles()?.any { Files.exists(File(it, "files/bin/wine").toPath(), LinkOption.NOFOLLOW_LINKS) } == true
    }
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

    /**
     * On the main thread, where DroidDeck shows why it cannot start a session yet: opens the Linux desktop, or brings
     * back one running behind DroidDeck. Returns a problem to show, or null, and then [start] starts Jackify there.
     */
    fun show(context: Context, app: UserApps.App): String? {
        if (startArgv(app) == null) return context.getString(R.string.jackify_broken)
        if (blockedBySession(SessionState.running, SessionState.mode)) return context.getString(R.string.jackify_close_session)
        val intent = Intent(context, SessionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        context.startActivity(if (SessionState.running) intent.setAction(SessionService.ACTION_RESUME) else intent.putExtra(SessionService.EXTRA_MODE, SessionService.MODE_DESKTOP))
        return null
    }

    /** Off the main thread: waits for the desktop [show] opened and starts Jackify there. Returns a problem to show, or null. */
    fun start(context: Context, app: UserApps.App): String? {
        val argv = startArgv(app) ?: return context.getString(R.string.jackify_broken)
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
