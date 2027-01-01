package com.droiddeck.launcher.mods

import android.content.Context
import com.droiddeck.launcher.R
import com.droiddeck.launcher.nexus.NexusInstaller
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Thunderstore, which needs no key to list or download packages. Each game is a community. */
object ThunderstoreSite : ModSite {
    override val key = "thunderstore"
    override val name = "Thunderstore"
    override val home = "https://thunderstore.io"
    @Volatile private var communities: List<SiteGame>? = null

    @Volatile private var schema: ThunderstoreRules? = null

    internal fun rules(): ThunderstoreRules = schema ?: ThunderstoreRules.parse(ModHttp.get("$home/api/experimental/schema/dev/latest/")).also { schema = it }

    override fun findGame(name: String): SiteGame? = ModSites.match(name, communities()) { it.name }

    override fun findGame(name: String, steamId: Long): SiteGame? {
        if (steamId <= 0) return findGame(name)
        val rules = rules()
        val id = rules.ofSteam(steamId)
        return communities().firstOrNull { it.id == id }
            // A name that is only close is another game when Thunderstore knows that one by another app id.
            ?: findGame(name)?.takeIf { ModSites.plain(it.name) == ModSites.plain(name) || rules.game(it.id)?.steam.isNullOrEmpty() }
    }

    override fun searchGames(query: String): List<SiteGame> = ModSites.named(query, communities())

    // The documented v1 listing returns a game's whole catalogue in one answer, hundreds of megabytes for the
    // largest games, so browsing uses the paged listing thunderstore.io's own pages load.
    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort): ModList =
        parseMods(game, ModHttp.get(listing(game, query, page, nsfw, sort)))

    /** The listing leaves NSFW packages out unless `nsfw` is sent. */
    internal fun listing(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort = ModSort.DOWNLOADS): String =
        "$home/api/cyberstorm/listing/${game.id}/?page=${page + 1}&ordering=${ordering(sort)}&q=${ModHttp.q(query)}" + if (nsfw) "&nsfw=true" else ""

    private fun ordering(sort: ModSort): String = when (sort) {
        ModSort.DOWNLOADS -> "most-downloaded"
        ModSort.NEWEST -> "newest"
        ModSort.UPDATED -> "last-updated"
    }

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = parseFiles(ModHttp.get("$home/api/experimental/package/${mod.id}/"))

    override fun detail(game: SiteGame, mod: SiteMod): ModDetail =
        ModDetail(files(game, mod), installs = rules().game(game.id)?.loader == ThunderstoreRules.BEPINEX)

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
        val mods = (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { p ->
            val namespace = p.getString("namespace")
            val name = p.getString("name")
            if ("$namespace/$name" in MANAGERS) return@mapNotNull null
            SiteMod(
                "$namespace/$name", name.replace('_', ' '), namespace, p.optString("description"), p.optString("icon_url").ifEmpty { null },
                p.optLong("download_count"), "$home/c/${game.id}/p/$namespace/$name/", rated = p.optBoolean("is_nsfw"), hidden = p.optBoolean("is_nsfw"),
            )
        }
        return ModList(mods, json.optString("next").startsWith("https://"))
    }

    internal fun parseFiles(text: String): List<SiteFile> {
        val latest = JSONObject(text).optJSONObject("latest") ?: return emptyList()
        return listOf(fileOf(latest))
    }

    /** A package version's file, from the package's `latest` or from the version's own answer, which have the same fields. */
    internal fun fileOf(version: JSONObject): SiteFile {
        val list = version.optJSONArray("dependencies") ?: JSONArray()
        val deps = (0 until list.length()).map { list.getString(it) }
        val needs = deps.map { it.split('-').let { parts -> if (parts.size >= 2) parts[parts.size - 2].replace('_', ' ') else it } }
        return SiteFile(version.getString("full_name") + ".zip", version.optString("download_url").takeIf { it.startsWith("https://") }, 0,
            version.optString("version_number"), needs = needs, deps = deps)
    }

    override val downloadsNeeds = true

    // Mod managers for Windows that the site lists among every game's mods.
    private val MANAGERS = setOf("ebkr/r2modman", "Kesomannen/GaleModManager")

    // [packages] installs these by Thunderstore's own rules, not the Nexus Mods section's.
    override val installs = false

    override fun packages(
        context: Context, game: SiteGame, mod: SiteMod, file: SiteFile, dir: File, have: List<NexusInstaller.Installed>,
    ): List<NexusInstaller.Package> {
        val rules = rules()
        val rule = rules.game(game.id)?.takeIf { it.loader == ThunderstoreRules.BEPINEX } ?: throw SiteError(context.getString(R.string.mods_install_no_rules, game.name))
        val at = ThunderstoreRules.programFolder(dir, rule) ?: throw SiteError(context.getString(R.string.mods_install_no_program, game.name))
        val base = if (at.isEmpty()) "" else "$at/"
        // What a package needs goes in before it, and the loader, which everything needs, first. None is left out: a pack
        // that needs more than can be looked up fails there, as a mod without all it needs may not start.
        val all = (needed(file, Int.MAX_VALUE).asReversed() + file).mapNotNull { f -> Dependency.parse(f.name.removeSuffix(".zip"))?.let { it to f } }
            .sortedByDescending { (d, _) -> rules.isLoader(d.pkg) }
        if (all.none { (d, _) -> rules.isLoader(d.pkg) } && !File(dir, "${base}BepInEx/core").isDirectory) {
            throw SiteError(context.getString(R.string.mods_install_no_loader, mod.name))
        }
        return all.filter { (d, f) -> f === file || have.none { it.site == key && it.siteMod.equals(d.id, true) && it.complete && !newer(d.version, it.version) } }
            .map { (d, f) ->
                NexusInstaller.Package(
                    NexusInstaller.Installed(0, "", 0, 0, 0, d.name.replace('_', ' '), d.pkg, d.version, emptyList(), 0, 0, site = key, siteMod = d.id),
                    f.url ?: throw SiteError(context.getString(R.string.mods_not_checked, name)),
                ) { paths -> rules.plan(rule, d.pkg, paths).let { p -> p.copy(files = p.files.mapValues { base + it.value }) } }
            }
    }

    override fun needed(file: SiteFile): List<SiteFile> = needed(file, MAX_NEEDED)

    private fun needed(file: SiteFile, most: Int): List<SiteFile> = resolve(file, most) { dep ->
        fileOf(JSONObject(ModHttp.get("$home/api/experimental/package/${dep.namespace}/${dep.name}/${dep.version}/")))
    }

    /**
     * Each package [file] depends on, and theirs in turn, as far as [most] packages, one version of each: the
     * highest that the packages kept name, with only what that version needs. [file]'s own package stays at its version.
     * The walk is repeated with the versions taken until it names no other. Versions that come back to a set already
     * tried never settle, and at most [MAX_LOOKUPS] package versions are looked up.
     */
    internal fun resolve(file: SiteFile, most: Int = MAX_NEEDED, fetch: (Dependency) -> SiteFile): List<SiteFile> {
        val own = Dependency.parse(file.name.removeSuffix(".zip"))?.key
        val fetched = mutableMapOf<Dependency, SiteFile>()
        var taken = emptyMap<String, Dependency>()
        val tried = mutableSetOf(taken)
        while (true) {
            val named = mutableMapOf<String, Dependency>()
            val walked = mutableSetOf<String>()
            val out = mutableListOf<SiteFile>()
            val queue = ArrayDeque(file.deps)
            while (queue.isNotEmpty()) {
                val dep = Dependency.parse(queue.removeFirst()) ?: continue
                if (dep.key == own) continue
                named.merge(dep.key, dep) { held, other -> if (newer(other.version, held.version)) other else held }
                if (out.size >= most || !walked.add(dep.key)) continue
                val found = (taken[dep.key] ?: dep).let { v ->
                    fetched.getOrPut(v) {
                        if (fetched.size >= MAX_LOOKUPS) throw SiteError("Thunderstore's packages name more versions of each other than DroidDeck looks up for one download")
                        fetch(v)
                    }
                }
                out += found
                queue.addAll(found.deps)
            }
            if (named == taken) return out
            if (!tried.add(named)) throw SiteError("Thunderstore's packages name versions of each other that do not settle on one of each")
            taken = named
        }
    }

    /** Whether version [a] is above [b], both three numbers as [Dependency] reads them. */
    internal fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toBigInteger() }
        val y = b.split('.').map { it.toBigInteger() }
        return x.zip(y).firstOrNull { (p, q) -> p != q }?.let { (p, q) -> p > q } ?: false
    }

    private const val MAX_NEEDED = 50
    private const val MAX_LOOKUPS = 4 * MAX_NEEDED

    /**
     * A dependency as Thunderstore writes it, `Namespace-Name-1.2.3`, read as Thunderstore's `PackageReference.parse`
     * reads it: the version is the last part and the name the one before. Names hold only letters, digits and
     * underscores and versions three numbers (`PACKAGE_REFERENCE_COMPONENT_REGEX`, `PACKAGE_VERSION_REGEX`); anything
     * else, which could change the address it is looked up at, is left out.
     */
    internal data class Dependency(val namespace: String, val name: String, val version: String) {
        val key: String get() = pkg.lowercase()

        /** The package as mod managers name its folder. */
        val pkg: String get() = "$namespace-$name"

        /** The package as [SiteMod.id] names it. */
        val id: String get() = "$namespace/$name"

        companion object {
            private val FORM = Regex("([A-Za-z0-9_]+(?:-[A-Za-z0-9_]+)*)-([A-Za-z0-9_]+)-(\\d+\\.\\d+\\.\\d+)")

            fun parse(text: String): Dependency? = FORM.matchEntire(text)?.groupValues?.let { Dependency(it[1], it[2], it[3]) }
        }
    }
}
