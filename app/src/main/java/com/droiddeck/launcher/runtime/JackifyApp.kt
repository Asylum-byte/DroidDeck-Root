package com.droiddeck.launcher.runtime

import android.content.Context
import android.content.Intent
import com.droiddeck.launcher.R
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.agent.AgentGuest
import com.droiddeck.launcher.session.SessionPhase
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

    sealed interface Shown {
        class Problem(val text: String) : Shown

        /** The desktop session [show] brought back or found starting, or else the last session before the one it opens. */
        class Opened internal constructor(internal val session: String?, internal val before: String?) : Shown
    }

    /**
     * On the main thread, where DroidDeck shows why it cannot start a session yet: opens the Linux desktop, or brings
     * back one running behind DroidDeck, and then [start] starts Jackify there.
     */
    fun show(context: Context, app: UserApps.App): Shown {
        if (startArgv(app) == null) return Shown.Problem(context.getString(R.string.jackify_broken))
        if (blockedBySession(SessionState.running, SessionState.mode)) return Shown.Problem(context.getString(R.string.jackify_close_session))
        val opened = Shown.Opened(SessionState.sessionId.takeIf { up(SessionState.running, SessionState.phase) }, SessionState.sessionId)
        val intent = Intent(context, SessionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        context.startActivity(if (SessionState.running) intent.setAction(SessionService.ACTION_RESUME) else intent.putExtra(SessionService.EXTRA_MODE, SessionService.MODE_DESKTOP))
        return opened
    }

    internal fun up(running: Boolean, phase: SessionPhase): Boolean = running || phase !in DOWN

    private val DOWN = setOf(SessionPhase.IDLE, SessionPhase.STOPPING, SessionPhase.FAILED)

    /** The session Jackify waits for once it is known: [opened]'s own, or the first to start after [show] ran. */
    internal fun target(opened: Shown.Opened, id: String?, up: Boolean): String? =
        opened.session ?: id?.takeIf { up && it != opened.before }

    internal fun closed(target: String, id: String?, up: Boolean): Boolean = !up || id != target

    /**
     * Off the main thread: waits for the desktop [show] opened and starts Jackify there. Returns a problem to show, or
     * null. If that desktop stops or another session takes its place first, Jackify is not started anywhere.
     */
    fun start(context: Context, app: UserApps.App, opened: Shown.Opened): String? {
        val argv = startArgv(app) ?: return context.getString(R.string.jackify_broken)
        val deadline = System.currentTimeMillis() + READY_MS
        var target: String? = null
        while (System.currentTimeMillis() < deadline) {
            val id = SessionState.sessionId
            val up = up(SessionState.running, SessionState.phase)
            target = target ?: target(opened, id, up)
            if (target != null && closed(target, id, up)) return context.getString(R.string.jackify_desktop_closed)
            if (target != null && AgentGuest.hello(context) != null) break
            Thread.sleep(250)
        }
        if (target == null || AgentGuest.hello(context) == null) return context.getString(R.string.jackify_desktop_not_ready)
        if (SessionState.sessionId != target) return context.getString(R.string.jackify_desktop_closed)
        // Jackify only starts in a desktop session.
        if (!SessionState.running || SessionState.mode != SessionService.MODE_DESKTOP) return context.getString(R.string.jackify_desktop_not_ready)
        val request = JSONObject().put("kind", "exec").put("timeout", 60).put("argv", JSONArray(argv))
        val answer = runCatching { AgentGuest.call(context, request, 70_000, trusted = true) }.getOrNull()
        return if (answer?.optBoolean("ok") == true && answer.optInt("exitCode", -1) == 0) null
        else context.getString(R.string.jackify_start_failed)
    }
}
