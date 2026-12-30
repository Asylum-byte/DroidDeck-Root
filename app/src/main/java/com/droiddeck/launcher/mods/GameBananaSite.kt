package com.droiddeck.launcher.mods

import org.json.JSONArray
import org.json.JSONObject

/** GameBanana's apiv11, which needs no key or account to browse and download. */
object GameBananaSite : ModSite {
    override val key = "gamebanana"
    override val name = "GameBanana"
    override val home = "https://gamebanana.com"
    private const val API = "https://gamebanana.com/apiv11"
    private const val PER_PAGE = 20

    override fun findGame(name: String): SiteGame? =
        ModSites.match(name, parseGames(ModHttp.get("$API/Util/Search/Results?_sModelName=Game&_sOrder=best_match&_nPage=1&_sSearchString=${ModHttp.q(name)}"))) { it.name }

    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean): ModList = parseMods(ModHttp.get(
        if (query.isBlank()) "$API/Mod/Index?_nPage=${page + 1}&_nPerpage=$PER_PAGE&_sSort=Generic_MostDownloaded&_aFilters%5BGeneric_Game%5D=${game.id}"
        else "$API/Util/Search/Results?_sModelName=Mod&_sOrder=best_match&_idGameRow=${game.id}&_nPage=${page + 1}&_sSearchString=${ModHttp.q(query)}",
    ))

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = parseFiles(ModHttp.get("$API/Mod/${mod.id}/ProfilePage"))

    internal fun parseGames(text: String): List<SiteGame> = records(JSONObject(text))
        .filter { it.optString("_sModelName") == "Game" }
        .map { SiteGame(it.getLong("_idRow").toString(), it.getString("_sName")) }

    internal fun parseMods(text: String): ModList {
        val json = JSONObject(text)
        val mods = records(json).filter { it.optString("_sModelName", "Mod") == "Mod" }.map { r ->
            val hidden = r.optString("_sInitialVisibility", "show") != "show"
            val rated = r.optBoolean("_bHasContentRatings") || hidden
            val image = r.optJSONObject("_aPreviewMedia")?.optJSONArray("_aImages")?.optJSONObject(0)?.let { i ->
                val base = i.optString("_sBaseUrl")
                val file = i.optString("_sFile220").ifEmpty { i.optString("_sFile") }
                if (base.isEmpty() || file.isEmpty()) null else "$base/$file"
            }
            SiteMod(
                r.getLong("_idRow").toString(), r.getString("_sName"), r.optJSONObject("_aSubmitter")?.optString("_sName").orEmpty(), "",
                image, r.optLong("_nDownloadCount"), r.optString("_sProfileUrl"), rated = rated, hidden = hidden,
            )
        }
        return ModList(mods, !(json.optJSONObject("_aMetadata")?.optBoolean("_bIsComplete", true) ?: true))
    }

    /** Only files that passed GameBanana's own checks get a download; others are left to the site. */
    internal fun parseFiles(text: String): List<SiteFile> {
        val files = JSONObject(text).optJSONArray("_aFiles") ?: JSONArray()
        return (0 until files.length()).map { files.getJSONObject(it) }.map { f ->
            val checked = f.optString("_sAnalysisResult") == "ok" && f.optString("_sAvResult") == "clean"
            SiteFile(
                f.getString("_sFile"), f.optString("_sDownloadUrl").takeIf { checked && it.startsWith("https://") }, f.optLong("_nFilesize"),
                f.optString("_sDescription"), md5 = f.optString("_sMd5Checksum").ifEmpty { null },
            )
        }
    }

    private fun records(json: JSONObject): List<JSONObject> {
        val list = json.optJSONArray("_aRecords") ?: JSONArray()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }
    }
}
