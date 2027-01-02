package com.droiddeck.launcher.session

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Moves folders and files of the app's own storage to the SD card, behind symlinks where they were, and back. Android
 * mounts cards noexec and exFAT holds no symlinks, so nothing with an ELF file or a symlink in it can move.
 */
internal object CardFolders {
    private const val TAG = "CardFolders"
    const val COPYING = ".dd-copying"
    const val LEAVING = ".dd-leaving"
    private const val SPARE_BYTES = 256L shl 20
    private val ELF = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())

    /** Held by every move: one that prunes the card must not run beside one that fills it. */
    val lock = Any()

    class NoSpace(val needed: Long) : IOException("needs $needed bytes free")

    /** A saved session opens its files again by their paths. */
    class Held : IOException("a saved session holds these files")

    class WrongFormat : IOException("the card does not keep file times")

    class OtherCard : IOException("another card holds some of these files")

    /** The app's folder on a removable card, or null while none is mounted. */
    fun root(context: Context): File? {
        val primary = context.getExternalFilesDir(null)?.absolutePath
        return context.getExternalFilesDirs(null).orEmpty().filterNotNull().firstOrNull { dir ->
            dir.absolutePath != primary && !dir.absolutePath.startsWith("/storage/emulated/") &&
                runCatching { Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED }.getOrDefault(false)
        }
    }

    fun real(f: File) = Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)

    fun link(f: File): Path? = runCatching { Files.readSymbolicLink(f.toPath()) }.getOrNull()

    /** Whether [target], of a link inside [build], is a card folder: a link of the tree's own stays relative or inside it. */
    fun onCard(build: File, target: Path) = target.isAbsolute && !target.startsWith(build.toPath())

    private class Scan(var clean: Boolean = true)

    /** Bytes of [f] that are inside. A link has none: a walk that starts at one would ask the card about it. */
    fun size(f: File, cancelled: () -> Boolean = { false }): Long = if (link(f) != null) 0 else
        f.walkTopDown().onEnter { link(it) == null }.onEach { stopIf(cancelled) }.filter { link(it) == null && it.isFile }.sumOf { it.length() }

    fun elf(f: File): Boolean {
        val head = ByteArray(4)
        return runCatching { FileInputStream(f).use { it.read(head) } }.getOrDefault(-1) == 4 && head.contentEquals(ELF)
    }

    /** Whether a card can hold [f]: no ELF file and no link in it. */
    fun canMove(f: File) = if (real(f)) scan(f).clean else link(f) == null && f.isFile && !elf(f)

    private fun scan(dir: File, into: Scan = Scan()): Scan {
        val children = dir.listFiles() ?: return into.also { it.clean = false }
        for (c in children) {
            val path = c.toPath()
            when {
                Files.isSymbolicLink(path) -> into.clean = false
                real(c) -> scan(c, into)
                Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) -> if (elf(c)) into.clean = false
                else -> into.clean = false
            }
            if (!into.clean) return into
        }
        return into
    }

    fun stopIf(cancelled: () -> Boolean) {
        if (cancelled()) throw InterruptedIOException("cancelled")
    }

    /** Deletes [f], or what of it there is time for: what stays is deleted by the next move or tidy-up. */
    fun clear(f: File, cancelled: () -> Boolean) = f.walkBottomUp().forEach { stopIf(cancelled); it.delete() }

    private fun copy(from: File, to: File, cancelled: () -> Boolean) = FileInputStream(from).use { source ->
        FileOutputStream(to).use { sink ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                stopIf(cancelled)
                val n = source.read(buffer)
                if (n < 0) break
                sink.write(buffer, 0, n)
            }
            // The other copy goes next: this one has to survive a card pulled out right after
            sink.fd.sync()
        }
    }.also { to.setLastModified(from.lastModified()) }

    private fun copyTree(from: File, to: File, cancelled: () -> Boolean, counted: (Long) -> Unit) {
        val base = from.toPath()
        Files.walk(base).use { paths ->
            for (p in paths) {
                stopIf(cancelled)
                val dest = to.toPath().resolve(base.relativize(p).toString())
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(dest)
                else {
                    copy(p.toFile(), dest.toFile(), cancelled)
                    counted(Files.size(p))
                }
            }
        }
    }

    private fun sameTree(a: File, b: File, cancelled: () -> Boolean): Boolean {
        fun listing(root: File) = root.walkTopDown().onEach { stopIf(cancelled) }.filter { it.isFile }.associate { it.relativeTo(root).invariantSeparatorsPath to it.length() }
        return listing(a) == listing(b)
    }

    /** Finishes or undoes a move that was cut short inside [build], so everything is either inside or a link again. */
    fun recover(build: File, roots: List<String>) {
        val homes = LinkedHashSet<File>()
        fun visit(dir: File) {
            for (c in dir.listFiles().orEmpty()) when {
                link(c) != null -> continue
                c.name.endsWith(LEAVING) || c.name.endsWith(COPYING) -> homes += File(c.path.removeSuffix(LEAVING).removeSuffix(COPYING))
                c.isDirectory -> visit(c)
            }
        }
        roots.map { File(build, it) }.filter(::real).forEach(::visit)
        homes.forEach(::settle)
    }

    /** Finishes or undoes a move of [home] that was cut short. */
    fun settle(home: File) {
        // A folder moved aside (LEAVING) is whole; a copy back (COPYING) is whole only once its link is gone.
        for (aside in listOf(File(home.path + LEAVING), File(home.path + COPYING)).filter { it.exists() }) {
            val present = home.exists() || Files.isSymbolicLink(home.toPath())
            if (!present && aside.renameTo(home)) Log.w(TAG, "put back $home after an interrupted move")
            else aside.deleteRecursively()
        }
    }

    private fun swap(place: () -> Unit) = synchronized(SessionState.startLock) {
        if (SessionState.running) throw InterruptedIOException("a session started")
        place()
    }

    /** Moves [folders] of [build] to [place] on [card]; returns the bytes moved. */
    fun moveOut(build: File, folders: List<String>, card: File, place: (String) -> File, cancelled: () -> Boolean = { false }, counted: (Long) -> Unit = {}): Long {
        val bytes = folders.sumOf { size(File(build, it), cancelled) }
        if (bytes == 0L) return 0
        card.mkdirs()
        val free = runCatching { StatFs(card.path).availableBytes }.getOrDefault(card.usableSpace)
        if (free < bytes + SPARE_BYTES) throw NoSpace(bytes + SPARE_BYTES)
        for (rel in folders) {
            stopIf(cancelled)
            val inside = File(build, rel)
            val dest = place(rel)
            val part = File(dest.path + COPYING)
            clear(part, cancelled)
            clear(dest, cancelled)
            part.parentFile?.mkdirs()
            copyTree(inside, part, cancelled, counted)
            if (!sameTree(inside, part, cancelled)) throw IOException("the copy of $rel on the card does not match")
            if (!part.renameTo(dest)) throw IOException("cannot name the copy of $rel on the card")
            if (inside.isFile) {
                val link = File(inside.path + COPYING)
                link.delete()
                Files.createSymbolicLink(link.toPath(), dest.toPath())
                swap { Files.move(link.toPath(), inside.toPath(), StandardCopyOption.ATOMIC_MOVE) }
                continue
            }
            val leaving = File(inside.path + LEAVING)
            swap {
                if (!inside.renameTo(leaving)) throw IOException("cannot move $rel aside")
                try {
                    Files.createSymbolicLink(inside.toPath(), dest.toPath())
                } catch (e: IOException) {
                    leaving.renameTo(inside)
                    throw e
                }
            }
            leaving.deleteRecursively()
        }
        return bytes
    }

    /**
     * Brings the folders of [build] that [links] names back from the card; returns the bytes brought back. The card's
     * own go unless [clears] is false, for when other links may lead there.
     */
    fun bringBack(build: File, links: Map<String, File>, cancelled: () -> Boolean = { false }, clears: Boolean = true, counted: (Long) -> Unit = {}): Long {
        if (links.isEmpty()) return 0
        val missing = links.filterValues { stopIf(cancelled); !it.exists() }.keys
        if (missing.isNotEmpty()) throw IOException("the card that holds ${missing.first()} is not there")
        val bytes = links.values.sumOf { size(it, cancelled) }
        val free = runCatching { StatFs(build.path).availableBytes }.getOrDefault(build.usableSpace)
        if (free < bytes + SPARE_BYTES) throw NoSpace(bytes + SPARE_BYTES)
        val users = links.values.groupingBy { it }.eachCount().toMutableMap()
        for ((rel, target) in links) {
            val inside = File(build, rel)
            val part = File(inside.path + COPYING)
            part.deleteRecursively()
            copyTree(target, part, cancelled, counted)
            if (!sameTree(target, part, cancelled)) throw IOException("the copy of $rel does not match the card")
            if (part.isFile) swap { Files.move(part.toPath(), inside.toPath(), StandardCopyOption.ATOMIC_MOVE) }
            else swap {
                Files.delete(inside.toPath())
                if (!part.renameTo(inside)) {
                    Files.createSymbolicLink(inside.toPath(), target.toPath())
                    throw IOException("cannot put $rel back")
                }
            }
            users.computeIfPresent(target) { _, n -> n - 1 }
            if (clears && users[target] == 0) clear(target, cancelled)
        }
        return bytes
    }
}
