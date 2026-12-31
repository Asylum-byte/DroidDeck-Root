package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.session.CardFolders.COPYING
import com.droiddeck.launcher.session.CardFolders.link
import com.droiddeck.launcher.session.CardFolders.onCard
import com.droiddeck.launcher.session.CardFolders.real
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

/**
 * Keeps the big Windows files of DroidDeck-Proton that games rarely load on the SD card, each behind a symlink. The ones
 * nearly every game loads stay inside: Android asks its storage service about every level of a card's path at each use,
 * and Wine has to copy a program it cannot map from a noexec mount into each process.
 */
object ProtonOnCard {
    private const val TAG = "ProtonOnCard"
    const val FOLDER = "proton"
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
        listOfNotNull(card(context), CardCaches.card(context)).filter { it.isDirectory }.map { it.path }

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
    internal fun movable(build: File): List<String> {
        // A build for ARM links its prefixes to the ARM64EC files, never to these.
        val unused = "x86_64-windows".takeIf { File(build, "files/lib/wine/aarch64-windows").isDirectory }
        return entries(build).filter { (_, f) ->
            Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS) && f.length() >= MIN_BYTES &&
                (f.name.lowercase(Locale.ROOT) !in ProtonHotFiles.names || f.parentFile?.name == unused) && !CardFolders.elf(f)
        }.map { it.first }.sorted().toList()
    }

    /** What of [build] is on a card, relative to it, with its place there. Before 0.9.2 whole folders were. */
    internal fun moved(build: File): Map<String, File> = entries(build).mapNotNull { (rel, f) ->
        link(f)?.takeIf { onCard(build, it) }?.let { rel to it.toFile() }
    }.toMap()

    /** Whether a build has files on a card that is not there now. */
    fun missing(context: Context): Boolean = card(context)?.isDirectory != true && anyMoved(context)

    fun anyMoved(context: Context): Boolean = ProtonExtras.ownBuildDirs(context).any { moved(it).isNotEmpty() }

    /** Finishes or undoes a move that was cut short inside [build], so each file is either inside or a link again. */
    internal fun recover(build: File) = CardFolders.recover(build, ROOTS)

    /** Moves every movable file of [build] into [card]; returns the bytes moved. */
    fun moveOut(build: File, card: File, cancelled: () -> Boolean = { false }, counted: (Long) -> Unit = {}): Long =
        CardFolders.moveOut(build, movable(build), card, { File(card, "${build.name}/$it") }, cancelled, counted)

    /** Brings everything of [build] that is on a card back inside it; returns the bytes brought back. */
    fun bringBack(build: File, cancelled: () -> Boolean = { false }, counted: (Long) -> Unit = {}): Long =
        CardFolders.bringBack(build, moved(build), cancelled, counted)

    /** Puts whole folders that an older version moved back inside, one at a time, so that only their big files go out again. */
    internal fun splitFolders(build: File, card: File, cancelled: () -> Boolean) {
        for ((rel, target) in moved(build).filterValues { it.isDirectory }) try {
            CardFolders.bringBack(build, mapOf(rel to target), cancelled)
            moveOut(build, card, cancelled)
        } catch (e: CardFolders.NoSpace) {
            Log.w(TAG, "$rel stays on the card whole: $e")
        }
    }

    /** Removes what the card holds of builds that are gone, and copies an interrupted move left behind. */
    fun prune(card: File, builds: Collection<File>) {
        val kept = builds.map { it.name }.toSet()
        card.listFiles()?.forEach { if (it.name !in kept) it.deleteRecursively() }
        for (build in builds) File(card, build.name).walkTopDown().filter { it.name.endsWith(COPYING) }.toList().forEach { it.deleteRecursively() }
    }

    /**
     * Moves every DroidDeck-Proton build to the card ([on]) or back. Returns the bytes moved; throws [NoSpace] or an
     * [IOException] that says what stopped it.
     */
    fun apply(context: Context, on: Boolean, cancelled: () -> Boolean = { false }, onProgress: (Int) -> Unit = {}): Long = synchronized(CardFolders.lock) {
        if (ProtonExtras.heldBySave(context)) throw IOException("a saved session holds Proton's files")
        val builds = ProtonExtras.ownBuildDirs(context)
        builds.forEach(::recover)
        val total = builds.sumOf { b ->
            if (on) movable(b).sumOf { File(b, it).length() } else moved(b).values.sumOf(CardFolders::size)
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
                splitFolders(b, card, cancelled)
                bytes += moveOut(b, card, cancelled, counted)
            }
            prune(card, builds)
        } else {
            for (b in builds) bytes += bringBack(b, cancelled, counted)
            if (!anyMoved(context)) card(context)?.let { prune(it, emptyList()) }
        }
        Log.i(TAG, "${if (on) "moved" else "brought back"} $bytes bytes of ${builds.size} build(s)")
        bytes
    }

    /** After an install, a removal or a session: moves new builds out while the option is on, and tidies the card. */
    fun follow(context: Context) {
        if (!SessionPrefs.protonOnCard(context) || SessionState.running) return
        runCatching { apply(context, on = true, cancelled = { SessionState.running }) }.onFailure { Log.w(TAG, "kept new Proton files inside", it) }
    }
}
