package com.droiddeck.launcher.session

import android.content.Context
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.core.CpuCores
import com.droiddeck.launcher.core.KernelFile
import java.io.File

internal object DisplayCores {
    private const val TAG = "DisplayCores"
    private const val PASS_MS = 5_000L
    private const val COMPOSITOR = "gamescope-wl"
    private val PROGRAMS = setOf(COMPOSITOR, "kwin_wayland", "Xwayland", "mangoapp")

    @Volatile var game: String? = null
    var crowded by mutableStateOf<String?>(null)
        private set

    private val dismissed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var worker: Thread? = null

    data class Wanted(val display: Set<Int>, val compositor: Set<Int>)

    fun wanted(own: Boolean, displayCpus: String, gameCpus: String, clientCpus: String?): Wanted {
        val display = if (own) CpuCores.parse(displayCpus).ifEmpty { CpuCores.all.toSet() } else CpuCores.parse(CpuCores.restrictionOrEmpty(gameCpus))
        val client = clientCpus?.takeUnless { own }?.let { CpuCores.parse(CpuCores.restrictionOrEmpty(it)) }
        return Wanted(display, client ?: display)
    }

    fun wanted(context: Context, steam: Boolean) = wanted(
        SessionPrefs.displayCpusOwn(context), SessionPrefs.displayCpus(context), SessionPrefs.gameCpus(context),
        if (steam && SessionPrefs.clientCpusOverride(context)) SessionPrefs.clientCpus(context) else null,
    )

    @Synchronized
    fun start(context: Context, steam: Boolean): String {
        val app = context.applicationContext
        worker?.interrupt()
        crowded = null
        dismissed.clear()
        worker = Thread({ run(app, steam) }, "display-cores").apply { isDaemon = true; start() }
        return "display cores: watching"
    }

    @Synchronized
    fun stop() {
        worker?.interrupt()
        worker = null
        game = null
        crowded = null
    }

    fun useEveryCore(context: Context) {
        SessionPrefs.setDisplayCpus(context, "")
        SessionPrefs.setDisplayCpusOwn(context, true)
        crowded = null
    }

    fun ignore(context: Context) {
        crowded?.let { SessionPrefs.ignoreCrowdedDisplay(context, it) }
        crowded = null
    }

    fun dismiss() {
        crowded?.let { dismissed.add(it) }
        crowded = null
    }

    private fun run(context: Context, steam: Boolean) {
        val pins = Pins()
        Load().use { load ->
            val crowding = Crowding()
            try {
                while (!Thread.currentThread().isInterrupted) {
                    if (!SessionState.suspended) {
                        val wanted = wanted(context, steam)
                        pins.apply(wanted)
                        val cores = pins.held
                        val others = pins.reachable - cores
                        val playing = game
                        if (cores.isEmpty() || others.isEmpty() || playing == null || playing in dismissed ||
                            SessionPrefs.crowdedDisplayIgnored(context, playing)
                        ) {
                            crowding.reset()
                            load.reset()
                            crowded = null
                        } else if (crowding.add(playing, load.sample(cores, others))) {
                            crowded = playing
                        }
                    }
                    Thread.sleep(PASS_MS)
                }
            } catch (_: InterruptedException) {
            }
        }
    }

    internal class Pins(
        private val proc: File = File("/proc"),
        private val affinity: (Int) -> ByteArray? = ThreadSignals::getAffinity,
        private val bind: (Int, ByteArray) -> Int = ThreadSignals::setAffinity,
    ) {
        private var seen = emptySet<Int>()
        private var bound = emptyMap<Int, Set<Int>>()
        private var refused = false
        var reachable = emptySet<Int>()
            private set
        var held = emptySet<Int>()
            private set

        fun apply(wanted: Wanted) {
            if (wanted.display.isEmpty() && wanted.compositor.isEmpty() && bound.isEmpty()) {
                held = emptySet()
                return
            }
            val found = programs()
            val next = HashMap<Int, Set<Int>>()
            var display = emptySet<Int>()
            for ((pid, name) in found) {
                val cores = if (name == COMPOSITOR) wanted.compositor else wanted.display
                if (name == COMPOSITOR && pid !in seen) continue
                if (cores.isEmpty() && pid !in bound) continue
                val before = affinity(pid) ?: continue
                if (pid !in bound) reachable = reachable + unrestricted(pid, before)
                val mask = if (cores.isEmpty()) ByteArray(before.size) { -1 } else CpuCores.toMask(cores, before.size)
                if (!bindAll(pid, mask)) {
                    if (pid in bound) next[pid] = bound.getValue(pid)
                    continue
                }
                if (cores.isEmpty()) continue
                next[pid] = cores
                if (name != COMPOSITOR) affinity(pid)?.let { display = display + CpuCores.ofMask(it) }
            }
            if (next.values.toSet() != bound.values.toSet()) {
                Log.i(TAG, if (next.isEmpty()) "the display may use every core" else "display on ${next.values.toSet().joinToString(" and ") { CpuCores.format(it) }}")
            }
            seen = found.keys
            bound = next
            held = display
        }

        private fun unrestricted(pid: Int, before: ByteArray): Set<Int> {
            if (bind(pid, ByteArray(before.size) { -1 }) != 0) return CpuCores.ofMask(before)
            val cores = affinity(pid) ?: before
            bind(pid, before)
            return CpuCores.ofMask(cores)
        }

        private fun bindAll(pid: Int, mask: ByteArray): Boolean {
            var done = false
            for (entry in File(proc, "$pid/task").list().orEmpty()) {
                val error = bind(entry.toIntOrNull() ?: continue, mask)
                if (error == 0) {
                    done = true
                } else if (error != OsConstants.ESRCH && !refused) {
                    refused = true
                    Log.w(TAG, "$pid cannot be bound: errno $error")
                }
            }
            return done
        }

        private fun programs(): Map<Int, String> {
            val found = HashMap<Int, String>()
            for (entry in proc.list().orEmpty()) {
                val pid = entry.toIntOrNull() ?: continue
                val name = runCatching { File(proc, "$pid/comm").readText().trim() }.getOrNull() ?: continue
                if (name in PROGRAMS) found[pid] = name
            }
            return found
        }
    }

    internal class Load(
        private val proc: File = File("/proc"),
        private val affinity: (Int) -> ByteArray? = ThreadSignals::getAffinity,
        private val now: () -> Long = SystemClock::elapsedRealtime,
        private val hz: Double = Os.sysconf(OsConstants._SC_CLK_TCK).toDouble(),
    ) : AutoCloseable {
        private var files = HashMap<Int, KernelFile>()
        private var last = emptyMap<Int, Long>()
        private var lastAt = 0L
        private val stat = ByteArray(2048)

        fun sample(cores: Set<Int>, others: Set<Int>): Double? {
            val at = now()
            val open = HashMap<Int, KernelFile>()
            val ticks = HashMap<Int, Long>()
            var busy = 0.0
            var busyElsewhere = 0.0
            for (entry in proc.list().orEmpty()) {
                val pid = entry.toIntOrNull() ?: continue
                val file = files.remove(pid) ?: KernelFile(File(proc, "$pid/stat"))
                val used = GameThreadHints.parseCpuTicks(stat, file.read(stat))
                if (used == null) {
                    file.close()
                    continue
                }
                open[pid] = file
                ticks[pid] = used
                val delta = used - (last[pid] ?: continue)
                if (delta <= 0) continue
                val allowed = affinity(pid)?.let(CpuCores::ofMask)?.intersect(cores + others).orEmpty()
                if (allowed.isEmpty()) continue
                val perCore = delta.toDouble() / allowed.size
                busy += perCore * allowed.count { it in cores }
                busyElsewhere += perCore * allowed.count { it in others }
            }
            files.values.forEach { it.close() }
            files = open
            val seconds = (at - lastAt) / 1000.0
            val first = last.isEmpty()
            last = ticks
            lastAt = at
            if (first || seconds <= 0) return null
            val spare = busyElsewhere / hz / seconds / others.size < Crowding.FULL
            return if (spare) busy / hz / seconds / cores.size else 0.0
        }

        fun reset() {
            close()
            files = HashMap()
            last = emptyMap()
        }

        override fun close() = files.values.forEach { it.close() }
    }

    internal class Crowding {
        private var game: String? = null
        private var full = 0

        fun add(game: String, load: Double?): Boolean {
            if (game != this.game) {
                this.game = game
                full = 0
            }
            full = if (load != null && load >= FULL) full + 1 else 0
            return full >= PASSES
        }

        fun reset() {
            game = null
            full = 0
        }

        companion object {
            const val FULL = 0.9
            const val PASSES = 6
        }
    }
}
