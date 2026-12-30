package com.droiddeck.launcher.mods

import org.json.JSONArray
import org.json.JSONObject

/** Thunderstore, which needs no key to list or download packages. Each game is a community. */
object ThunderstoreSite : ModSite {
    override val key = "thunderstore"
    override val name = "Thunderstore"
    override val home = "https://thunderstore.io"
    @Volatile private var communities: List<SiteGame>? = null

    override fun findGame(name: String): SiteGame? = ModSites.match(name, communities()) { it.name }

    // The documented v1 listing returns a game's whole catalogue in one answer, hundreds of megabytes for the
    // largest games, so browsing uses the paged listing thunderstore.io's own pages load.
    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean): ModList = parseMods(game, ModHttp.get(listing(game, query, page, nsfw)))

    /** The listing leaves NSFW packages out unless `nsfw` is sent. */
    internal fun listing(game: SiteGame, query: String, page: Int, nsfw: Boolean): String =
        "$home/api/cyberstorm/listing/${game.id}/?page=${page + 1}&ordering=most-downloaded&q=${ModHttp.q(query)}" + if (nsfw) "&nsfw=true" else ""

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = parseFiles(ModHttp.get("$home/api/experimental/package/${mod.id}/"))

    private fun communities(): List<SiteGame> {
        communities?.let { return it }
        val all = mutableListOf<SiteGame>()
        var next: String? = "$home/api/experimental/community/"
        while (next != null) {
            val (page, link) = parseCommunities(ModHttp.get(next))
            all += page
            next = link
        }
        return all.also { communities = it }
    }

    internal fun parseCommunities(text: String): Pair<List<SiteGame>, String?> {
        val json = JSONObject(text)
        val list = json.optJSONArray("results") ?: JSONArray()
        val games = (0 until list.length()).map { list.getJSONObject(it) }.map { SiteGame(it.getString("identifier"), it.getString("name")) }
        val next = json.optJSONObject("pagination")?.optString("next_link")?.takeIf { it.startsWith("https://") }
        return games to next
    }

    internal fun parseMods(game: SiteGame, text: String): ModList {
        val json = JSONObject(text)
        val list = json.optJSONArray("results") ?: JSONArray()
        val mods = (0 until list.length()).map { list.getJSONObject(it) }.map { p ->
            val namespace = p.getString("namespace")
            val name = p.getString("name")
            SiteMod(
                "$namespace/$name", name.replace('_', ' '), namespace, p.optString("description"), p.optString("icon_url").ifEmpty { null },
                p.optLong("download_count"), "$home/c/${game.id}/p/$namespace/$name/", rated = p.optBoolean("is_nsfw"), hidden = p.optBoolean("is_nsfw"),
            )
        }
        return ModList(mods, json.optString("next").startsWith("https://"))
    }

    internal fun parseFiles(text: String): List<SiteFile> {
        val latest = JSONObject(text).optJSONObject("latest") ?: return emptyList()
        val deps = latest.optJSONArray("dependencies") ?: JSONArray()
        val needs = (0 until deps.length()).map { deps.getString(it) }
            .map { it.split('-').let { parts -> if (parts.size >= 2) parts[parts.size - 2].replace('_', ' ') else it } }
        return listOf(SiteFile(latest.getString("full_name") + ".zip", latest.optString("download_url").takeIf { it.startsWith("https://") }, 0,
            latest.optString("version_number"), needs = needs))
    }
}
