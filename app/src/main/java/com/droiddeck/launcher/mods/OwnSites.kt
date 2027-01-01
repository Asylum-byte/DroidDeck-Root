package com.droiddeck.launcher.mods

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

/**
 * A mod site the user added. It opens in a web view, where the user signs in and downloads files themselves. [nsfw] sites
 * show only with adult content on. [before] holds the addresses it had before an edit, whose cookies Remove also expires
 * where the web view has no profiles.
 */
data class OwnSite(val id: String, val name: String, val home: String, val nsfw: Boolean = false, val before: List<String> = emptyList()) {
    val key: String get() = KEY_PREFIX + id

    companion object {
        const val KEY_PREFIX = "site:"
    }
}

/** The user's own mod sites, kept in the app's preferences. */
object OwnSites {
    /** Sites the NSFW page of the add form can fill in. None is added until the user adds it. */
    val NSFW_PRESETS = listOf(OwnSite("loverslab", "LoversLab", "https://www.loverslab.com/", nsfw = true))

    private val nsfwHosts = NSFW_PRESETS.map { host(it.home).removePrefix("www.") }.toSet()

    /** Whether [address] is a site DroidDeck knows to be NSFW, whichever page it was added from. */
    fun knownNsfw(address: String): Boolean = host(address).removePrefix("www.") in nsfwHosts

    /** The sites the tab shows: NSFW ones only when [nsfw] is on. */
    fun shown(nsfw: Boolean): List<OwnSite> = list.filter { nsfw || !it.nsfw }

    val list = mutableStateListOf<OwnSite>()
    private var loaded = false

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("mod_sites", Context.MODE_PRIVATE)

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        list.clear()
        list.addAll(decode(prefs(context).getString("sites", null)))
        runCatching { SiteProfiles.retry(context) }
    }

    /** Puts [sites] in place of the saved list without reading or writing preferences, for previews and tests. */
    internal fun use(sites: List<OwnSite>) {
        loaded = true
        list.clear()
        list.addAll(sites)
    }

    /** The site already added for the host of [typed], with or without "www.", if any. */
    fun saved(typed: String): OwnSite? {
        val host = siteHost(address(typed) ?: return null)
        return list.firstOrNull { siteHost(it.home) == host }
    }

    private fun siteHost(address: String): String = host(address).removePrefix("www.")

    /** Whether [a] and [b] are the same site, with or without "www.". */
    internal fun sameSite(a: String, b: String): Boolean = siteHost(a) == siteHost(b)

    /**
     * Adds the site at [typed], or returns the one already added for the same host. That one becomes NSFW when it is
     * added again from the NSFW page, and an NSFW one stays NSFW. Null when [typed] is not a web address.
     */
    fun add(context: Context, name: String, typed: String, nsfw: Boolean = false): OwnSite? {
        val home = address(typed) ?: return null
        val host = host(home)
        saved(home)?.let { old ->
            if (!nsfw || old.nsfw) return old
            val marked = old.copy(nsfw = true)
            list[list.indexOf(old)] = marked
            save(context)
            return marked
        }
        val label = name.trim().take(NAME_MAX).ifEmpty { host.removePrefix("www.") }
        val site = OwnSite(newId(label, SiteProfiles.pending(context) + given(context)), label, home, nsfw || knownNsfw(home))
        list.add(site)
        prefs(context).edit().putStringSet(GIVEN, given(context) + site.id).apply()
        save(context)
        return site
    }

    /** Removes [site] and signs out of it, deleting what its pages stored. */
    fun remove(context: Context, site: OwnSite) {
        list.removeAll { it.id == site.id }
        prefs(context).edit().putStringSet(GIVEN, given(context) + site.id).apply()
        save(context)
        runCatching { SiteProfiles.forget(context, site, list.map { it.home }) }
    }

    enum class Problem { BAD_ADDRESS, TAKEN, NSFW_OFF }

    /** Why [typed] cannot be [site]'s address, or null when it can; [nsfwShown] is whether NSFW sites may be added. */
    fun problem(site: OwnSite, typed: String, nsfwShown: Boolean): Problem? {
        val home = address(typed) ?: return Problem.BAD_ADDRESS
        if (list.any { it.id != site.id && siteHost(it.home) == siteHost(home) }) return Problem.TAKEN
        if (!nsfwShown && !site.nsfw && knownNsfw(home)) return Problem.NSFW_OFF
        return null
    }

    /**
     * Gives [site] the name [name] and the address [typed]. It keeps its id, and with it its sign-in; an NSFW site stays
     * NSFW, and a known NSFW address makes it NSFW. Null when [problem] objects.
     */
    fun edit(context: Context, site: OwnSite, name: String, typed: String, nsfwShown: Boolean): OwnSite? {
        if (problem(site, typed, nsfwShown) != null) return null
        val home = address(typed) ?: return null
        val index = list.indexOfFirst { it.id == site.id }.takeIf { it >= 0 } ?: return null
        val label = name.trim().take(NAME_MAX).ifEmpty { host(home).removePrefix("www.") }
        val before = if (home == site.home) site.before else (site.before + site.home).distinct() - home
        val edited = site.copy(name = label, home = home, nsfw = site.nsfw || knownNsfw(home), before = before)
        list[index] = edited
        save(context)
        return edited
    }

    /** Whether [a] and [b] are on the same host, so a page of one can stay open for the other. */
    fun sameHost(a: String, b: String): Boolean = host(a) == host(b)

    fun of(key: String?): OwnSite? = list.firstOrNull { it.key == key }

    const val NAME_MAX = 40

    /**
     * [typed] as an address the web view opens: https:// is added when no scheme is given, and http:// becomes https://
     * because DroidDeck's network settings allow plain http only to the device itself. Other schemes do not pass.
     */
    fun address(typed: String): String? {
        val text = typed.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val full = when {
            Regex("^http://", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "https://" + text.substring(7)
            Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(text) -> text
            else -> "https://$text"
        }
        val uri = runCatching { URI(full) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        val host = uri.host ?: return null
        if ('.' !in host.trim('.')) return null
        return uri.toString()
    }

    /** Where files downloaded from [site] go, under [root]. */
    fun folder(root: File, site: OwnSite): File = File(root, ModDownloads.safe(site.name))

    // A name may end in the DNS root's dot ("loverslab.com."), which names the same host.
    private fun host(address: String): String = runCatching { URI(address).host.lowercase().removeSuffix(".") }.getOrDefault(address)

    /** An id no saved site has, nor any site had before or a removed one whose sign-in is still being deleted ([taken]). */
    private fun newId(name: String, taken: Set<String>): String {
        val base = ModSites.plain(name).take(24).ifEmpty { "site" }
        val free = { id: String -> id !in taken && list.none { it.id == id } }
        if (free(base)) return base
        return generateSequence(2) { it + 1 }.map { "$base$it" }.first(free)
    }

    /** Every id a site was given. No later site takes one, so what is kept under a removed site's id stays its own. */
    private fun given(context: Context): Set<String> = prefs(context).getStringSet(GIVEN, null).orEmpty()

    private const val GIVEN = "ids_given"

    private fun save(context: Context) {
        prefs(context).edit().putString("sites", encode(list)).apply()
    }

    internal fun encode(sites: List<OwnSite>): String = JSONArray().apply {
        for (s in sites) put(JSONObject().put("id", s.id).put("name", s.name).put("home", s.home).put("nsfw", s.nsfw)
            .apply { if (s.before.isNotEmpty()) put("before", JSONArray(s.before)) })
    }.toString()

    /** The saved list, leaving out any entry that is damaged or no longer a web address. */
    internal fun decode(json: String?): List<OwnSite> {
        val array = runCatching { JSONArray(json ?: return emptyList()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").ifEmpty { null } ?: return@mapNotNull null
            val home = address(o.optString("home")) ?: return@mapNotNull null
            val before = o.optJSONArray("before")?.let { a -> (0 until a.length()).mapNotNull { address(a.optString(it)) } }.orEmpty()
            OwnSite(id, o.optString("name").ifEmpty { id }, home, o.optBoolean("nsfw") || knownNsfw(home), before)
        }.distinctBy { it.id }
    }
}
