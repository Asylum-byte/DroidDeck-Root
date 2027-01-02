package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.core.FileUtils
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.runtime.LinuxRuntimeInstaller
import com.droiddeck.launcher.runtime.NativeGuest
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

/**
 * The large files of the Linux system, Steam, Proton and the x86 libraries that an SD card can hold. To programs each
 * stays an ordinary file: the hook answers for its link (leads_to_card_file() in tools/nativeguest/hook), and the
 * loader runs a library's code from a copy inside, as Android maps no code from a card (tools/nativeguest/layer).
 */
internal object CardPrograms {
    private const val TAG = "CardPrograms"
    const val FOLDER = "programs"
    const val FAILURE_CODE = "CARD_MISSING"
    private const val CODE = "var/cache/droiddeck-card-code"
    private const val FEX_TREE = "root/.local/share/droiddeck-fex/rootfs"
    /** Names one file on the card, so that a session start asks the card about that one only. */
    private const val SAMPLE = ".card-programs"
    private const val MIN_LIBRARY = 256L shl 10
    /** Each process of Steam and of a game opens dozens of smaller ones, and an open on a card takes a millisecond. */
    private const val MIN_ARM_LIBRARY = 2L shl 20
    private const val MIN_DATA = 64L shl 10
    private const val HEAD = 4096
    private const val PT_INTERP = 3
    private const val EM_AARCH64 = 183
    private val CODE_UNUSED_MS = TimeUnit.DAYS.toMillis(3)

    /** Steam's own folders that only an update changes. Steam writes to the others while it runs. */
    private val CLIENT = listOf(
        "bin", "clientui", "controller_base", "friends", "graphics", "legacycompat", "linux32", "linux64", "linuxarm64", "public",
        "resource", "steam", "steamrt64", "steamrtarm64", "steamui", "tenfoot", "ubuntu12_32", "ubuntu12_64",
    )

    /** Nearly every program loads these, or Android's side of DroidDeck does. */
    private val HOT = listOf("ld-linux", "libc.so", "libm.so", "libstdc++.so", "libdd", "libfakeinput", ".l2s.")

    /** Android 9 and older start programs without the loader that can read code from a card. */
    fun offered(context: Context) = NativeGuest.execLoader != null && NativeGuest.enabled(context)

    fun card(context: Context): File? = CardFolders.root(context)?.let { File(it, FOLDER) }

    fun holds(target: Path) = target.isAbsolute && "/files/$FOLDER/" in target.toFile().invariantSeparatorsPath

    fun onCard(file: File): File? = CardFolders.link(file)?.takeIf(::holds)?.toFile()

    fun files(context: Context, clients: List<File>, moved: Boolean = false) =
        files(LinuxRuntime.rootDir(context), clients, ProtonExtras.glibcBuildDirs(context), moved)

    /** What can move or has [moved] below [system], the Steam [clients] and the [protons]. Asks the card nothing. */
    fun files(system: File, clients: List<File>, protons: List<File>, moved: Boolean = false): List<File> =
        listOf("usr", "opt/droiddeck", "var/lib/droiddeck", FEX_TREE).flatMap { below(File(system, it), moved = moved) } +
            clients.flatMap { client -> CLIENT.flatMap { below(File(client, it), moved = moved) } } +
            clients.flatMap(CardCaches::inPlace).flatMap { below(it, moved = moved) } +
            protons.flatMap { libraries(it, moved) }

    // The Windows files of a Proton build have a switch of their own (ProtonOnCard)
    private fun libraries(proton: File, moved: Boolean = false) = below(File(proton, "files"), librariesOnly = true, moved)

    private fun below(top: File, librariesOnly: Boolean = false, moved: Boolean = false): List<File> {
        val found = ArrayList<File>()
        var kept: Path? = null
        if (CardFolders.real(top)) Files.walkFileTree(top.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                // What stays inside changes with the language: a link in there is one from before
                if (kept == null && staysInside(dir.toFile())) kept = dir
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (dir == kept) kept = null
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val f = file.toFile()
                if (if (attrs.isSymbolicLink) onCard(f) != null else !moved && kept == null && attrs.isRegularFile && canMove(f, attrs.size(), librariesOnly)) found += f
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException) = FileVisitResult.CONTINUE
        })
        return found
    }

    /** DroidDeck's own programs, and what the system reads each time a program starts. */
    private fun staysInside(dir: File): Boolean = when (dir.parentFile?.name) {
        "usr" -> dir.name == "local"
        "share" -> dir.name == "fonts" // every Windows process reads them all
        "lib" -> dir.name.startsWith("python3")
        "locale" -> dir.name.startsWith("C.") || dir.name.startsWith("en_US") || dir.name.startsWith(Locale.getDefault().toString().take(5))
        else -> false
    }

    private fun canMove(file: File, size: Long, librariesOnly: Boolean): Boolean {
        if (size < MIN_DATA || HOT.any { file.name.startsWith(it) }) return false
        val head = ByteArray(HEAD)
        val read = runCatching { RandomAccessFile(file, "r").use { it.read(head) } }.getOrDefault(-1)
        if (read < 64) return false
        if (!head.startsWith(0x7f, 'E'.code, 'L'.code, 'F'.code)) return !librariesOnly && !head.startsWith('#'.code, '!'.code)
        // Android starts no program from a card, and one without an interpreter cannot be told from a library but by its name
        val arm = head[18].toInt() and 0xff == EM_AARCH64
        return size >= (if (arm) MIN_ARM_LIBRARY else MIN_LIBRARY) && ".so" in file.name && !hasInterpreter(head)
    }

    private fun ByteArray.startsWith(vararg bytes: Int) = bytes.indices.all { this[it] == bytes[it].toByte() }

    private fun hasInterpreter(head: ByteArray): Boolean {
        val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        val wide = head[4].toInt() == 2
        val at = if (wide) b.getLong(32) else b.getInt(28).toLong()
        val size = b.getShort(if (wide) 54 else 42).toInt()
        val count = b.getShort(if (wide) 56 else 44).toInt()
        return (0 until count).any { i ->
            val entry = at + i.toLong() * size
            entry < 0 || entry + 4 > head.size || b.getInt(entry.toInt()) == PT_INTERP
        }
    }

    /**
     * One folder for all: exFAT reads a whole folder the first time anything looks in it. It also takes names that
     * differ only in case for one, so the number in front comes from the whole path.
     */
    fun place(card: File, file: String, turn: Int = 0): File {
        val path = File(file).invariantSeparatorsPath
        val hash = CRC32().apply { update((if (turn == 0) path else "$path/$turn").toByteArray()) }.value
        return File(card, "${hash.toString(16)}-${path.substringAfterLast('/')}")
    }

    /** As [place], but never where a link of [links] leads: a program may have renamed the link and made a new file under the old name. */
    fun freePlace(card: File, links: () -> Links): (String) -> File {
        val known by lazy(links)
        val used by lazy { known.found.mapNotNullTo(HashSet(), ::onCard) }
        return { file -> generateSequence(0) { it + 1 }.map { place(card, file, it) }.first { !it.exists() || known.whole && it !in used } }
    }

    /**
     * Whether [card] keeps the time of a file to the second. FAT does not, and Steam loads a file again whose time is
     * not the one it wrote down. Throws when the card takes no file at all.
     */
    fun keepsTimes(card: File): Boolean {
        card.mkdirs()
        val probe = File(card, ".time${CardFolders.COPYING}")
        return try {
            probe.writeBytes(ByteArray(0))
            listOf(1_700_000_001_000L, 1_700_000_002_000L).all { probe.setLastModified(it) && probe.lastModified() == it }
        } finally {
            probe.delete()
        }
    }

    /** Whether programs are on a card that is not there now: nothing in the Linux system starts without them. */
    fun missing(context: Context) = missing(context.filesDir) { files(context, CardCaches.clients(context), moved = true) }

    internal fun missing(files: File, moved: () -> List<File>): Boolean {
        val sample = File(runCatching { File(files, SAMPLE).readText() }.getOrDefault(""))
        if (sample.path.isEmpty() || sample.exists()) return false
        // The card's folder itself: a move was cut short, maybe before its first file
        return sample.name != FOLDER || moved().any { onCard(it) != null }
    }

    /**
     * For a repair of the runtime while the card is gone: lets go of what it holds, so that the repair, Steam's own and
     * the next download put the files inside again. A Proton build that lost libraries goes as a whole. Without its
     * version the runtime counts as not installed, so that a repair that fails is taken up by the next start.
     */
    fun giveUp(context: Context) = synchronized(CardFolders.lock) {
        if (!missing(context)) return@synchronized
        LinuxRuntimeInstaller.forgetVersion(context)
        if (!SteamRepair.queue(context)) throw IOException("cannot queue the repair of Steam")
        val clients = CardCaches.clients(context)
        val protons = ProtonExtras.glibcBuildDirs(context)
        val root = LinuxRuntime.rootDir(context)
        CardCaches.incomplete(clients, File(root, WinComponents.STORE)).forEach(CardCaches::forget)
        protons.filter { libraries(it).any { file -> onCard(file) != null } }.forEach { FileUtils.delete(it) }
        files(root, clients, emptyList()).filter { onCard(it) != null }.forEach { it.delete() }
        // droiddeck-fex makes its tree again when it is not there
        FileUtils.delete(File(root, FEX_TREE))
        SessionPrefs.setOnCard(context, CardCaches.Kind.PROGRAMS, false)
        // Last: until then an interrupted repair is offered again
        File(context.filesDir, SAMPLE).delete()
    }

    /** Before a move: one that is cut short leaves files on [card], too. */
    fun starting(files: File, system: File, card: File) {
        File(files, SAMPLE).writeText(card.path)
        keepCode(system)
    }

    /** Where the loader puts its copies of code. Without the folder it runs code from memory. */
    fun keepCode(system: File) = File(system, CODE).mkdirs()

    /** After a move: [found] is what [files] gave, and [on] the switch. */
    fun settled(files: File, system: File, found: List<File>, on: Boolean) {
        val sample = found.firstNotNullOfOrNull(::onCard)
        if (sample == null) File(files, SAMPLE).delete() else File(files, SAMPLE).writeText(sample.path)
        if (on || sample != null) keepCode(system) else File(system, CODE).deleteRecursively()
    }

    /** Removes what the card holds of files that are gone: an update puts the new file inside, in the link's place. */
    fun prune(card: File, files: File, moved: () -> List<File>, cancelled: () -> Boolean) {
        val there = card.listFiles()?.takeIf { it.isNotEmpty() } ?: return
        val used = moved().mapNotNullTo(HashSet(), ::onCard)
        val left = there.filter { it !in used }
        if (left.isEmpty()) return
        // A program may have moved or linked one of them to a place that files() does not look at
        val links = linksBelow(files, cancelled)
        if (!links.whole) return
        val linked = links.found.mapNotNullTo(HashSet(), ::onCard)
        left.filter { it !in linked }.forEach { CardFolders.clear(it, cancelled) }
        // An update of the runtime may have replaced the file that stands for all
        val sample = File(files, SAMPLE)
        if (!sample.isFile || File(sample.readText()).exists()) return
        (linked.firstOrNull(File::exists) ?: linked.firstOrNull())?.let { sample.writeText(it.path) } ?: sample.delete()
    }

    internal class Links(val found: List<File>, val whole: Boolean)

    /** Every link to the card's programs below [top]: a program may have made one in a place that [files] does not look at. */
    internal fun linksBelow(top: File, cancelled: () -> Boolean): Links {
        val found = ArrayList<File>()
        var whole = true
        Files.walkFileTree(top.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                CardFolders.stopIf(cancelled)
                if (attrs.isSymbolicLink) file.toFile().let { if (onCard(it) != null) found += it }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
                Log.w(TAG, "nothing is removed from the card: $error")
                whole = false
                return FileVisitResult.CONTINUE
            }
        })
        return Links(found, whole)
    }

    /** Removes copies of code that the last days' programs did not use. The loader dates a copy when it uses it. */
    fun tidyCode(system: File) {
        val copies = File(system, CODE).listFiles().orEmpty()
        val latest = copies.maxOfOrNull { it.lastModified() } ?: return
        copies.filter { it.lastModified() < latest - CODE_UNUSED_MS }.forEach { it.delete() }
    }
}
