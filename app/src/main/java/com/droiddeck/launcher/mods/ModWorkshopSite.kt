package com.droiddeck.launcher.mods

import org.json.JSONArray
import org.json.JSONObject

/**
 * ModWorkshop's read-only API, which needs no key. Its rules allow open-source, community-led mod managers and
 * downloaders, and ask apps not to send it too many requests.
 */
object ModWorkshopSite : ModSite {
    override val key = "modworkshop"
    override val name = "ModWorkshop"
    override val home = "https://modworkshop.net"
    private const val API = "https://api.modworkshop.net"
    private const val STORAGE = "https://storage.modworkshop.net"
    private const val PER_PAGE = 20
    private const val GAMES_PER_PAGE = 50
    private const val FILES_PER_PAGE = 50
    private const val FILE_PAGES = 20
    @Volatile private var games: List<SiteGame>? = null

    // The site lists about 70 games, so the whole list is fetched once rather than searched for each installed game.
    override fun findGame(name: String): SiteGame? = ModSites.match(name, games()) { it.name }

    override fun searchGames(query: String): List<SiteGame> = ModSites.named(query, games())

    private fun games(): List<SiteGame> {
        games?.let { return it }
        val all = mutableListOf<SiteGame>()
        var page = 1
        while (true) {
            val text = ModHttp.get("$API/games?limit=$GAMES_PER_PAGE&page=$page")
            all += parseGames(text)
            if (!hasMore(JSONObject(text))) break
            page++
        }
        return all.also { games = it }
    }

    internal fun hasMore(json: JSONObject): Boolean = json.optJSONObject("meta")?.let { it.optInt("current_page") < it.optInt("last_page") } ?: false

    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort): ModList =
        parseMods(ModHttp.get("$API/games/${game.id}/mods?limit=$PER_PAGE&page=${page + 1}&sort=${sortName(sort)}" +
            if (query.isBlank()) "" else "&query=${ModHttp.q(query.take(150))}"))

    internal fun sortName(sort: ModSort): String = when (sort) {
        ModSort.DOWNLOADS -> "downloads"
        ModSort.NEWEST -> "published_at"
        ModSort.UPDATED -> "bumped_at"
    }

    // A mod's files come 20 to a page unless a limit is sent, and the site caps it at 100.
    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> {
        if (mod.siteOnly) return emptyList()
        val all = mutableListOf<SiteFile>()
        for (page in 1..FILE_PAGES) {
            val text = ModHttp.get("$API/mods/${mod.id}/files?limit=$FILES_PER_PAGE&page=$page")
            all += parseFiles(text)
            if (!hasMore(JSONObject(text))) break
        }
        return all
    }

    internal fun parseGames(text: String): List<SiteGame> = data(JSONObject(text)).map { SiteGame(it.getLong("id").toString(), it.getString("name")) }

    internal fun parseMods(text: String): ModList {
        val json = JSONObject(text)
        val mods = data(json).map { m ->
            val thumb = m.optJSONObject("thumbnail")?.optString("file")?.ifEmpty { null }
            SiteMod(
                m.getLong("id").toString(), m.getString("name"), m.optJSONObject("user")?.optString("name").orEmpty(), m.optString("short_desc"),
                thumb?.let { "$STORAGE/mods/images/thumbnail_$it" }, m.optLong("downloads"), "$home/mod/${m.getLong("id")}",
                siteOnly = m.optBoolean("disable_mod_managers") || !m.optBoolean("has_download", true),
            )
        }
        return ModList(mods, hasMore(json))
    }

    internal fun parseFiles(text: String): List<SiteFile> = data(JSONObject(text)).map { f ->
        val url = f.optString("download_url").takeIf { it.startsWith("https://") }
        val named = url?.let { android.net.Uri.parse(it).getQueryParameter("filename") }
        val type = f.optString("type")
        SiteFile(
            named ?: (f.getString("name") + if (type.isEmpty()) "" else ".$type"), url, f.optLong("size"),
            listOf(f.optString("version"), f.optString("desc")).filter { it.isNotBlank() }.joinToString(" · "),
        )
    }

    private fun data(json: JSONObject): List<JSONObject> {
        val list = json.optJSONArray("data") ?: JSONArray()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }
    }
}
