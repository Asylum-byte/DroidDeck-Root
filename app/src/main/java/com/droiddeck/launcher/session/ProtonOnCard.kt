package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.session.CardFolders.link
import com.droiddeck.launcher.session.CardFolders.onCard
import com.droiddeck.launcher.session.CardFolders.real
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.CRC32

/**
 * Keeps the big Windows files of Proton on the SD card, each behind a symlink. Wine reads programs into memory from
 * anywhere, and the hook opens these through a folder kept open (near_card_file() in tools/nativeguest/hook/paths.c).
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

    /** The files of [build] that can move, relative to it. */
    internal fun movable(build: File): List<String> = entries(build).filter { (_, f) ->
        Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS) && f.length() >= MIN_BYTES && !CardFolders.elf(f)
    }.map { it.first }.sorted().toList()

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
        return ProtonExtras.glibcBuildDirs(context).sumOf { b -> movable(b).sumOf { File(b, it).length() } }
    }

    fun anyMoved(context: Context): Boolean = ProtonExtras.glibcBuildDirs(context).any { moved(it).isNotEmpty() }

    /** Finishes or undoes a move that was cut short inside [build], so each file is either inside or a link again. */
    internal fun recover(build: File) = CardFolders.recover(build, ROOTS)

    /**
     * Where the file [rel] of [build] goes: all of a build's in one folder. exFAT reads a whole folder, about 160 ms,
     * the first time anything looks in it, and a game's start looks in 40 of Proton's. The number in front comes from
     * the whole path, as exFAT takes names that differ only in case for one.
     */
    internal fun place(card: File, build: File, rel: String): File {
        val hash = CRC32().apply { update(rel.toByteArray()) }.value
        return File(File(card, build.name), "${hash.toString(16)}-${rel.substringAfterLast('/')}")
    }

    /** Moves every movable file of [build] into [card]; returns the bytes moved. */
    fun moveOut(build: File, card: File, cancelled: () -> Boolean = { false }, counted: (Long) -> Unit = {}): Long =
        CardFolders.moveOut(build, movable(build), card, { place(card, build, it) }, cancelled, counted)

    /** Brings everything of [build] that is on a card back inside it; returns the bytes brought back. */
    fun bringBack(build: File, cancelled: () -> Boolean = { false }, counted: (Long) -> Unit = {}): Long =
        CardFolders.bringBack(build, moved(build), cancelled, counted = counted)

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
        val total = builds.sumOf { b ->
            if (on) movable(b).sumOf { File(b, it).length() } else moved(b).values.sumOf { CardFolders.size(it, cancelled) }
        }.coerceAtLeast(1)
        var done = 0L
        var shown = -1
        val counted = { n: Long ->
            done += n
            val pct = (done * 100 / total).toInt().coerceAtMost(100)
            if (pct != shown) { shown = pct; onProgress(pct) }
        }
        var bytes = 0L
        // An update can replace a build in the middle of this
        fun each(move: (File) -> Long) = builds.forEach { b ->
            try { bytes += move(b) } catch (e: IOException) { if (b.isDirectory || e is InterruptedIOException) throw e }
        }
        if (on) {
            val card = card(context) ?: throw IOException("no SD card")
            each { b ->
                val split = File(b, SPLIT)
                if (!split.exists() && splitFolders(b, card, cancelled)) split.createNewFile()
                moveOut(b, card, cancelled, counted).also {
                    if (split.exists()) split.writeText(moved(b).values.firstOrNull()?.path.orEmpty())
                }
            }
            prune(card, builds, cancelled)
        } else {
            each { b ->
                File(b, SPLIT).takeIf { it.exists() }?.writeText("")
                bringBack(b, cancelled, counted)
            }
            if (!anyMoved(context)) card(context)?.let { prune(it, emptyList()) }
        }
        Log.i(TAG, "${if (on) "moved" else "brought back"} $bytes bytes of ${builds.size} build(s)")
        bytes
    }

    /** After an install, a removal or a session: moves new builds out while the option is on, and tidies the card. */
    fun follow(context: Context) {
        if (!SessionPrefs.staysOnCard(context, null) || SessionState.running) return
        runCatching {
            val builds = ProtonExtras.glibcBuildDirs(context)
            val cancelled = { SessionState.running || CardCaches.makeWay }
            // Without this, every session would end with a question to the card about each file on it.
            val more = builds.any { movable(it).isNotEmpty() || !File(it, SPLIT).exists() }
            synchronized(CardFolders.lock) {
                // The switch may have been turned off since: its own move had the lock first
                if (more && SessionPrefs.staysOnCard(context, null)) apply(context, on = true, cancelled)
                else card(context)?.let { prune(it, builds, cancelled) }
            }
        }.onFailure { Log.w(TAG, "kept new Proton files inside: $it") }
    }
}
