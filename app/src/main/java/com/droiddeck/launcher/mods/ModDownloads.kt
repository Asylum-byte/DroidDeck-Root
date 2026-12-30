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

    fun root(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DroidDeck/Mods")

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
            val result = runCatching { work(app) { p -> main.post { progress = p } } }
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

    /** Downloads to the cache first, so a broken or unchecked download never lands beside finished ones. */
    internal fun save(context: Context, url: String, dir: File, file: SiteFile, progress: (Float) -> Unit, page: PageSession? = null): File {
        val part = File(context.cacheDir, "mod-download.part")
        try {
            ModHttp.download(url, part, progress, page)
            val md5 = file.md5
            val sha1 = file.sha1
            if ((md5 != null && !ModHttp.digest(part, "MD5").equals(md5, true)) || (sha1 != null && !ModHttp.digest(part, "SHA-1").equals(sha1, true))) throw Damaged()
            if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException(context.getString(R.string.mods_no_folder, dir.path))
            val out = File(dir, safe(file.name))
            part.copyTo(out, overwrite = true)
            return out
        } finally {
            part.delete()
        }
    }
}
