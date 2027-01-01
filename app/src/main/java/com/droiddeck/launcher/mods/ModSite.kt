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
    /** Set when the site rates the mod for mature content; the mod is marked with the site's rating. */
    val rated: Boolean = false,
    /** Set when the site itself hides the mod until adult content is asked for; it is listed only then. */
    val hidden: Boolean = false,
    /** Set when the author asks for downloads from the site itself rather than from other apps. */
    val siteOnly: Boolean = false,
)

data class SiteFile(
    val name: String, val url: String?, val size: Long, val detail: String = "",
    val md5: String? = null, val sha1: String? = null,
    /** Packages the file needs installed beside it, by name. */
    val needs: List<String> = emptyList(),
    /** The same packages as the site names them, for [ModSite.needed] to look up. */
    val deps: List<String> = emptyList(),
)

/** The orders a site's mod list can be read in. */
enum class ModSort { DOWNLOADS, NEWEST, UPDATED }

/** A choice that narrows a mod's files, such as Modrinth's mod loader; [values] as the site names them. */
data class FileFilter(val key: String, val values: List<String>)

/** What a mod's page shows: its files, the site's own description, and the choices that narrow the files. */
data class ModDetail(val files: List<SiteFile>, val about: String = "", val filters: List<FileFilter> = emptyList())

data class ModList(val mods: List<SiteMod>, val more: Boolean)

/** A mod site DroidDeck can browse without an API key or sign-in. */
interface ModSite {
    val key: String
    val name: String
    val home: String

    /** Fixed choices for a site that covers one game, shown in place of the user's installed games. */
    val fixed: List<SiteGame>? get() = null

    /** Whether a search keeps the order picked; GameBanana's search lists its best matches first whatever was picked. */
    val searchSorts: Boolean get() = true

    /** The site's page for the installed game called [name], or null when the site has none. */
    fun findGame(name: String): SiteGame?

    /** Games on the site whose names hold [query], so a game that isn't installed can be browsed too. */
    fun searchGames(query: String): List<SiteGame> = emptyList()

    /** One page of mods, from 0, in [sort] order or matching [query]; [nsfw] asks the site for the adult mods it leaves out by default. */
    fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean = false, sort: ModSort = ModSort.DOWNLOADS): ModList

    fun files(game: SiteGame, mod: SiteMod): List<SiteFile>

    /** The mod's files narrowed by [picked] (a [FileFilter.key] to one of its values), with the site's description where it gives one. */
    fun detail(game: SiteGame, mod: SiteMod, picked: Map<String, String> = emptyMap()): ModDetail = ModDetail(files(game, mod))

    /** Whether [needed] can fetch what a file needs. */
    val downloadsNeeds: Boolean get() = false

    /** The files [file] needs beside it that the site gives, each once, without [file] itself. */
    fun needed(file: SiteFile): List<SiteFile> = emptyList()

    /** Whether a downloaded file can go into a game folder by the Nexus Mods section's rules. */
    val installs: Boolean get() = true
}

object ModSites {
    val ALL: List<ModSite> = listOf(GameBananaSite, ThunderstoreSite, ModWorkshopSite, ModrinthSite)

    fun of(key: String): ModSite? = ALL.firstOrNull { it.key == key }

    /** The name of the site with [key], one of [ALL] or one the user added, for a record that outlives the site. */
    fun label(key: String): String = of(key)?.name ?: OwnSites.of(key)?.name ?: key.removePrefix(OwnSite.KEY_PREFIX)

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
            minOf(have.length, want.length) >= 8 && (have.contains(want) || want.contains(have)) && !sequel(name(it), installed)
        }
        return near.filter { want.endsWith(plain(name(it))) }.ifEmpty { near }.minByOrNull { kotlin.math.abs(plain(name(it)).length - want.length) }
    }

    private val ROMAN = Regex("x{0,3}(ix|iv|v?i{0,3})")

    /** A number, or a Roman numeral from II up: a lone "i" is too often the word "I". */
    private fun numeral(word: String): Boolean = word.isNotEmpty() && (word.all { it.isDigit() } || (word != "i" && ROMAN.matches(word)))

    private fun words(name: String): List<String> =
        name.lowercase().replace("&", "and").split(Regex("[^\\p{L}\\p{N}]+")).map(::plain).filter { it.isNotEmpty() }

    /**
     * Whether the shorter name, inside the longer one, is another numbered game: the longer goes on with a number where
     * the shorter ends ("Dark Souls" in "Dark Souls II: Scholar of the First Sin", "Civilization" in "Sid Meier's
     * Civilization VI"), or the numbers differ ("Dark Souls II" in "Dark Souls III", "Civilization V" in "Civilization VI").
     * A number before it is a series name and fine ("Skyrim Special Edition" in "The Elder Scrolls V: Skyrim Special Edition").
     */
    private fun sequel(a: String, b: String): Boolean {
        val (long, short) = if (plain(a).length >= plain(b).length) a to b else b to a
        val inner = plain(short)
        val parts = words(long)
        val text = parts.joinToString("")
        var at = text.indexOf(inner)
        if (at < 0) return false
        while (at >= 0) {
            if (!numberAfter(parts, at + inner.length)) return false
            at = text.indexOf(inner, at + 1)
        }
        return true
    }

    /** Whether the name made of [parts] has a number at [end], counted in letters and digits: the next word, or the rest of this one. */
    private fun numberAfter(parts: List<String>, end: Int): Boolean {
        var start = 0
        for ((i, part) in parts.withIndex()) {
            val stop = start + part.length
            if (end == stop) return parts.getOrNull(i + 1)?.let(::numeral) == true
            if (end < stop) return numeral(part) || numeral(part.substring(end - start))
            start = stop
        }
        return false
    }

    /** The games in [games] whose names hold [query], the closest names first. */
    fun named(query: String, games: List<SiteGame>, limit: Int = 30): List<SiteGame> {
        val want = plain(query)
        if (want.isEmpty()) return emptyList()
        return games.filter { plain(it.name).contains(want) }.sortedBy { plain(it.name).length - want.length }.take(limit)
    }
}

class SiteError(message: String) : IOException(message)

/** A download the user stopped. */
class Stopped : IOException("stopped")

/** A download larger than the free space where it goes, with room to spare. */
/** [need] is the download's size, or with [sized] false what was written before it would have used the spare room. */
class NoSpace(val need: Long, val free: Long, val sized: Boolean = true) : IOException("not enough free space")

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

    /** Free space kept beyond a download's own size, so a download never fills the card. */
    const val SPARE = 64L * 1024 * 1024

    internal var usable: (File) -> Long = { it.usableSpace }

    /** Throws [NoSpace] unless [dir] has room for [size] bytes and [SPARE] more. */
    fun room(dir: File, size: Long) {
        val free = usable(dir)
        // size + SPARE would overflow for a size near Long.MAX_VALUE, which a server can claim.
        if (size > 0 && size > free - SPARE) throw NoSpace(size, free)
    }

    /**
     * Saves [url] to [into], calling [progress] with the share done, or -1 while the size is unknown. With [page], the
     * download is sent as the page's web view would send it: its user agent, and the cookies the web view holds for each
     * address on the way, so a redirect to another site never carries the first site's sign-in. [stop] ends it with
     * [Stopped]; [opened] gets each connection, so stopping can close it rather than wait for the next read.
     */
    fun download(url: String, into: File, progress: (Float) -> Unit, page: PageSession? = null, stop: () -> Boolean = { false },
                 opened: (HttpURLConnection) -> Unit = {}) {
        var current = url
        var connection = open(current, page, read = 60_000).also(opened)
        // Stopping closes the connection, which makes a read waiting for the answer throw.
        fun status(c: HttpURLConnection): Int {
            if (stop()) throw Stopped()
            return runCatching { c.responseCode }.getOrElse { if (stop()) throw Stopped() else throw it }
        }
        try {
            var hops = 0
            while (page != null && status(connection) in REDIRECTS) {
                val code = status(connection)
                val next = connection.getHeaderField("Location")
                connection.disconnect()
                if (next == null || ++hops > 8) throw SiteError("${URL(current).host} answered $code")
                current = URL(URL(current), next).toString()
                if (URL(current).protocol !in setOf("http", "https")) throw SiteError("${URL(url).host} sent the download somewhere DroidDeck cannot follow")
                if (stop()) throw Stopped()
                connection = open(current, page, read = 60_000).also(opened)
            }
            val code = status(connection)
            if (code !in 200..299) throw SiteError("${URL(current).host} answered $code")
            val total = connection.contentLengthLong
            val dir = into.absoluteFile.parentFile
            dir?.let { room(it, total) }
            // Without a length the spare room is kept by counting what is written against the space there was.
            val free = if (total > 0 || dir == null) Long.MAX_VALUE else usable(dir)
            var done = 0L
            connection.inputStream.use { input ->
                into.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (stop()) throw Stopped()
                        val n = runCatching { input.read(buffer) }.getOrElse { if (stop()) throw Stopped() else throw it }
                        if (n < 0) break
                        if (done + n > free - SPARE) throw NoSpace(done + n, free, sized = false)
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

    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

    private fun open(url: String, page: PageSession? = null, read: Int = 30_000): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = read
        // HttpURLConnection would send the same cookies on to wherever a redirect leads, so a page's downloads follow
        // redirects one at a time.
        instanceFollowRedirects = page == null
        setRequestProperty("User-Agent", page?.agent ?: agent)
        page?.cookies?.invoke(url)?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Cookie", it) }
        page?.referer?.takeIf { URL(it).host == URL(url).host }?.let { setRequestProperty("Referer", it) }
    }
}

/** How a web view page sends requests: its user agent, its cookies for an address, and the page itself as the referer on its own site. */
class PageSession(val agent: String, val referer: String?, val cookies: (String) -> String?)
