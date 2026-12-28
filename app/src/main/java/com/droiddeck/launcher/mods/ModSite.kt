package com.droiddeck.launcher.mods

import com.droiddeck.launcher.BuildConfig
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** A game, or for a single-game site a kind of content, that a site lists mods for. */
data class SiteGame(val id: String, val name: String)

data class SiteMod(
    val id: String, val name: String, val author: String, val summary: String, val image: String?, val downloads: Long, val page: String,
    /** Set when the site rates the mod for mature content; its picture and summary stay hidden. */
    val rated: Boolean = false,
    /** Set when the author asks for downloads from the site itself rather than from other apps. */
    val siteOnly: Boolean = false,
)

data class SiteFile(
    val name: String, val url: String?, val size: Long, val detail: String = "",
    val md5: String? = null, val sha1: String? = null,
    /** Packages the file needs installed beside it, by name. */
    val needs: List<String> = emptyList(),
)

data class ModList(val mods: List<SiteMod>, val more: Boolean)

/** A mod site DroidDeck can browse without an API key or sign-in. */
interface ModSite {
    val key: String
    val name: String
    val home: String

    /** Fixed choices for a site that covers one game, shown in place of the user's installed games. */
    val fixed: List<SiteGame>? get() = null

    /** The site's page for the installed game called [name], or null when the site has none. */
    fun findGame(name: String): SiteGame?

    /** One page of mods, from 0, most downloaded first, or matching [query]. */
    fun mods(game: SiteGame, query: String, page: Int): ModList

    fun files(game: SiteGame, mod: SiteMod): List<SiteFile>
}

object ModSites {
    val ALL: List<ModSite> = listOf(GameBananaSite, ThunderstoreSite, ModWorkshopSite, ModrinthSite)

    fun of(key: String): ModSite? = ALL.firstOrNull { it.key == key }

    /** A game name reduced to letters and digits, so "Lethal Company™" and "lethal company" match. */
    fun plain(name: String): String = name.lowercase().replace("&", "and").filter { it.isLetterOrDigit() }

    /** The best of [candidates] for the installed game [installed]: the same name, else one name inside the other. */
    fun <T> match(installed: String, candidates: List<T>, name: (T) -> String): T? {
        val want = plain(installed)
        if (want.isEmpty()) return null
        candidates.firstOrNull { plain(name(it)) == want }?.let { return it }
        // Steam often puts a series name first ("The Elder Scrolls V: Skyrim Special Edition"), so a site name that ends
        // Steam's beats one that starts it ("The Elder Scrolls V: Skyrim" is another game). Short names would match too much.
        val near = candidates.filter {
            val have = plain(name(it))
            minOf(have.length, want.length) >= 8 && (have.contains(want) || want.contains(have))
        }
        return near.filter { want.endsWith(plain(name(it))) }.ifEmpty { near }.minByOrNull { kotlin.math.abs(plain(name(it)).length - want.length) }
    }
}

class SiteError(message: String) : IOException(message)

internal object ModHttp {
    // Modrinth blocks clients that name only their HTTP library, and the others ask apps to identify themselves.
    val agent = "DroidDeck/${BuildConfig.VERSION_NAME} (+https://github.com/Droid-Deck/DroidDeck)"

    fun q(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun get(url: String): String {
        val connection = open(url)
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw SiteError("${URL(url).host} answered $code")
            return connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }

    /** Saves [url] to [into], calling [progress] with the share done, or -1 while the size is unknown. */
    fun download(url: String, into: File, progress: (Float) -> Unit) {
        val connection = open(url)
        connection.readTimeout = 60_000
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw SiteError("${URL(url).host} answered $code")
            val total = connection.contentLengthLong
            var done = 0L
            connection.inputStream.use { input ->
                into.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        progress(if (total > 0) done.toFloat() / total else -1f)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    fun digest(file: File, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", agent)
    }
}
