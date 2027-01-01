package com.droiddeck.launcher.session

import com.droiddeck.launcher.storage.SteamStorage
import android.content.Context
import android.util.Log
import com.droiddeck.launcher.session.CardFolders.link
import com.droiddeck.launcher.session.CardFolders.onCard
import com.droiddeck.launcher.session.CardFolders.real
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale
import java.util.zip.CRC32

/**
 * Keeps the big Windows files of Proton that games rarely load on the SD card, each behind a symlink. The ones
 * nearly every game loads stay inside: Android asks its storage service about every level of a card's path at each use,
 * and Wine has to copy a program it cannot map from a noexec mount into each process.
 */
object ProtonOnCard {
    private const val TAG = "ProtonOnCard"
    const val FOLDER = "proton"
    /**
     * In a build whose files move one by one: its links need no check for whole folders. Holds the place of one file on
     * the card, so that a session start asks about that one and does not read the whole build.
     */
    private const val SPLIT = ".dd-card-files"
    private const val MIN_BYTES = 256L shl 10
    private val ROOTS = listOf("files/lib/wine", "files/share")

    // Proton copies the template prefix into every new prefix and keeps directory links as links,
    // so a moved folder there would tie each new prefix to the card.
    private fun template(name: String) = name.startsWith("default_pfx")

    /** The card folder Proton's files go to, or null while no removable card is mounted. */
    fun card(context: Context): File? = CardFolders.root(context)?.let { File(it, FOLDER) }

    /** Host folders proot must show at the same path, so the links resolve inside the guest too. */
    @JvmStatic
    fun bindPaths(context: Context): List<String> =
        listOfNotNull(card(context), CardCaches.card(context), CardPrograms.card(context)).filter { it.isDirectory }.map { it.path }

    /** Every file and link of [build] that can be on a card, with its path relative to it. */
    private fun entries(build: File): Sequence<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        fun visit(dir: File, rel: String) {
            for (c in dir.listFiles().orEmpty()) {
                out += "$rel/${c.name}" to c
                if (real(c) && !template(c.name)) visit(c, "$rel/${c.name}")
            }
        }
        for (root in ROOTS) visit(File(build, root), root)
        return out.asSequence()
    }

    /** Whether nearly every game loads [f] of [build]. */
    private fun hot(build: File, f: File) = f.name.lowercase(Locale.ROOT) in ProtonHotFiles.names &&
        // A build for ARM links its prefixes to the ARM64EC files, never to these.
        !(f.parentFile?.name == "x86_64-windows" && File(build, "files/lib/wine/aarch64-windows").isDirectory)

    /** The files of [build] that can move, relative to it. With [idle], also the ones every game would load. */
    internal fun movable(build: File, idle: Boolean = false): List<String> = entries(build).filter { (_, f) ->
        Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS) && f.length() >= MIN_BYTES && (idle || !hot(build, f)) && !CardFolders.elf(f)
    }.map { it.first }.sorted().toList()

    /** What went to a card while no game used [build], and has to be inside now that one does. */
    internal fun wanted(build: File): Map<String, File> = moved(build).filter { (rel, target) -> !target.isDirectory && hot(build, File(build, rel)) }

    /** The [builds] no game is set to, by the config.vdf text of each Steam client. An unreadable one (null) could name any. */
    internal fun idle(builds: List<File>, configs: List<String?>, newest: String?): Set<File> {
        val used = configs.flatMap { SteamStorage.compatMappings(it ?: return emptySet()).values }.toSet()
        if (used.isEmpty()) return emptySet()
        return builds.filterTo(HashSet()) { build ->
            val name = runCatching { SteamStorage.compatToolName(File(build, "compatibilitytool.vdf").readText()) }.getOrNull()
            name != null && build.name != newest && name !in used && SteamStorage.x64ToolName(name) !in used
        }
    }

    private fun idle(context: Context, builds: List<File>): Set<File> = idle(
        builds, CardCaches.clients(context).map { File(it, "config/config.vdf") }.filter { it.exists() }.map { f -> runCatching { f.readText() }.getOrNull() },
        ProtonExtras.newestOwn(context),
    )

    /** What of [build] is on a card, relative to it, with its place there. Before 0.9.2 whole folders were. */
    internal fun moved(build: File): Map<String, File> = entries(build).mapNotNull { (rel, f) ->
        link(f)?.takeIf { onCard(build, it) && !CardPrograms.holds(it) }?.let { rel to it.toFile() }
    }.toMap()

    /** Whether a build has files on a card that is not there now. Another card may be. */
    fun missing(context: Context): Boolean = SessionPrefs.protonOnCard(context) &&
        ProtonExtras.glibcBuildDirs(context).any { build ->
            val sample = runCatching { File(build, SPLIT).readText() }.getOrDefault("")
            if (sample.isEmpty()) card(context)?.isDirectory != true else !File(sample).exists()
        }

    /** Bytes that are inside now and can move. */
    fun inside(context: Context): Long {
        val builds = ProtonExtras.glibcBuildDirs(context)
        val idle = idle(context, builds)
        return builds.sumOf { b -> movable(b, b in idle).sumOf { File(b, it).length() } }
    }

    fun anyMoved(context: Context): Boolean = ProtonExtras.glibcBuildDirs(context).any { moved(it).isNotEmpty() }

    /** Finishes or undoes a move that was cut short inside [build], so each file is either inside or a link again. */
    internal fun recover(build: File) = CardFolders.recover(build, ROOTS)

    /**
     * Where the file [rel] of [build] goes: all of a build's in one folder. exFAT reads a whole folder, about 160 ms,
     * the first time anything looks in it, and a game's start looks in 40 of Proton's.
     */
    internal fun place(card: File, build: File, rel: String): File {
        val parent = CRC32().apply { update(rel.substringBeforeLast('/').toByteArray()) }.value
        return File(File(card, build.name), "${parent.toString(16)}-${rel.substringAfterLast('/')}")
    }

    /** Moves every movable file of [build] into [card]; returns the bytes moved. */
    fun moveOut(build: File, card: File, cancelled: () -> Boolean = { false }, counted: (Long) -> Unit = {}, idle: Boolean = false): Long =
        CardFolders.moveOut(build, movable(build, idle), card, { place(card, build, it) }, cancelled, counted)

    /** Brings everything of [build] that is on a card back inside it; returns the bytes brought back. */
    fun bringBack(build: File, cancelled: () -> Boolean = { false }, counted: (Long) -> Unit = {}): Long =
        CardFolders.bringBack(build, moved(build), cancelled, counted)

    /** Puts whole folders that an older version moved back inside, one at a time, so that only their big files go out again. */
    internal fun splitFolders(build: File, card: File, cancelled: () -> Boolean): Boolean {
        val moved = moved(build)
        // The card that holds them may be another one
        var all = moved.values.all { CardFolders.stopIf(cancelled); it.exists() }
        for ((rel, target) in moved.filterValues { CardFolders.stopIf(cancelled); it.isDirectory }) try {
            CardFolders.bringBack(build, mapOf(rel to target), cancelled)
            moveOut(build, card, cancelled)
        } catch (e: CardFolders.NoSpace) {
            Log.w(TAG, "$rel stays on the card whole: $e")
            all = false
        }
        return all
    }

    /** Removes what the card holds of builds that are gone. */
    fun prune(card: File, builds: Collection<File>, cancelled: () -> Boolean = { false }) {
        val kept = builds.map { it.name }.toSet()
        card.listFiles()?.forEach { if (it.name !in kept) CardFolders.clear(it, cancelled) }
    }

    /**
     * Moves every Proton build to the card ([on]) or back. Returns the bytes moved; throws [NoSpace] or an
     * [IOException] that says what stopped it.
     */
    fun apply(context: Context, on: Boolean, cancelled: () -> Boolean = { false }, onProgress: (Int) -> Unit = {}): Long = synchronized(CardFolders.lock) {
        if (ProtonExtras.heldBySave(context)) throw CardFolders.Held()
        val builds = ProtonExtras.glibcBuildDirs(context)
        builds.forEach(::recover)
        val idle = idle(context, builds)
        val total = builds.sumOf { b ->
            if (on) movable(b, b in idle).sumOf { File(b, it).length() } else moved(b).values.sumOf { CardFolders.size(it, cancelled) }
        }.coerceAtLeast(1)
        var done = 0L
        var shown = -1
        val counted = { n: Long ->
            done += n
            val pct = (done * 100 / total).toInt().coerceAtMost(100)
            if (pct != shown) { shown = pct; onProgress(pct) }
        }
        var bytes = 0L
        if (on) {
            val card = card(context) ?: throw IOException("no SD card")
            for (b in builds) {
                val split = File(b, SPLIT)
                if (!split.exists() && splitFolders(b, card, cancelled)) split.createNewFile()
                if (b !in idle) CardFolders.bringBack(b, wanted(b).filterValues { it.exists() }, cancelled)
                bytes += moveOut(b, card, cancelled, counted, b in idle)
                if (split.exists()) split.writeText(moved(b).values.firstOrNull()?.path.orEmpty())
            }
            prune(card, builds, cancelled)
        } else {
            for (b in builds) {
                File(b, SPLIT).takeIf { it.exists() }?.writeText("")
                bytes += bringBack(b, cancelled, counted)
            }
            if (!anyMoved(context)) card(context)?.let { prune(it, emptyList()) }
        }
        Log.i(TAG, "${if (on) "moved" else "brought back"} $bytes bytes of ${builds.size} build(s)")
        bytes
    }

    /** After an install, a removal or a session: moves new builds out while the option is on, and tidies the card. */
    fun follow(context: Context) {
        if (!SessionPrefs.protonOnCard(context) || SessionState.running) return
        runCatching {
            val builds = ProtonExtras.glibcBuildDirs(context)
            val cancelled = { SessionState.running || CardCaches.makeWay }
            // Without this, every session would end with a question to the card about each file on it.
            val idle = idle(context, builds)
            val more = builds.any { movable(it, it in idle).isNotEmpty() || !File(it, SPLIT).exists() || it !in idle && wanted(it).isNotEmpty() }
            synchronized(CardFolders.lock) {
                // The switch may have been turned off since: its own move had the lock first
                if (more && SessionPrefs.protonOnCard(context)) apply(context, on = true, cancelled)
                else card(context)?.let { prune(it, builds, cancelled) }
            }
        }.onFailure { Log.w(TAG, "kept new Proton files inside: $it") }
    }
}
