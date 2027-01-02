package com.droiddeck.launcher.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.R
import com.droiddeck.launcher.lab.LabOverlay
import com.droiddeck.launcher.session.OrphanReaper
import java.util.concurrent.TimeUnit

/**
 * Working on DroidDeck from the device: the installed build next to origin/main, a branch on the
 * installed build for Lab builds, the merge request form (`dd-gitlab`), and Claude Code's Remote Control.
 */
object AgentDev {
    /** [fetched] is false when origin/main could not be fetched, so [main] and [behind] may be old. */
    data class Checkout(
        val installed: String, val main: String, val behind: Int?, val branch: String, val remotes: Boolean, val fetched: Boolean = true,
    ) {
        /** The installed build is origin/main itself; either id may be abbreviated. */
        val current get() = installed.isNotEmpty() && main.isNotEmpty() && (main.startsWith(installed) || installed.startsWith(main))
    }

    enum class Action { BRANCH, MERGE_REQUEST }

    /** What an [action] printed last, or what a check (no action) could not read; [ok] is whether it succeeded. */
    data class Detail(val action: Action?, val text: String, val ok: Boolean)

    var checkout by mutableStateOf<Checkout?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    var running by mutableStateOf<Action?>(null)
        private set
    /** The last line of an action's run, or what the last check could not read. */
    var detail by mutableStateOf<Detail?>(null)
        private set

    var remoteControl by mutableStateOf(false)
        private set
    var remoteControlDetail by mutableStateOf<String?>(null)
        private set
    @Volatile private var remoteProcess: Process? = null
    /** Whether the switch is on; read when the process has started, so turning it off during startup stops it. */
    @Volatile private var remoteWanted = false

    private val main = Handler(Looper.getMainLooper())
    private const val TIMEOUT_S = 120L

    fun refresh(context: Context) {
        val app = context.applicationContext
        if (checking) return
        checking = true
        Thread({
            val (ok, output) = run(app, listOf("dd-gitlab", "status", LabOverlay.apkCommit), 60L)
            main.post {
                checking = false
                if (ok) checkout = parseStatus(output)
                // A failed check doesn't hide the result of the action that ran before it.
                else if (detail?.action == null) detail = Detail(null, lastLine(output).ifEmpty { app.getString(R.string.agent_dev_check_failed) }, false)
            }
        }, "agent-dev-status").start()
    }

    fun branchFromInstalled(context: Context) = act(context, Action.BRANCH, listOf("dd-gitlab", "branch-installed", LabOverlay.apkCommit))

    /** Pushes [branch] to the fork and opens GitLab's form for it; the user submits it there. */
    fun openMergeRequest(context: Context, branch: String) = act(context, Action.MERGE_REQUEST, listOf("dd-gitlab", "mr", branch))

    private fun act(context: Context, action: Action, command: List<String>) {
        val app = context.applicationContext
        if (running != null) return
        running = action
        detail = null
        Thread({
            val (ok, output) = run(app, command, TIMEOUT_S)
            main.post {
                running = null
                detail = Detail(action, lastLine(output).ifEmpty { app.getString(if (ok) R.string.setup_check_done else R.string.agent_dev_failed) }, ok)
                refresh(app)
            }
        }, "agent-dev-${action.name.lowercase()}").start()
    }

    private fun run(app: Context, command: List<String>, timeoutS: Long): Pair<Boolean, String> {
        var output = ""
        val ok = runCatching {
            val child = AgentHost.guest(app, command, connectAdb = false) { redirectErrorStream(true) }
            val pid = AgentProcesses.pidOf(child)
            OrphanReaper.keep(pid)
            try {
                child.outputStream.close()
                val reader = Thread({ output = child.inputStream.bufferedReader().readText() }, "agent-dev-output").apply { isDaemon = true; start() }
                val exited = child.waitFor(timeoutS, TimeUnit.SECONDS)
                if (!exited) {
                    AgentProcesses.killTree(pid)
                    child.destroyForcibly()
                }
                reader.join(2_000)
                exited && child.exitValue() == 0
            } finally {
                OrphanReaper.release(pid)
            }
        }.onFailure { output = it.message.orEmpty() }.getOrDefault(false)
        return ok to output
    }

    /**
     * Starts `claude remote-control` in the checkout, so this session shows up in the Claude app. It has no
     * terminal here, so its one-time questions (trusting the folder, enabling Remote Control) are left to the user.
     * It runs until the switch is turned off or it exits: it is the server the Claude app connects to.
     */
    fun setRemoteControl(context: Context, on: Boolean) {
        val app = context.applicationContext
        if (!on) {
            remoteWanted = false
            remoteProcess?.let { stop(it) }
            return
        }
        if (remoteControl) return
        remoteWanted = true
        remoteControl = true
        remoteControlDetail = app.getString(R.string.agent_remote_control_starting)
        // The agent service keeps the app, and so the server, alive with DroidDeck in the background.
        AgentHostService.remoteControlStarted(app)
        Thread({ serveRemoteControl(app) }, "agent-remote-control").start()
    }

    private fun serveRemoteControl(app: Context) {
        val child = runCatching {
            AgentHost.guest(app, listOf(ClaudeCode.binary, "remote-control", "--name", "DroidDeck"), workdir = AgentSetup.CHECKOUT, connectAdb = false) {
                redirectErrorStream(true)
            }
        }.getOrElse {
            main.post {
                remoteControl = false
                remoteControlDetail = it.message ?: app.getString(R.string.agent_dev_failed)
                AgentHostService.remoteControlEnded(app)
            }
            return
        }
        val pid = AgentProcesses.pidOf(child)
        OrphanReaper.keep(pid)
        remoteProcess = child
        // Set before remoteWanted is read, and setRemoteControl does the reverse, so one of them stops it.
        if (!remoteWanted) stop(child)
        var question = false
        var last = ""
        // Reading can fail once the process is stopped; that must not reach the thread's uncaught handler.
        runCatching {
            // Its questions end without a newline, so the unfinished line is checked as it arrives.
            // Its input stays open: nothing says how the server takes its input closing.
            val reader = child.inputStream.bufferedReader()
            val pending = StringBuilder()
            val buffer = CharArray(1024)
            while (!question) {
                val read = reader.read(buffer)
                if (read < 0) break
                for (line in feed(pending, String(buffer, 0, read))) {
                    if (asksFirst(line)) {
                        question = true
                        break
                    }
                    last = line
                    main.post { if (remoteProcess === child) remoteControlDetail = line.take(160) }
                }
                if (!question && asksFirst(plain(pending.toString()))) question = true
                if (question) stop(child)
            }
            plain(pending.toString()).takeIf { it.isNotEmpty() && !question }?.let { last = it; question = asksFirst(it) }
        }
        runCatching { child.waitFor() }
        OrphanReaper.release(pid)
        if (remoteProcess === child) remoteProcess = null
        main.post {
            remoteControl = false
            AgentHostService.remoteControlEnded(app)
            remoteControlDetail = when {
                question -> app.getString(R.string.agent_remote_control_first, AgentSetup.CHECKOUT)
                else -> last.take(160).ifEmpty { null }
            }
        }
    }

    private fun stop(child: Process) {
        AgentProcesses.killTree(AgentProcesses.pidOf(child))
        child.destroy()
    }

    /**
     * Adds [chunk] to [pending] and returns the complete lines in it, without colours and empty lines; the
     * unfinished rest stays in [pending], at most [PENDING_MAX] characters of it.
     */
    @VisibleForTesting
    internal fun feed(pending: StringBuilder, chunk: String): List<String> {
        pending.append(chunk)
        val end = pending.lastIndexOf("\n")
        val lines = if (end < 0) emptyList() else pending.substring(0, end).split('\n').map { plain(it) }.filter { it.isNotEmpty() }
        if (end >= 0) pending.delete(0, end + 1)
        if (pending.length > PENDING_MAX) pending.delete(0, pending.length - PENDING_MAX)
        return lines
    }

    private const val PENDING_MAX = 4096

    private val ANSI = Regex("\u001B\\[[0-?]*[ -/]*[@-~]|\u001B\\][^\u0007]*\u0007")

    @VisibleForTesting
    internal fun plain(line: String) = line.replace(ANSI, "").replace("\r", "").trim()

    /** The questions Remote Control asks before it starts, which need a terminal to answer. */
    @VisibleForTesting
    internal fun asksFirst(line: String) = line.contains("not trusted", ignoreCase = true) ||
        line.startsWith("Trust ") || line.contains("Enable Remote Control?") || line.contains("got no answer")

    @VisibleForTesting
    internal fun parseStatus(output: String): Checkout? {
        val values = output.lines().mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        val installed = values["installed"] ?: return null
        return Checkout(
            installed, values["main"].orEmpty(), values["behind"]?.toIntOrNull(), values["branch"].orEmpty(), values["remotes"] == "1",
            fetched = values["fetched"] != "0",
        )
    }

    private fun lastLine(output: String) = output.lines().map { plain(it) }.lastOrNull { it.isNotEmpty() && !it.startsWith("proot warning") }?.take(160).orEmpty()
}
