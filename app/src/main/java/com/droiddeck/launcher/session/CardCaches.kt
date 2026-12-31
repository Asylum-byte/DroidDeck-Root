package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/**
 * Keeps cached files on the SD card, one kind at a time. Everything here can be made again, so a session without the
 * card runs on empty folders inside, and goes back to the card's when it returns.
 */
object CardCaches {
    private const val TAG = "CardCaches"
    const val FOLDER = "caches"
    /** The card's folder for all of Steam's art: a folder per game took 160 ms to open for each cover on the screen. */
    private const val ART = "art"
    // Mostly the wide banners, shown one at a time: 70% of the bytes. The covers that fill a screen stay inside.
    private const val MIN_ART_BYTES = 128L shl 10
    /** Marks a folder that stands in for the card's while the card is out. */
    private const val STAND_IN = ".dd-card-away"

    // Not .image-cache of a prefix: its files are mapped as programs, which a noexec card refuses.
    // [files]: its files move one by one, and Steam downloads them again without the card.
    enum class Kind(val key: String, val files: Boolean = false) {
        SHADERS("shaders"), GAME_CODE("gameCode"), STEAM_UPDATES("steamUpdates", true), STEAM_ART("steamArt", true)
    }

    /** The folders, or the files, of [kind] below the Steam clients in [clients] and the data of the added libraries in [libraries]. */
    internal fun folders(kind: Kind, clients: List<File>, libraries: List<File>): List<File> = when (kind) {
        Kind.SHADERS -> (clients + libraries).map { File(it, "steamapps/shadercache") }
        Kind.GAME_CODE -> (clients + libraries).flatMap { File(it, "steamapps/compatdata").listFiles().orEmpty().sortedBy(File::getName) }
            .map { File(it, "pfx/drive_c/users/steamuser/AppData/Local/fex-emu") }
        // Only the downloads: what else is in there says which client is installed.
        Kind.STEAM_UPDATES -> clients.flatMap { File(it, "package").listFiles().orEmpty().filter { f -> ".zip." in f.name }.sortedBy(File::getName) }
        Kind.STEAM_ART -> clients.flatMap { art(File(it, "appcache/librarycache")) }
    }.filter { it.parentFile?.isDirectory == true }

    /** The big pictures below [cache], and the links. Asks the card nothing. */
    private fun art(cache: File, first: Boolean = false): List<File> {
        val found = ArrayList<File>()
        if (CardFolders.real(cache)) Files.walkFileTree(cache.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isSymbolicLink || !first && attrs.size() >= MIN_ART_BYTES) found += file.toFile()
                return if (first && found.isNotEmpty()) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException) = FileVisitResult.CONTINUE
        })
        return found
    }

    private fun clients(context: Context) = listOf("arm64", "x86_64").map { SessionPrefs.steamRoot(context, it) }.filter { it.isDirectory }.distinct()

    private fun folders(context: Context, kind: Kind) =
        folders(kind, clients(context), File(context.filesDir, "steam-libraries").listFiles().orEmpty().filter { it.isDirectory })

    fun card(context: Context): File? = CardFolders.root(context)?.let { File(it, FOLDER) }

    /** Straight below the card's folder: Android checks every level of a card's path again at each use. */
    internal fun place(card: File, folder: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(folder.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
        return if ("/librarycache/" in File(folder).invariantSeparatorsPath) File(card, "$ART/$hash") else File(card, "${File(folder).name}-$hash")
    }

    private fun onCard(folder: File): File? = CardFolders.link(folder)?.toFile()?.takeIf { it.isAbsolute && "/$FOLDER/" in it.path }

    /** Bytes of [kind] that are inside now. Walks the folders: not for the main thread. */
    fun inside(context: Context, kind: Kind): Long = folders(context, kind).sumOf(CardFolders::size)

    /** Moves the folders of [kind] to the card ([on]) or back, and returns the bytes moved. */
    fun apply(context: Context, kind: Kind, on: Boolean, cancelled: () -> Boolean = { false }, tidy: Boolean = true, onProgress: (Int) -> Unit = {}): Long = synchronized(CardFolders.lock) {
        if (ProtonExtras.heldBySave(context)) throw IOException("a saved session holds these files")
        val files = context.filesDir
        val card = card(context)
        val all = folders(context, kind)
        all.forEach { CardFolders.settle(it); returnToCard(it, card, files) }
        val total = all.sumOf { if (on) CardFolders.size(it, cancelled) else onCard(it)?.let { f -> CardFolders.size(f, cancelled) } ?: 0 }.coerceAtLeast(1)
        var done = 0L
        var shown = -1
        val counted = { n: Long ->
            done += n
            val pct = (done * 100 / total).toInt().coerceAtMost(100)
            if (pct != shown) { shown = pct; onProgress(pct) }
        }
        if (on) {
            card ?: throw IOException("no SD card")
            val inside = all.filter { CardFolders.stopIf(cancelled); CardFolders.size(it) > 0 && CardFolders.canMove(it) }.map { it.relativeTo(files).path }
            val moved = CardFolders.moveOut(files, inside, card, { place(card, it) }, cancelled, counted)
            if (tidy) prune(card, Kind.entries.flatMap { folders(context, it) }, files, cancelled)
            return@synchronized moved
        }
        val links = all.mapNotNull { folder -> onCard(folder)?.let { folder.relativeTo(files).path to it } }.toMap()
        CardFolders.bringBack(files, links, cancelled, counted).also { all.forEach { File(it, STAND_IN).delete() } }
    }

    /** Removes what the card holds of games and prefixes that are gone. A folder that has a stand-in is still wanted. */
    internal fun prune(card: File, folders: List<File>, files: File, cancelled: () -> Boolean = { false }) {
        val used = folders.map { place(card, it.relativeTo(files).path) }.toSet()
        val art = File(card, ART)
        (card.listFiles().orEmpty().filter { it != art } + art.listFiles().orEmpty()).filter { it !in used }.forEach { CardFolders.clear(it, cancelled) }
    }

    /** Before a session's programs start: every folder of the card is there, or an empty one inside stands in for it. */
    fun prepare(context: Context) = synchronized(CardFolders.lock) {
        val card = card(context)
        for (kind in Kind.entries) {
            val on = SessionPrefs.cacheOnCard(context, kind)
            if (kind.files) {
                if (on) runCatching { dropDeadLinks(context, kind) }.onFailure { Log.w(TAG, "$kind: $it") }
            } else for (folder in folders(context, kind)) runCatching {
                CardFolders.settle(folder)
                if (onCard(folder)?.exists() == false) standIn(folder)
                else if (on && !ProtonExtras.heldBySave(context)) returnToCard(folder, card, context.filesDir)
            }.onFailure { Log.w(TAG, "$folder: $it") }
        }
    }

    /** Without the card its links go, or Steam could not write new files in their place. One link stands for all. */
    private fun dropDeadLinks(context: Context, kind: Kind) {
        val some = if (kind == Kind.STEAM_ART) clients(context).flatMap { art(File(it, "appcache/librarycache"), first = true) } else folders(context, kind)
        if (some.firstNotNullOfOrNull(::onCard)?.exists() != false) return
        folders(context, kind).filter { onCard(it) != null }.forEach { Files.delete(it.toPath()) }
    }

    /** After a session: moves out what games that had no folder yet have made. */
    fun follow(context: Context) {
        ProtonOnCard.follow(context)
        val card = card(context) ?: return
        val cancelled = { SessionState.running }
        val kinds = Kind.entries.filter { SessionPrefs.cacheOnCard(context, it) }
        for (kind in kinds) if (!cancelled()) {
            runCatching {
                // The switch may have been turned off since: its own move had the lock first
                synchronized(CardFolders.lock) { if (SessionPrefs.cacheOnCard(context, kind)) apply(context, kind, on = true, cancelled, tidy = false) }
            }.onFailure { Log.w(TAG, "$kind stays inside: $it") }
        }
        if (kinds.isNotEmpty() && !cancelled()) runCatching {
            synchronized(CardFolders.lock) { prune(card, Kind.entries.flatMap { folders(context, it) }, context.filesDir, cancelled) }
        }.onFailure { Log.w(TAG, "tidy-up: $it") }
    }

    internal fun standIn(folder: File) {
        Files.delete(folder.toPath())
        if (!folder.mkdirs() || !File(folder, STAND_IN).createNewFile()) Log.w(TAG, "$folder could not be made while its card is out")
    }

    internal fun returnToCard(folder: File, card: File?, files: File) {
        if (!CardFolders.real(folder) || !File(folder, STAND_IN).exists()) return
        val dest = card?.let { place(it, folder.relativeTo(files).path) }?.takeIf { it.isDirectory } ?: return
        folder.deleteRecursively()
        Files.createSymbolicLink(folder.toPath(), dest.toPath())
    }
}
