package com.droiddeck.launcher.mods

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.R
import java.io.File
import java.net.HttpURLConnection

/**
 * Saves files from the mod sites to Download/DroidDeck/Mods. Downloads wait their turn and run one at a time.
 */
object ModDownloads {
    var busy by mutableStateOf<String?>(null)
        private set
    /** The address of [busy]. */
    var busyUrl by mutableStateOf<String?>(null)
        private set
    /** The folder [busy] goes to. */
    var busyDir by mutableStateOf<File?>(null)
        private set
    /** The share of [busy] done, or -1 while its size is unknown. */
    var progress by mutableFloatStateOf(-1f)
        private set
    var note by mutableStateOf<String?>(null)
        private set
    /** The folder the last download went to, while [note] says so. */
    var savedIn by mutableStateOf<File?>(null)
        private set
    /** The downloads waiting their turn, next first. */
    val waiting = mutableStateListOf<Waiting>()

    /** A download is its address and the folder it goes to, so a file asked for in two folders is two downloads. */
    data class Waiting(val url: String, val name: String, val dir: File)

    fun root(): File = ModsSettings.folder.value?.let(::File) ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DEFAULT)

    /** [root] as the tab shows it: the default as a path under Download, a folder the user picked as it is. */
    fun shownRoot(): File = ModsSettings.folder.value?.let(::File) ?: File("Download", DEFAULT)

    const val DEFAULT = "DroidDeck/Mods"

    fun folder(root: File, site: ModSite, game: SiteGame): File = File(root, safe(site.name) + "/" + safe(game.name))

    internal fun safe(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').ifEmpty { "Mod" }

    /**
     * Puts [file] in line for [game]'s folder. With [skipIfThere], a file of that name already in the folder is left as it
     * is, as for the packages a mod needs. [then] gets the saved file on the main thread. False when the file has no address
     * or is already waiting or downloading.
     */
    fun start(context: Context, site: ModSite, game: SiteGame, file: SiteFile, skipIfThere: Boolean = false, mod: SiteMod? = null, base: File = root(),
              then: ((Saved) -> Unit)? = null): Boolean = put(context, site, game, file, skipIfThere, mod, base, then) != null

    private fun put(context: Context, site: ModSite, game: SiteGame, file: SiteFile, skipIfThere: Boolean, mod: SiteMod?, base: File, then: ((Saved) -> Unit)? = null): Job? {
        val url = file.url ?: return null
        val dir = folder(base, site, game)
        val there = if (skipIfThere) File(dir, safe(file.name)) else null
        val from = From(site.key, site.installs, game, mod?.id ?: file.name, mod?.name ?: file.name)
        return enqueue(context, Job(url, file.name, dir, there, from, then) { app, job, progress -> save(app, url, dir, file, progress, job) })
    }

    /**
     * Puts [file] in line, then each package it needs that its folder lacks, all under the download folder set when
     * this started. The lookup goes on when the user leaves the mod's page; when it fails, [note] says so beside the
     * file's own result. When [file] is taken out of line or stopped before the lookup answers, the packages are not put
     * in line.
     */
    fun startWithNeeds(context: Context, site: ModSite, game: SiteGame, file: SiteFile, mod: SiteMod? = null) {
        val base = root()
        val parent = put(context, site, game, file, false, mod, base)
        val app = context.applicationContext
        Thread({
            val needed = runCatching { site.needed(file) }
            main.post {
                if (parent != null && (parent.stopped || parent.dropped)) return@post
                needed.onSuccess { list -> list.forEach { start(app, site, game, it, skipIfThere = true, base = base) } }
                    .onFailure { e -> needsFailed(parent, app.getString(R.string.mods_needs_failed, site.name, file.name, e.message ?: e.javaClass.simpleName)) }
            }
        }, "mod-download-needs").start()
    }

    /** Shows [text] where the last download's result goes. */
    fun tell(text: String) {
        note = text
        savedIn = null
        shownFor = null
        saved = null
    }

    /** The download whose result [note] shows. */
    private var shownFor: Job? = null

    // Shown with the file's own result, which comes later while the file still downloads, so that result cannot hide it.
    // When another download's result is shown, the text (which names the file) goes beside it, keeping its folder.
    private fun needsFailed(parent: Job?, text: String) {
        when {
            parent != null && !parent.done -> parent.needsFailed = text
            shownFor != null && note != null -> note = "$note $text"
            else -> tell(text)
        }
    }

    /** Where a download came from: [site]'s key, its mod [mod] named [modName], for [game]. */
    data class From(val site: String, val installs: Boolean, val game: SiteGame, val mod: String, val modName: String)

    /**
     * The file the last download saved, or found already there, with where it came from. [name] is the file's name on
     * its site; [file]'s can differ, as `mod (2).zip` when an earlier `mod.zip` is in the folder. [url] tells it from the
     * mod's other files, which can share its name.
     */
    data class Saved(val file: File, val from: From, val name: String, val url: String = "")

    var saved by mutableStateOf<Saved?>(null)
        internal set

    /** Stops the download running now, or only when it is [url]'s into [dir]; the next one in line starts. */
    fun cancel(url: String? = null, dir: File? = null) {
        val job = synchronized(lock) { current?.takeIf { url == null || it.isFor(url, dir) } } ?: return
        job.stopped = true
        job.connection?.let { c -> Thread({ c.disconnect() }, "mod-download-stop").start() }
    }

    /** Takes the download of [url] into [dir] out of the line before it starts. */
    fun drop(url: String, dir: File) {
        synchronized(lock) { queue.filter { it.isFor(url, dir) }.forEach { it.dropped = true; queue.remove(it) } }
        waiting.removeAll { it.url == url && it.dir == dir }
    }

    /** Drops every download waiting; the one running goes on. */
    fun dropAll() {
        synchronized(lock) { queue.forEach { it.dropped = true }; queue.clear() }
        waiting.clear()
    }

    internal class Job(val url: String, val name: String, val dir: File, val there: File?, val from: From?, val then: ((Saved) -> Unit)? = null, val work: (Context, Job, (Float) -> Unit) -> File) {
        @Volatile var stopped = false
        @Volatile var dropped = false
        @Volatile var connection: HttpURLConnection? = null
        /** Set on the main thread once its result is shown. */
        var done = false
        /** Why the packages it needs could not be looked up, shown with its result. */
        var needsFailed: String? = null

        fun isFor(url: String, dir: File?) = this.url == url && this.dir == dir
    }

    private val lock = Any()
    private val queue = ArrayDeque<Job>()
    private var current: Job? = null
    private val main = Handler(Looper.getMainLooper())

    private fun enqueue(context: Context, job: Job): Job? {
        val app = context.applicationContext
        val first = synchronized(lock) {
            if (current?.isFor(job.url, job.dir) == true || queue.any { it.isFor(job.url, job.dir) }) return null
            if (current == null) current = job else queue.addLast(job)
            current === job
        }
        if (first) {
            begin(job)
            launch(app, job)
        } else {
            waiting.add(Waiting(job.url, job.name, job.dir))
        }
        return job
    }

    private fun begin(job: Job) {
        busy = job.name
        busyUrl = job.url
        busyDir = job.dir
        progress = -1f
        note = null
        savedIn = null
        shownFor = null
        saved = null
    }

    private fun launch(app: Context, job: Job) {
        Thread({
            val result = run(app, job)
            main.post { finish(app, job, result) }
        }, "mod-download").start()
    }

    // The line moves on the main thread, where downloads are put in line and taken out, so neither can fall between
    // one download ending and the next one starting.
    private fun finish(app: Context, done: Job, result: Result<File?>) {
        show(app, done, result)
        done.done = true
        val next = synchronized(lock) { queue.removeFirstOrNull().also { current = it } }
        if (next == null) {
            busy = null
            busyUrl = null
            busyDir = null
            return
        }
        waiting.removeAll { it.url == next.url && it.dir == next.dir }
        busy = next.name
        busyUrl = next.url
        busyDir = next.dir
        progress = -1f
        launch(app, next)
    }

    private fun run(app: Context, job: Job): Result<File?> {
        if (job.there?.exists() == true) return Result.success(null)
        var shown = Int.MIN_VALUE
        return runCatching {
            job.work(app, job) { p ->
                // The download reports every 64 KiB; the bar only moves by whole percents.
                val percent = if (p < 0f) -1 else (p * 100).toInt()
                if (percent != shown) {
                    shown = percent
                    main.post { if (busy == job.name) progress = p }
                }
            }
        }
    }

    private fun show(app: Context, job: Job, result: Result<File?>) {
        result.fold(
            { file ->
                note = if (file == null) app.getString(R.string.mods_already_there, job.name) else app.getString(R.string.mods_saved, job.name, file.parent.orEmpty())
                savedIn = file?.parentFile ?: job.there?.parentFile
                saved = (file ?: job.there)?.let { f -> job.from?.let { Saved(f, it, job.name, job.url) } }
            },
            { e ->
                savedIn = null
                saved = null
                note = when (e) {
                    is Damaged -> app.getString(R.string.mods_damaged, job.name)
                    is Stopped -> app.getString(R.string.mods_stopped, job.name)
                    is NoSpace -> if (e.sized) app.getString(R.string.mods_no_space, job.name, Formatter.formatShortFileSize(app, e.need), Formatter.formatShortFileSize(app, e.free))
                        else app.getString(R.string.mods_no_space_unsized, job.name, Formatter.formatShortFileSize(app, e.free))
                    else -> app.getString(R.string.mods_failed, job.name, e.message ?: e.javaClass.simpleName)
                }
            },
        )
        job.needsFailed?.let { note = "$note $it" }
        shownFor = job
        saved?.let { job.then?.invoke(it) }
    }

    class Damaged : Exception()

    /**
     * Downloads into a hidden file in [dir] and renames it once complete and checked, so a broken download never
     * takes a finished file's name. A name already taken gets a number, as a browser does, rather than replacing it.
     */
    internal fun save(context: Context, url: String, dir: File, file: SiteFile, progress: (Float) -> Unit, job: Job? = null): File {
        if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException(context.getString(R.string.mods_no_folder, dir.path))
        ModHttp.room(dir, file.size)
        val part = File(dir, PART)
        try {
            ModHttp.download(url, part, progress, stop = { job?.stopped == true }, opened = { job?.connection = it })
            val md5 = file.md5
            if (md5 != null && !ModHttp.digest(part, "MD5").equals(md5, true)) throw Damaged()
            if (job?.stopped == true) throw Stopped()
            val out = free(dir, safe(file.name))
            if (!part.renameTo(out)) throw java.io.IOException(context.getString(R.string.mods_not_saved, out.path))
            return out
        } finally {
            part.delete()
        }
    }

    internal const val PART = ".droiddeck-download.part"

    /** [name] in [dir], or "name (2).ext" and so on when it is taken. */
    internal fun free(dir: File, name: String): File {
        File(dir, name).takeUnless { it.exists() }?.let { return it }
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val (base, ext) = name.substring(0, dot) to name.substring(dot)
        return generateSequence(2) { it + 1 }.map { File(dir, "$base ($it)$ext") }.first { !it.exists() }
    }
}
