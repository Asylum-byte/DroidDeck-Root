package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.core.RootShell
import java.io.File

/**
 * Root fork: what is left of the old root clock profile. Clock limits and the fan moved to upstream's Power page
 * (com.droiddeck.launcher.power), which detects limits set by anyone else as "foreign" and stops managing; two
 * writers on the same nodes would fight. What stays here is what Power does not cover:
 *
 * - background apps on two slow cores while a session runs (cpuset, not clocks),
 * - undoing a snapshot an older fork build left behind (clock caps, fan), once, so Power starts from stock.
 */
object RootPerfProfile {
    private const val TAG = "RootPerfProfile"
    private const val SNAPSHOT = "root-perf-snapshot"
    private const val CPUFREQ = "/sys/devices/system/cpu/cpufreq"

    /** Agent values for clock limits; they are turned into Power settings by RootPowerBridge. */
    val GPU_CAPS = listOf(0, 1000, 900, 800, 700)
    val CPU_CAPS = listOf(0, 90, 80, 70)
    /** Extra limit for the fastest cluster only (the two prime cores), which burns the most per MHz. */
    val PRIME_CAPS = listOf(0, 80, 70, 60, 50)
    /** Power targets for the governor in tenths of a watt (0 = none). */
    val WATT_TARGETS = listOf(0, 45, 50, 55, 60, 70, 80)

    private val NODE = Regex("^(/sys|/dev/cpuset)/[A-Za-z0-9_./-]+$")
    /** Android's groups for apps that are not on screen; narrowing them keeps their work off the game's cores. */
    private val BACKGROUND_SETS = listOf("/dev/cpuset/background/cpus", "/dev/cpuset/system-background/cpus")

    @Volatile private var watchdogPid: Int = 0

    @Synchronized
    fun start(context: Context): String {
        if (File(context.filesDir, SNAPSHOT).exists() && RootShell.known()) restore(context)
        if (!ForkMode.active(context) || !SessionPrefs.rootQuietBackground(context)) return "root: background cores unchanged"
        if (!RootShell.available()) return "root: no root, background cores left alone"
        restore(context)
        val cores = backgroundCores() ?: return "root: no second CPU cluster for background apps"
        val present = RootShell.run(listOf("for p in ${BACKGROUND_SETS.joinToString(" ")}; do [ -e \$p ] && echo \$p; done"))
            .output.lines().map { it.trim() }.filter { it in BACKGROUND_SETS }
        if (present.isEmpty()) return "root: no background cpusets on this device"
        val snapshot = RootShell.run(present.map { "echo \"$it=$(cat $it 2>/dev/null)\"" })
        val saved = snapshot.output.lines().filter { line ->
            NODE.matches(line.substringBefore('=', "")) && line.substringAfter('=').isNotBlank()
        }
        File(context.filesDir, SNAPSHOT).writeText(saved.joinToString("\n"))
        ensureWatchdog(context)
        val applied = RootShell.run(present.map { "echo $cores > $it" })
        val summary = "root: background apps on cpu $cores"
        return if (applied.ok) summary else "$summary (some writes refused: ${applied.output.trim().take(200)})"
    }

    @Synchronized
    fun stop(context: Context) {
        restore(context)
    }

    @Synchronized
    fun clearLeftover(context: Context) {
        if (File(context.filesDir, SNAPSHOT).exists() && RootShell.available()) restore(context)
    }

    /**
     * Swiping the app away skips the normal restore. A root shell outside the app's cgroup waits for the app
     * process to die and then writes the snapshot back, just like stop() would.
     */
    private fun ensureWatchdog(context: Context) {
        val app = android.os.Process.myPid()
        if (watchdogPid == app) return
        val snap = File(context.filesDir, SNAPSHOT).absolutePath
        val inner = "echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null; " +
            "while [ -d /proc/$app ]; do sleep 3; done; " +
            "[ -f $snap ] && { tac $snap | while IFS== read -r p v; do case \"\$p\" in /sys/*|/dev/cpuset/*) echo \"\$v\" > \"\$p\";; esac; done; rm -f $snap; }"
        val result = RootShell.run(listOf("setsid sh -c '$inner' </dev/null >/dev/null 2>&1 &"))
        if (result.ok) watchdogPid = app
        Log.i(TAG, "watchdog: restore on app exit ${if (result.ok) "armed" else "failed (${result.output.trim().take(120)})"}")
    }

    private fun restore(context: Context) {
        val file = File(context.filesDir, SNAPSHOT)
        if (!file.exists()) return
        val commands = file.readLines().filter { it.isNotBlank() }.reversed().mapNotNull { line ->
            val path = line.substringBefore('=')
            val value = line.substringAfter('=').trim()
            if (!NODE.matches(path) || value.isEmpty() || value.any { it == '\'' || it == '\n' }) null
            else "echo '$value' > $path"
        }
        if (commands.isNotEmpty()) {
            val result = RootShell.run(commands)
            Log.i(TAG, "restored ${commands.size} nodes (exit ${result.exit})")
        }
        file.delete()
    }

    /**
     * Two cores of the slower cluster for background apps, e.g. "0-1"; null when the device has a single
     * cluster or too few cores to spare.
     */
    private fun backgroundCores(): String? {
        val policies = File(CPUFREQ).listFiles { f -> f.name.startsWith("policy") }.orEmpty()
        if (policies.size < 2) return null
        val slow = policies.minByOrNull { readLong(File(it, "cpuinfo_max_freq")) ?: Long.MAX_VALUE } ?: return null
        val cpus = runCatching { File(slow, "related_cpus").readText().trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() } }
            .getOrNull().orEmpty().sorted()
        if (cpus.size < 4) return null
        return "${cpus[0]}-${cpus[1]}".takeIf { cpus[1] == cpus[0] + 1 } ?: "${cpus[0]},${cpus[1]}"
    }

    private fun readLong(file: File): Long? = runCatching { file.readText().trim().toLong() }.getOrNull()
}
