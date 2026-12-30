package com.droiddeck.launcher.mods

import org.json.JSONArray
import org.json.JSONObject

/** Modrinth, which hosts content for Minecraft: Java Edition and needs no token to read or download. */
object ModrinthSite : ModSite {
    override val key = "modrinth"
    override val name = "Modrinth"
    override val home = "https://modrinth.com"
    private const val API = "https://api.modrinth.com/v2"
    private const val PER_PAGE = 20
    private const val VERSIONS = 10

    override val fixed = listOf(SiteGame("mod", "Mods"), SiteGame("modpack", "Modpacks"), SiteGame("resourcepack", "Resource packs"), SiteGame("shader", "Shaders"))

    override fun findGame(name: String): SiteGame? = null

    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean): ModList {
        val facets = ModHttp.q("[[\"project_type:${game.id}\"]]")
        return parseMods(game, ModHttp.get("$API/search?limit=$PER_PAGE&offset=${page * PER_PAGE}&index=downloads&facets=$facets&query=${ModHttp.q(query)}"))
    }

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = parseFiles(ModHttp.get("$API/project/${mod.id}/version"))

    internal fun parseMods(game: SiteGame, text: String): ModList {
        val json = JSONObject(text)
        val hits = json.optJSONArray("hits") ?: JSONArray()
        val mods = (0 until hits.length()).map { hits.getJSONObject(it) }.map { h ->
            SiteMod(
                h.getString("project_id"), h.getString("title"), h.optString("author"), h.optString("description"), h.optString("icon_url").ifEmpty { null },
                h.optLong("downloads"), "$home/${game.id}/${h.optString("slug", h.getString("project_id"))}",
            )
        }
        val seen = json.optInt("offset") + hits.length()
        return ModList(mods, seen < json.optInt("total_hits"))
    }

    /** The primary file of each of the newest versions, which say the Minecraft versions and loaders they are for. */
    internal fun parseFiles(text: String): List<SiteFile> {
        val versions = JSONArray(text)
        return (0 until minOf(versions.length(), VERSIONS)).map { versions.getJSONObject(it) }.mapNotNull { v ->
            val files = v.optJSONArray("files") ?: return@mapNotNull null
            val all = (0 until files.length()).map { files.getJSONObject(it) }
            val f = all.firstOrNull { it.optBoolean("primary") } ?: all.firstOrNull() ?: return@mapNotNull null
            val detail = listOf(v.optString("version_number"), list(v.optJSONArray("game_versions")).take(3).joinToString(", "),
                list(v.optJSONArray("loaders")).joinToString(", ")).filter { it.isNotBlank() }.joinToString(" · ")
            SiteFile(f.getString("filename"), f.optString("url").takeIf { it.startsWith("https://") }, f.optLong("size"), detail,
                sha1 = f.optJSONObject("hashes")?.optString("sha1")?.ifEmpty { null })
        }
    }

    private fun list(array: JSONArray?): List<String> = if (array == null) emptyList() else (0 until array.length()).map { array.getString(it) }
}
