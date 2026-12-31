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

    // Minecraft: Java Edition keeps mods in its own launcher's folders, not in a Steam or store game folder.
    override val installs = false

    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort): ModList {
        val facets = ModHttp.q("[[\"project_type:${game.id}\"]]")
        return parseMods(game, ModHttp.get("$API/search?limit=$PER_PAGE&offset=${page * PER_PAGE}&index=${index(sort)}&facets=$facets&query=${ModHttp.q(query)}"))
    }

    internal fun index(sort: ModSort): String = when (sort) {
        ModSort.DOWNLOADS -> "downloads"
        ModSort.NEWEST -> "newest"
        ModSort.UPDATED -> "updated"
    }

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = detail(game, mod).files

    /** The newest versions for the loader and Minecraft version picked, each with the projects it needs by name; the choices only with nothing picked. */
    override fun detail(game: SiteGame, mod: SiteMod, picked: Map<String, String>): ModDetail {
        // The choices come from the project, so they are read once, with nothing picked yet.
        val filters = if (picked.isEmpty()) parseFilters(ModHttp.get("$API/project/${ModHttp.q(mod.id)}")) else emptyList()
        val files = parseFiles(ModHttp.get(versionsUrl(mod.id, picked)))
        // The files are offered without the names when the names cannot be looked up.
        val names = try {
            titles(files.flatMap { it.deps }.distinct())
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
        return ModDetail(files.map { f -> f.copy(needs = f.deps.map { names[it] ?: it.removePrefix(BY_VERSION) }) }, filters = filters)
    }

    /** A requirement Modrinth names only by a version of the project, without the project. */
    internal const val BY_VERSION = "version:"

    /** The project title for each of [deps]; a version is looked up for its project first. */
    private fun titles(deps: List<String>): Map<String, String> {
        val versions = deps.filter { it.startsWith(BY_VERSION) }.map { it.removePrefix(BY_VERSION) }
        val projectOf = if (versions.isEmpty()) emptyMap() else parseVersionProjects(ModHttp.get("$API/versions?ids=${ModHttp.q(JSONArray(versions).toString())}"))
        val projects = (deps.filterNot { it.startsWith(BY_VERSION) } + projectOf.values).distinct()
        val names = if (projects.isEmpty()) emptyMap() else parseTitles(ModHttp.get("$API/projects?ids=${ModHttp.q(JSONArray(projects).toString())}"))
        return deps.mapNotNull { d -> names[if (d.startsWith(BY_VERSION)) projectOf[d.removePrefix(BY_VERSION)] else d]?.let { d to it } }.toMap()
    }

    internal fun parseVersionProjects(text: String): Map<String, String> {
        val versions = JSONArray(text)
        return (0 until versions.length()).mapNotNull { versions.optJSONObject(it) }.filter { !it.isNull("project_id") }
            .associate { it.getString("id") to it.getString("project_id") }
    }

    const val LOADER = "loader"
    const val GAME_VERSION = "version"
    private val RELEASE = Regex("\\d+\\.\\d+(\\.\\d+)?")

    internal fun versionsUrl(id: String, picked: Map<String, String>): String {
        val params = listOfNotNull(
            picked[LOADER]?.let { "loaders=" + ModHttp.q(JSONArray(listOf(it)).toString()) },
            picked[GAME_VERSION]?.let { "game_versions=" + ModHttp.q(JSONArray(listOf(it)).toString()) },
        )
        return "$API/project/${ModHttp.q(id)}/version" + if (params.isEmpty()) "" else "?" + params.joinToString("&")
    }

    /** The project's loaders, and its newest Minecraft releases (not snapshots), when there is more than one to pick from. */
    internal fun parseFilters(text: String): List<FileFilter> {
        val project = JSONObject(text)
        val loaders = list(project.optJSONArray("loaders"))
        val versions = list(project.optJSONArray("game_versions")).filter { RELEASE.matches(it) }
            .sortedWith { a, b -> compareVersions(b, a) }.take(8)
        return listOfNotNull(FileFilter(LOADER, loaders).takeIf { loaders.size > 1 }, FileFilter(GAME_VERSION, versions).takeIf { versions.size > 1 })
    }

    private fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toInt() }
        val y = b.split('.').map { it.toInt() }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    internal fun parseTitles(text: String): Map<String, String> {
        val projects = JSONArray(text)
        return (0 until projects.length()).mapNotNull { projects.optJSONObject(it) }.associate { it.getString("id") to it.optString("title", it.getString("id")) }
    }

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
            val deps = v.optJSONArray("dependencies")?.let { d -> (0 until d.length()).mapNotNull { d.optJSONObject(it) } }.orEmpty()
                .filter { it.optString("dependency_type") == "required" }
                .mapNotNull { value(it, "project_id") ?: value(it, "version_id")?.let { id -> BY_VERSION + id } }.distinct()
            SiteFile(f.getString("filename"), f.optString("url").takeIf { it.startsWith("https://") }, f.optLong("size"), detail,
                sha1 = f.optJSONObject("hashes")?.optString("sha1")?.ifEmpty { null }, deps = deps)
        }
    }

    private fun value(o: JSONObject, key: String): String? = if (o.isNull(key)) null else o.optString(key).ifEmpty { null }

    private fun list(array: JSONArray?): List<String> = if (array == null) emptyList() else (0 until array.length()).map { array.getString(it) }
}
