package com.droiddeck.launcher.mods

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Where each Thunderstore game's packages go, read from the schema Thunderstore publishes for mod managers
 * (`api/experimental/schema/dev/latest/`): the game's Steam ids, its programs, its mod loader and its folders.
 */
class ThunderstoreRules private constructor(private val games: Map<String, Game>, private val loaders: Map<String, String>) {
    /**
     * A folder packages fill, such as `BepInEx/plugins`. With [perPackage] each package gets a folder of its own there,
     * and [settings] marks the one that holds the mods' settings, which the user edits. [extensions] are the file types
     * that go here from a folder the rules do not name, and [fallback] takes the rest.
     */
    data class Route(val path: String, val perPackage: Boolean, val settings: Boolean, val extensions: List<String>, val fallback: Boolean) {
        val folder: String get() = path.substringAfterLast('/')
    }

    data class Game(val loader: String, val steam: Set<Long>, val programs: List<String>, val routes: List<Route>)

    /** Where [files] says each path of a package goes in the folder of the game's program; [settings] are the ones that are settings. */
    data class Plan(val files: Map<String, String>, val settings: Set<String>)

    fun game(community: String): Game? = games[community]

    /** The community of the Steam game [id], which is exact where a name can only be close. */
    fun ofSteam(id: Long): String? = games.entries.firstOrNull { id in it.value.steam }?.key

    /** Whether [pkg] (`Namespace-Name`) is itself the mod loader. */
    fun isLoader(pkg: String): Boolean = pkg.lowercase() in loaders

    /**
     * Lays out [pkg]'s [paths] the way r2modman does. A loader's folder goes beside the game's program. In any other
     * package a folder named after a route fills that route with what is under it, at any depth, and a file outside such
     * a folder goes by its type, without the folders it was in.
     */
    fun plan(game: Game, pkg: String, paths: List<String>): Plan {
        loaders[pkg.lowercase()]?.let { root ->
            val inside = if (root.isEmpty()) paths.filter { '/' in it || it.lowercase() !in ABOUT } else paths.filter { it.startsWith("$root/", ignoreCase = true) }
            return Plan(inside.associateWith { if (root.isEmpty()) it else it.substring(root.length + 1) }.filterValues { it.isNotEmpty() }, emptySet())
        }
        val settings = mutableSetOf<String>()
        val files = paths.associateWith { path ->
            val parts = path.split('/')
            val at = (0 until parts.size - 1).firstOrNull { i -> game.routes.any { it.folder.equals(parts[i], ignoreCase = true) } }
            val route = if (at != null) game.routes.first { it.folder.equals(parts[at], ignoreCase = true) } else byType(game, parts.last())
            val rest = if (at != null) parts.drop(at + 1).joinToString("/") else parts.last()
            (route.path + (if (route.perPackage) "/$pkg/" else "/") + rest).also { if (route.settings) settings += path }
        }
        return Plan(files, settings)
    }

    private fun byType(game: Game, name: String): Route =
        game.routes.flatMap { r -> r.extensions.map { it to r } }.filter { (ext, _) -> name.endsWith(ext, ignoreCase = true) }
            .maxByOrNull { (ext, _) -> ext.length }?.second ?: game.routes.first { it.fallback }

    companion object {
        /** The one loader DroidDeck installs: droiddeck-game-env sets up its proxy DLL for the game by itself. */
        const val BEPINEX = "bepinex"

        private val ABOUT = setOf("manifest.json", "icon.png", "readme.md", "changelog.md", "license", "license.md", "license.txt")
        private const val PROGRAM_DEPTH = 3

        fun parse(text: String): ThunderstoreRules {
            val json = JSONObject(text)
            val games = mutableMapOf<String, Game>()
            val all = json.optJSONObject("games") ?: JSONObject()
            for (label in all.keys()) {
                val entries = objects(all.getJSONObject(label).optJSONArray("r2modman"))
                // A game's dedicated server has an entry of its own beside the game's.
                val entry = entries.firstOrNull { it.optString("gameInstanceType") == "game" } ?: continue
                val routes = objects(entry.optJSONArray("installRules")).map { r ->
                    val tracking = r.optString("trackingMethod")
                    Route(r.getString("route").trim('/'), tracking.startsWith("subdir"), tracking == "none", strings(r.optJSONArray("defaultFileExtensions")),
                        r.optBoolean("isDefaultLocation"))
                }
                if (routes.none { it.fallback }) continue
                val steam = objects(entry.optJSONArray("distributions")).filter { it.optString("platform") == "steam" }
                    .mapNotNull { it.optString("identifier").toLongOrNull() }.toSet()
                games[label] = Game(entry.optString("packageLoader"), steam, strings(entry.optJSONArray("exeNames")), routes)
            }
            val loaders = objects(json.optJSONArray("modloaderPackages")).filter { it.optString("loader") == BEPINEX }
                .associate { it.getString("packageId").lowercase() to it.optString("rootFolder").trim('/') }
            return ThunderstoreRules(games, loaders)
        }

        /**
         * The folder of the game's Windows program in [dir], as a path under it ("" for [dir] itself), where its loader
         * goes. Null when there is none, such as when the Linux version is installed.
         */
        fun programFolder(dir: File, game: Game): String? {
            val names = game.programs.filter { it.endsWith(".exe", ignoreCase = true) }.map { it.lowercase() }.toSet()
            val at = dir.walkTopDown().maxDepth(PROGRAM_DEPTH).firstOrNull { it.name.lowercase() in names && it.isFile }?.parentFile
            if (at != null) return at.relativeTo(dir).invariantSeparatorsPath
            return "".takeIf { dir.listFiles()?.any { it.isFile && it.name.endsWith(".exe", ignoreCase = true) } == true }
        }

        private fun objects(array: JSONArray?): List<JSONObject> = array?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

        private fun strings(array: JSONArray?): List<String> = array?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    }
}
