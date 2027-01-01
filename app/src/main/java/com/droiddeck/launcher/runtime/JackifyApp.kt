package com.droiddeck.launcher.runtime

import android.content.Context
import android.content.Intent
import com.droiddeck.launcher.R
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.agent.AgentException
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
import java.util.UUID

/** Jackify installs Wabbajack modlists on Linux: https://github.com/Omni-guides/Jackify */
object JackifyApp {
    const val NAME = "Jackify"

    /**
     * Whether a Proton that Jackify can use is installed. Jackify takes only a Proton with `files/bin/wine`
     * (`wine_utils_proton.py`), in compatibilitytools.d or a Steam library; DroidDeck's ARM64 builds keep theirs in
     * `files/bin-arm64`, and its x86-64 build has `files/bin/wine`. A build with `files/bin-arm64` is the ARM64 one
     * also when `files/bin` links to it, as `ProtonExtras.x86_64Build` counts it. Jackify skips a tool whose
     * `compatibilitytool.vdf` is for Linux programs.
     */
    fun protonFound(context: Context): Boolean {
        val tools = File(LinuxRuntime.rootDir(context), "root/.local/share/Steam/compatibilitytools.d")
        val libraries = runCatching { SteamClient.libraries(context, SteamClient.X86_64).map { File(it.host, "steamapps/common") } }.getOrDefault(emptyList())
        return protonIn(listOf(tools) + libraries)
    }

    /** A link is checked as a link: one into the Linux userland points at a path that only exists there. */
    internal fun protonIn(dirs: List<File>): Boolean = dirs.any { dir ->
        dir.listFiles()?.any {
            Files.exists(File(it, "files/bin/wine").toPath(), LinkOption.NOFOLLOW_LINKS) && !File(it, "files/bin-arm64").isDirectory && !forLinux(it)
        } == true
    }

    private val FROM_LINUX = Regex(""""from_oslist"[^"]*"linux"""", RegexOption.IGNORE_CASE)

    private fun forLinux(tool: File): Boolean =
        runCatching { File(tool, "compatibilitytool.vdf").readText() }.getOrNull()?.let { FROM_LINUX.containsMatchIn(it) } == true

    const val REPO = "Omni-guides/Jackify"
    const val HELPER = "/usr/local/bin/droiddeck-jackify"
    private const val READY_MS = 120_000L

    fun find(apps: List<UserApps.App>): UserApps.App? =
        apps.firstOrNull { it.kind == UserApps.Kind.APPIMAGE && it.repo.equals(REPO, ignoreCase = true) }

    fun request(): UserApps.Request = UserApps.Request(UserApps.Source.GitHub(REPO), NAME, null, before = JackifyPython::ensure)

    internal fun startArgv(app: UserApps.App): List<String>? =
        app.args.firstOrNull()?.takeIf { it.startsWith("/") }?.let { listOf(HELPER, "start", it) }

    // Jackify needs the desktop's Steam command, browser and sign-in link handler, which a game session lacks.
    internal fun blockedBySession(running: Boolean, mode: String): Boolean = running && mode != SessionService.MODE_DESKTOP

    sealed interface Shown {
        class Problem(val text: String) : Shown

        /**
         * The desktop session [show] brought back or found starting, or else the last session before the one it opens,
         * and the [request] that names the one it opens.
         */
        class Opened internal constructor(
            internal val session: Long?, internal val before: Long, internal val request: String,
        ) : Shown
    }

    /**
     * On the main thread, where DroidDeck shows why it cannot start a session yet: opens the Linux desktop, or brings
     * back one running behind DroidDeck, and then [start] starts Jackify there.
     */
    fun show(context: Context, app: UserApps.App): Shown {
        if (startArgv(app) == null) return Shown.Problem(context.getString(R.string.jackify_broken))
        if (blockedBySession(SessionState.running, SessionState.mode)) return Shown.Problem(context.getString(R.string.jackify_close_session))
        val (now, up) = synchronized(SessionState) { SessionState.started to up(SessionState.running, SessionState.phase) }
        val opened = Shown.Opened(now.takeIf { up }, now, UUID.randomUUID().toString())
        val intent = Intent(context, SessionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SessionService.EXTRA_OPEN_REQUEST, opened.request)
        context.startActivity(if (SessionState.running) intent.setAction(SessionService.ACTION_RESUME) else intent.putExtra(SessionService.EXTRA_MODE, SessionService.MODE_DESKTOP))
        return opened
    }

    internal fun up(running: Boolean, phase: SessionPhase): Boolean = running || phase !in DOWN

    private val DOWN = setOf(SessionPhase.IDLE, SessionPhase.STOPPING, SessionPhase.FAILED)

    /**
     * The session Jackify waits for once it is known: [opened]'s own, or the one its request started ([startedFor]),
     * which is a session [SessionState.started] counted after Open, also when it has already ended, so [closed] says so.
     */
    internal fun target(opened: Shown.Opened, started: Long, startedFor: String?): Long? =
        opened.session ?: started.takeIf { it != opened.before && startedFor == opened.request }

    /** Whether the desktop [show] asked for will not come: DroidDeck turned the request down, or another session started. */
    internal fun lost(opened: Shown.Opened, started: Long, startedFor: String?, refused: String?): Boolean =
        opened.session == null && (refused == opened.request || (started != opened.before && startedFor != opened.request))

    internal fun closed(target: Long, started: Long, up: Boolean): Boolean = !up || started != target

    /**
     * Off the main thread: waits for the desktop [show] opened and starts Jackify there. Returns a problem to show, or
     * null. If DroidDeck turns the request down, or that desktop stops or another session takes its place first, Jackify
     * is not started anywhere.
     */
    fun start(context: Context, app: UserApps.App, opened: Shown.Opened): String? {
        val argv = startArgv(app) ?: return context.getString(R.string.jackify_broken)
        JackifyPython.ensure(context)?.let { return it }
        val deadline = System.currentTimeMillis() + READY_MS
        var target: Long? = null
        while (System.currentTimeMillis() < deadline) {
            // Read together with the phase under SessionEvents.begin's lock. The request that started a session is set
            // before begin counts it, so a count read here comes with its own request or a later one.
            val (started, up) = synchronized(SessionState) { SessionState.started to up(SessionState.running, SessionState.phase) }
            val startedFor = SessionState.openRequest
            if (target == null && lost(opened, started, startedFor, SessionState.refusedRequest)) {
                return context.getString(R.string.jackify_desktop_refused)
            }
            target = target ?: target(opened, started, startedFor)
            if (target != null && closed(target, started, up)) return context.getString(R.string.jackify_desktop_closed)
            if (target != null && AgentGuest.hello(context) != null) break
            Thread.sleep(250)
        }
        if (target == null || AgentGuest.hello(context) == null) return context.getString(R.string.jackify_desktop_not_ready)
        if (SessionState.started != target) return context.getString(R.string.jackify_desktop_closed)
        // Jackify only starts in a desktop session.
        if (!SessionState.running || SessionState.mode != SessionService.MODE_DESKTOP) return context.getString(R.string.jackify_desktop_not_ready)
        val request = JSONObject().put("kind", "exec").put("timeout", 60).put("argv", JSONArray(argv))
        // Checked again as the request is handed over, so a session that takes this one's place in between runs nothing.
        val still = { SessionState.started == target && SessionState.running && SessionState.mode == SessionService.MODE_DESKTOP }
        val call = runCatching { AgentGuest.call(context, request, 70_000, trusted = true, publishIf = still) }
        if ((call.exceptionOrNull() as? AgentException)?.code == "SESSION_CHANGED") return context.getString(R.string.jackify_desktop_closed)
        val answer = call.getOrNull()
        return if (answer?.optBoolean("ok") == true && answer.optInt("exitCode", -1) == 0) null
        else context.getString(R.string.jackify_start_failed)
    }
}
