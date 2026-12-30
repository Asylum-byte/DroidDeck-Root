package com.droiddeck.launcher.mods

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.R
import java.io.File

/** Saves files from the mod sites, and from the user's own sites, to Download/DroidDeck/Mods, one at a time. Installing them into a game is left to the user. */
object ModDownloads {
    var busy by mutableStateOf<String?>(null)
        private set
    /** The share of [busy] done, or -1 while its size is unknown. */
    var progress by mutableFloatStateOf(-1f)
        private set
    var note by mutableStateOf<String?>(null)

    fun root(): File = ModsSettings.folder.value?.let(::File) ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DEFAULT)

    /** [root] as the tab shows it: the default as a path under Download, a folder the user picked as it is. */
    fun shownRoot(): File = ModsSettings.folder.value?.let(::File) ?: File("Download", DEFAULT)

    const val DEFAULT = "DroidDeck/Mods"

    fun folder(root: File, site: ModSite, game: SiteGame): File = File(root, safe(site.name) + "/" + safe(game.name))

    internal fun safe(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').ifEmpty { "Mod" }

    fun start(context: Context, site: ModSite, game: SiteGame, file: SiteFile): Boolean {
        val url = file.url ?: return false
        return run(context, file.name) { app, progress -> save(app, url, folder(root(), site, game), file, progress) }
    }

    /** Saves a file that a page of the user's own [site] offered, signed in as the page is. */
    fun startFromPage(context: Context, site: OwnSite, url: String, name: String, page: PageSession): Boolean =
        run(context, name) { app, progress -> save(app, url, OwnSites.folder(root(), site), SiteFile(name, url, 0), progress, page) }

    private fun run(context: Context, name: String, work: (Context, (Float) -> Unit) -> File): Boolean {
        if (busy != null) return false
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        busy = name
        progress = -1f
        note = null
        Thread({
            var shown = Int.MIN_VALUE
            val result = runCatching {
                work(app) { p ->
                    // The download reports every 64 KiB; the bar only moves by whole percents.
                    val percent = if (p < 0f) -1 else (p * 100).toInt()
                    if (percent != shown) {
                        shown = percent
                        main.post { progress = p }
                    }
                }
            }
            main.post {
                busy = null
                note = result.fold(
                    { app.getString(R.string.mods_saved, name, it.parent.orEmpty()) },
                    { e -> if (e is Damaged) app.getString(R.string.mods_damaged, name) else app.getString(R.string.mods_failed, name, e.message ?: e.javaClass.simpleName) },
                )
            }
        }, "mod-download").start()
        return true
    }

    class Damaged : Exception()

    /**
     * Downloads into a hidden file in [dir] and renames it once complete and checked, so a broken download never
     * takes a finished file's name. A name already taken gets a number, as a browser does, rather than replacing it.
     */
    internal fun save(context: Context, url: String, dir: File, file: SiteFile, progress: (Float) -> Unit, page: PageSession? = null): File {
        if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException(context.getString(R.string.mods_no_folder, dir.path))
        val part = File(dir, PART)
        try {
            ModHttp.download(url, part, progress, page)
            val md5 = file.md5
            val sha1 = file.sha1
            if ((md5 != null && !ModHttp.digest(part, "MD5").equals(md5, true)) || (sha1 != null && !ModHttp.digest(part, "SHA-1").equals(sha1, true))) throw Damaged()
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
