package com.droiddeck.launcher.session

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/**
 * A card is idle for most of a game's start, then the game waits for it. The big files a game kept open at its last
 * start are read into the file cache as soon as its first program runs.
 */
object CardReadAhead {
    private const val TAG = "CardReadAhead"
    private const val INSTALL_VAR = "STEAM_COMPAT_INSTALL_PATH"
    internal const val MIN_FILE_BYTES = 4L shl 20
    private const val MAX_BYTES = 1L shl 30
    // exFAT reads all of a folder the first time anything touches it: about 75 ms each on a fast card.
    private const val FOLDERS_MS = 3_000L
    private const val WATCH_MS = 60_000L
    private const val WATCH_STEP_MS = 3_000L
    private const val PLAYING_STEP_MS = 10_000L
    private const val ENDED_CHECKS = 3
    private val active: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** One of the session's programs starts with [env]. Called for every one of them, so it only looks at the game's folder. */
    fun onProgram(context: Context, env: Map<String, String>) {
        val folder = cardFolder(env[INSTALL_VAR]) ?: return
        if (!active.add(folder)) return
        val app = context.applicationContext
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                // The card as this session mounted it: open files show under that path.
                val game = SessionState.steamLibraryMounts[SecondaryLibrary.CARD_GUESTS.first()]?.let { File(it, folder) }
                if (game != null && game.isDirectory && PageCacheTrim.cacheStays(game)) follow(app, folder, game)
            } catch (e: Exception) {
                Log.w(TAG, "$folder: $e")
            } finally {
                active.remove(folder)
            }
        }, "card-read-ahead").apply { isDaemon = true }.start()
    }

    /** The folder below the card's library, or null for a game that is not on the card. */
    internal fun cardFolder(install: String?): String? = SecondaryLibrary.CARD_GUESTS
        .firstNotNullOfOrNull { guest -> install?.takeIf { it.startsWith("$guest/") }?.removePrefix("$guest/")?.trimEnd('/') }
        ?.takeIf { it.isNotEmpty() && ".." !in it.split('/') }

    private fun follow(context: Context, folder: String, game: File) {
        val list = File(File(context.filesDir, "card-read-ahead").apply { mkdirs() }, folder.replace('/', '_'))
        val began = SystemClock.elapsedRealtime()
        val known = runCatching { list.readLines() }.getOrDefault(emptyList())
        if (known.isNotEmpty()) {
            readFolders(game) { SessionState.running && SystemClock.elapsedRealtime() - began < FOLDERS_MS }
            val files = within(known.map { File(game, it) }, minOf(memory(context).availMem / 4, MAX_BYTES), File::length)
            // Android cannot be told to drop these pages again, so they must not add to a shortage.
            val more = { SessionState.running && !SessionState.suspended && !memory(context).lowMemory }
            val bytes = files.sumOf { read(it, more) }
            Log.i(TAG, "$folder: ${files.size} files, ${bytes shr 20} MB in ${SystemClock.elapsedRealtime() - began} ms")
        }
        val seen = LinkedHashSet<String>()
        while (SessionState.running && SystemClock.elapsedRealtime() - began < WATCH_MS) {
            Thread.sleep(WATCH_STEP_MS)
            val open = PageCacheTrim.openUnder(game).map { String(it).removePrefix("${game.path}/") }
            if (open.isEmpty() && seen.isNotEmpty() && ended(game)) {
                // Ended before its start was over: what it opened says less than the last list.
                if (known.isNotEmpty()) return
                break
            }
            seen += open
        }
        val big = seen.filter { File(game, it).run { isFile && length() >= MIN_FILE_BYTES } }
        if (big.isNotEmpty() && big != known) list.writeText(big.joinToString("\n"))
        // The game's later programs name the same folder; only its next start is a new one.
        while (SessionState.running && !ended(game)) Thread.sleep(PLAYING_STEP_MS)
    }

    /** Launchers and Proton's own steps close everything for a moment before the game itself opens its files. */
    private fun ended(game: File): Boolean {
        repeat(ENDED_CHECKS) {
            if (PageCacheTrim.openUnder(game).isNotEmpty()) return false
            Thread.sleep(WATCH_STEP_MS)
        }
        return true
    }

    /** The files that fit into [budget] bytes, in the order the game opened them; one that is too big is left out. */
    internal fun within(files: List<File>, budget: Long, size: (File) -> Long): List<File> {
        var left = budget
        return files.filter { file -> size(file).let { it in 1..left && run { left -= it; true } } }
    }

    private fun memory(context: Context) = ActivityManager.MemoryInfo()
        .also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

    private fun readFolders(root: File, more: () -> Boolean) {
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) =
                if (more()) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE

            override fun visitFileFailed(file: Path, error: IOException) = FileVisitResult.CONTINUE

            override fun postVisitDirectory(dir: Path, error: IOException?) = FileVisitResult.CONTINUE
        })
    }

    private fun read(file: File, more: () -> Boolean): Long {
        val buffer = ByteArray(1 shl 20)
        var total = 0L
        runCatching {
            file.inputStream().use { input ->
                while (more()) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                }
            }
        }
        return total
    }
}
