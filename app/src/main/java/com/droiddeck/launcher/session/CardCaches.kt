package com.droiddeck.launcher.session

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.core.FileUtils
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.storage.Bucket
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Keeps files that are rarely read or can be made again on the SD card, one kind at a time. A session without the card
 * runs on empty folders inside, and goes back to the card's when it returns.
 */
object CardCaches {
    private const val TAG = "CardCaches"
    const val FOLDER = "caches"
    /** The card's folder for all of Steam's art: a folder per game took 160 ms to open for each cover on the screen. */
    private const val ART = "art"
    // Mostly the wide banners, shown one at a time: 70% of the bytes. The covers that fill a screen stay inside.
    private const val MIN_FILE_BYTES = 128L shl 10
    private const val SYSTEM = "/pfx/drive_c/windows/"
    private const val RUNTIME = "SteamLinuxRuntime"
    private const val INSTALLERS = "Steamworks Shared"
    private val WRITTEN_AT_EACH_START = """
        amd_ags_x64 atl100 comctl32 concrt140 d3d10 d3d10_1 d3d10core d3d11 d3d12 d3d12core d3d8 d3d9 ddraw dxgi igdext64
        libarm64ecfex libwow64fex lsteamclient msvcp140 msvcrt ntdll nvapi nvapi64 nvcuda nvofapi64 openvr_api_dxvk steam.exe
        ucrtbase vcruntime140 vcruntime140_1 vrclient vrclient_x64 vulkan-1 xinput1_3 xinput1_4 xtajit64
    """.trim().split(Regex("\\s+")).toSet()
    private const val TOOLS = "tools"
    /** droiddeck-fex marks a runtime with this that FEX reads where it is: its links to the card need the hook ([CardPrograms]). */
    private const val IN_PLACE = ".droiddeck-in-place"
    private val X86 = setOf(3, 62)
    private val BUILTIN = "Wine builtin DLL".toByteArray()
    /** Marks a folder that stands in for the card's while the card is out. */
    private const val STAND_IN = ".dd-card-away"
    private val UNPLAYED_MS = TimeUnit.DAYS.toMillis(14)

    /** Ends the move that runs by itself after a session, for one that the user asks for. */
    @Volatile internal var makeWay = false

    // Not .image-cache of a prefix: its files are mapped as programs, which a noexec card refuses.
    // [files]: its files move one by one. Without the card their links go, and Steam or Proton puts new files there,
    // unless they are [kept]: nothing makes those again, and a session runs without them.
    enum class Kind(val key: String, val files: Boolean = false, val kept: Boolean = false) {
        SHADERS("shaders"), GAME_CODE("gameCode"), WINDOWS("windows", true), STEAM_UPDATES("steamUpdates", true), STEAM_ART("steamArt", true),
        STEAM_TOOLS("steamTools", true, true), PROGRAMS("programs", true, true)
    }

    /** The folders, or the files, of [kind] below the Steam clients in [clients] and the data of the added libraries in [libraries]. */
    internal fun folders(kind: Kind, clients: List<File>, libraries: List<File>, programs: () -> List<File> = { emptyList() }): List<File> = when (kind) {
        Kind.SHADERS -> (clients + libraries).map { File(it, "steamapps/shadercache") }
        Kind.GAME_CODE -> prefixes(clients + libraries).map { File(it, "pfx/drive_c/users/steamuser/AppData/Local/fex-emu") }
        Kind.WINDOWS -> prefixes(clients + libraries).flatMap { below(File(it, "pfx/drive_c/windows"), ::protonsCopy) }
        // Only the downloads: what else is in there says which client is installed.
        Kind.STEAM_UPDATES -> clients.flatMap { File(it, "package").listFiles().orEmpty().filter { f -> ".zip." in f.name }.sortedBy(File::getName) }
        Kind.STEAM_ART -> clients.flatMap { below(File(it, "appcache/librarycache")) }
        // droiddeck-fex runs Linux games from a copy that it makes of the runtimes, and the installers run once per game.
        Kind.STEAM_TOOLS -> clients.flatMap { client ->
            val common = File(client, "steamapps/common")
            common.list().orEmpty().filter { it.startsWith(RUNTIME) }.sorted().flatMap {
                val inPlace = File(common, "$it/$IN_PLACE").exists()
                below(File(common, it), { f -> !inPlace && x86Library(f) })
            } +
                below(File(common, INSTALLERS), { !CardFolders.elf(it) })
        }
        Kind.PROGRAMS -> programs()
    }.filter { it.parentFile?.isDirectory == true }

    /** The Linux runtimes of [client] that programs run from. Of the others droiddeck-fex makes copies. */
    internal fun inPlace(client: File) = File(client, "steamapps/common").listFiles { f -> f.name.startsWith(RUNTIME) && File(f, IN_PLACE).exists() }
        .orEmpty().sortedBy(File::getName)

    private fun prefixes(roots: List<File>) =
        roots.flatMap { File(it, "steamapps/compatdata").listFiles().orEmpty().sortedBy(File::getName) }

    /**
     * Whether [file] of a prefix is only Proton's own copy, which Proton makes again. A library that a game or the user
     * installed in its place has no such mark, and one that Proton writes at every start would only come back inside.
     */
    private fun protonsCopy(file: File) = file.name.lowercase(Locale.ROOT).removeSuffix(".dll") !in WRITTEN_AT_EACH_START && runCatching {
        RandomAccessFile(file, "r").use { it.seek(0x40); ByteArray(BUILTIN.size).apply(it::readFully).contentEquals(BUILTIN) }
    }.getOrDefault(false)

    /**
     * FEX only reads these, so a noexec card will do. Not the programs: a card cannot mark them as such. A name that ends
     * in .bin is that of a library's contents, which its own name links to.
     */
    private fun x86Library(file: File) = (".so" in file.name || file.name.endsWith(".bin")) && runCatching {
        RandomAccessFile(file, "r").use { it.seek(18); it.read() } in X86
    }.getOrDefault(false) && CardFolders.elf(file)

    /** The big files below [dir] that [moves] takes, and those on the card, or only the [first] of these. Asks the card nothing. */
    private fun below(dir: File, moves: (File) -> Boolean = { true }, first: Boolean = false): List<File> {
        val found = ArrayList<File>()
        if (CardFolders.real(dir)) Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val f = file.toFile()
                if (if (attrs.isSymbolicLink) inCaches(f) != null else !first && attrs.size() >= MIN_FILE_BYTES && moves(f)) found += f
                return if (first && found.isNotEmpty()) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException) = FileVisitResult.CONTINUE
        })
        return found
    }

    internal fun clients(context: Context) = listOf("arm64", "x86_64").map { SessionPrefs.steamRoot(context, it) }.filter { it.isDirectory }.distinct()

    private fun folders(context: Context, kind: Kind) =
        folders(kind, clients(context), libraries(context)) { CardPrograms.files(context, clients(context)) }

    private fun libraries(context: Context) = File(context.filesDir, "steam-libraries").listFiles().orEmpty().filter { it.isDirectory }

    fun card(context: Context): File? = CardFolders.root(context)?.let { File(it, FOLDER) }

    /** Straight below the card's folder: Android checks every level of a card's path again at each use. */
    internal fun place(card: File, folder: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(folder.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
        val path = File(folder).invariantSeparatorsPath
        return when {
            "/librarycache/" in path -> File(card, "$ART/$hash")
            "/steamapps/common/" in path -> File(card, "$TOOLS/$hash")
            SYSTEM in path -> File(card, "windows-${path.substringBefore(SYSTEM).substringAfterLast('/')}/$hash")
            else -> File(card, "${File(folder).name}-$hash")
        }
    }

    /** What a folder that [place] made on the card belongs to on the Storage page. */
    internal fun bucket(name: String): Bucket = when {
        name == TOOLS -> Bucket.TOOLS
        name == ART || ".zip." in name -> Bucket.SYSTEM
        else -> Bucket.GAME_DATA
    }

    /**
     * Steam's runtimes and installers of [clients], and the Windows components in [components], that have files on a card
     * that is gone. Each is complete for whoever downloaded it, so nothing would fetch single files again.
     */
    internal fun incomplete(clients: List<File>, components: File): List<File> =
        (clients.flatMap { File(it, "steamapps/common").listFiles { f -> f.name.startsWith(RUNTIME) || f.name == INSTALLERS }.orEmpty().asList() } +
            components.listFiles().orEmpty()).filter(CardFolders::real).filter { dir ->
            (below(dir, { false }, first = true) + CardPrograms.linksBelow(dir) { false }.found.take(1)).any { onCard(it)?.exists() == false }
        }

    /** Steam downloads what it has no record of again when a game needs it. */
    internal fun forget(download: File) {
        val steamapps = download.parentFile?.takeIf { it.name == "common" }?.parentFile
        steamapps?.listFiles { f -> f.name.startsWith("appmanifest_") && f.name.endsWith(".acf") }.orEmpty()
            .filter { installDir(it) == download.name }.forEach { it.delete() }
        FileUtils.delete(download)
    }

    private fun installDir(manifest: File): String? = runCatching {
        manifest.useLines { lines -> lines.map { it.split('"') }.firstOrNull { it.size >= 5 && it[1] == "installdir" }?.get(3) }
    }.getOrNull()

    private fun inCaches(folder: File): File? = CardFolders.link(folder)?.toFile()?.takeIf { it.isAbsolute && "/$FOLDER/" in it.invariantSeparatorsPath }

    private fun onCard(folder: File): File? = inCaches(folder) ?: CardPrograms.onCard(folder)

    fun offered(context: Context) = Kind.entries.filter { it != Kind.PROGRAMS || CardPrograms.offered(context) }

    /** Bytes of [kind] that are inside now. Walks the folders: not for the main thread. */
    fun inside(context: Context, kind: Kind): Long = folders(context, kind).sumOf(CardFolders::size)

    /** Moves the folders of [kind] to the card ([on]) or back, and returns the bytes moved. */
    fun apply(context: Context, kind: Kind, on: Boolean, cancelled: () -> Boolean = { false }, tidy: Boolean = true, onProgress: (Int) -> Unit = {}): Long = synchronized(CardFolders.lock) {
        if (ProtonExtras.heldBySave(context)) throw CardFolders.Held()
        val files = context.filesDir
        val programs = kind == Kind.PROGRAMS
        val card = if (programs) CardPrograms.card(context) else card(context)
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
            // A phone with one slot could never have both cards in
            if (programs && all.mapNotNull { onCard(it)?.parentFile }.toSet().any { !it.isDirectory }) throw CardFolders.OtherCard()
            if (programs && !CardPrograms.keepsTimes(card)) throw CardFolders.WrongFormat()
            val inside = all.filter { CardFolders.stopIf(cancelled); CardFolders.size(it) > 0 && (kind.kept || CardFolders.canMove(it)) }.map { it.relativeTo(files).path }
            if (programs && inside.isNotEmpty()) CardPrograms.starting(files, LinuxRuntime.rootDir(context), card)
            val places = if (programs) CardPrograms.freePlace(card) { CardPrograms.linksBelow(files, cancelled) } else { file -> place(card, file) }
            try {
                return@synchronized CardFolders.moveOut(files, inside, card, places, cancelled, counted)
            } finally {
                if (programs) CardPrograms.settled(files, LinuxRuntime.rootDir(context), all, true)
                if (kind == Kind.WINDOWS) clearImageCaches(prefixes(clients(context) + libraries(context)))
                if (tidy) tidy(context, cancelled)
            }
        }
        val others = if (programs) CardPrograms.linksBelow(files, cancelled) else null
        // One from before that leads nowhere must not hold the rest back. A card that is gone must.
        val led = others?.found.orEmpty().filter { link -> onCard(link)?.let { it.exists() || it.parentFile?.isDirectory != true } == true }
        val links = (all + led).mapNotNull { folder -> onCard(folder)?.let { folder.relativeTo(files).path to it } }.toMap()
        val brought = try {
            CardFolders.bringBack(files, links, cancelled, clears = others?.whole != false, counted)
        } finally {
            if (programs) CardPrograms.settled(files, LinuxRuntime.rootDir(context), all, false)
        }
        brought.also {
            if (!kind.files) all.forEach { File(it, STAND_IN).delete() }
            if (kind.kept) links.keys.map { File(files, it) }.filter(CardFolders::elf).forEach { it.setExecutable(true, false) }
        }
    }

    /** Wine makes its copies of large libraries, 60 to 160 MB in each prefix, again when a game starts. */
    internal fun clearImageCaches(prefixes: List<File>, now: Long = System.currentTimeMillis()) = prefixes
        .filter { File(it, "pfx/system.reg").lastModified() in 1 until now - UNPLAYED_MS }
        .flatMap { File(it, "pfx/.image-cache").listFiles().orEmpty().asList() }
        .filter { CardFolders.link(it) == null && it.isFile }.forEach { it.delete() }

    /** Removes what the card holds of games and prefixes that are gone. A folder that has a stand-in is still wanted. */
    internal fun prune(card: File, folders: List<File>, files: File, cancelled: () -> Boolean = { false }) {
        val used = folders.map { place(card, it.relativeTo(files).path) }.toSet()
        val shared = used.mapNotNull { it.parentFile }.toSet()
        card.listFiles().orEmpty().flatMap { if (it in shared) it.listFiles().orEmpty().toList() else listOf(it) }
            .filter { it !in used }.forEach { CardFolders.clear(it, cancelled) }
    }

    private fun tidy(context: Context, cancelled: () -> Boolean) {
        val others = Kind.entries.filter { it != Kind.PROGRAMS }
        card(context)?.takeIf { it.isDirectory }?.let { prune(it, others.flatMap { kind -> folders(context, kind) }, context.filesDir, cancelled) }
        CardPrograms.card(context)?.takeIf { it.isDirectory }?.let { CardPrograms.prune(it, context.filesDir, { CardPrograms.files(context, clients(context), moved = true) }, cancelled) }
        if (!ProtonExtras.heldBySave(context)) CardPrograms.tidyCode(LinuxRuntime.rootDir(context))
    }

    /** Before a session's programs start: every folder of the card is there, or an empty one inside stands in for it. */
    fun prepare(context: Context) = synchronized(CardFolders.lock) {
        val card = card(context)
        for (kind in Kind.entries) {
            val on = SessionPrefs.cacheOnCard(context, kind)
            if (kind.files) {
                // A repair of the runtime makes this one anew
                if (on && kind == Kind.PROGRAMS) CardPrograms.keepCode(LinuxRuntime.rootDir(context))
                if (on && !kind.kept) runCatching { dropDeadLinks(context, kind) }.onFailure { Log.w(TAG, "$kind: $it") }
            } else for (folder in folders(context, kind)) runCatching {
                CardFolders.settle(folder)
                if (onCard(folder)?.exists() == false) standIn(folder)
                else if (on && !ProtonExtras.heldBySave(context)) returnToCard(folder, card, context.filesDir)
            }.onFailure { Log.w(TAG, "$folder: $it") }
        }
    }

    /** Without the card its links go, or no new file could be written in their place. One link stands for all. */
    private fun dropDeadLinks(context: Context, kind: Kind) {
        val some = when (kind) {
            Kind.STEAM_ART -> clients(context).asSequence().map { File(it, "appcache/librarycache") }
            Kind.WINDOWS -> prefixes(clients(context) + libraries(context)).asSequence().map { File(it, "pfx/drive_c/windows") }
            else -> null
        }?.flatMap { below(it, first = true) } ?: folders(context, kind).asSequence()
        if (some.firstNotNullOfOrNull(::onCard)?.exists() != false) return
        folders(context, kind).filter { onCard(it) != null }.forEach { file ->
            Files.delete(file.toPath())
            // Proton copies its files into a prefix again when this record is missing
            if (kind == Kind.WINDOWS) File(file.path.substringBefore("/pfx/"), "config_info").delete()
        }
    }

    /** After a session: moves out what games that had no folder yet have made. */
    fun follow(context: Context) {
        val cancelled = { SessionState.running || makeWay }
        finishReturns(context, cancelled)
        ProtonOnCard.follow(context)
        if (CardFolders.root(context) == null) return
        val kinds = offered(context).filter { SessionPrefs.staysOnCard(context, it) }
        for (kind in kinds) if (!cancelled()) {
            runCatching {
                // The switch may have been turned off since: its own move had the lock first
                synchronized(CardFolders.lock) { if (SessionPrefs.staysOnCard(context, kind)) apply(context, kind, on = true, cancelled, tidy = false) }
            }.onFailure { Log.w(TAG, "$kind stays inside: $it") }
        }
        if (kinds.isNotEmpty() && !cancelled()) runCatching {
            synchronized(CardFolders.lock) { tidy(context, cancelled) }
        }.onFailure { Log.w(TAG, "tidy-up: $it") }
    }

    /** Everything that a switch can move. Null is Proton, which has its own ([ProtonOnCard]). */
    fun switches(context: Context) = listOf<Kind?>(null) + offered(context)

    /** Goes on with the switches that were turned off when that was cut short, or had to wait for a saved session. */
    private fun finishReturns(context: Context, cancelled: () -> Boolean) {
        if (CardFolders.root(context) == null) return
        for (kind in switches(context)) if (SessionPrefs.returning(context, kind) && !cancelled()) runCatching {
            synchronized(CardFolders.lock) {
                if (!SessionPrefs.returning(context, kind)) return@synchronized
                if (kind == null) ProtonOnCard.apply(context, on = false, cancelled) else apply(context, kind, on = false, cancelled)
                SessionPrefs.returned(context, kind)
            }
        }.onFailure { Log.w(TAG, "$kind stays on the card: $it") }
    }

    /** Turns every switch off while the app is being set up. Proton may be on the card by then. */
    fun leaveCard(context: Context) {
        SessionPrefs.returnAllFromCard(context)
        makeWay = true
        resumeReturns(context)
    }

    /** Goes on with what a move that the user asked for put off. */
    fun resumeReturns(context: Context) {
        val app = context.applicationContext
        if (switches(app).any { SessionPrefs.returning(app, it) }) Thread({
            synchronized(CardFolders.lock) { makeWay = false }
            finishReturns(app) { SessionState.running || makeWay }
        }, "card-returns").start()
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
