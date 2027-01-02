package com.droiddeck.launcher.stores

import android.content.Context
import com.droiddeck.launcher.core.AppLanguage
import com.droiddeck.launcher.stores.xbox.XboxCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** What a store's own page says about a game, kept on disk so the game page works offline. */
object GameInfo {
    private const val HIT_TTL_MS = 14L * 24 * 60 * 60 * 1000
    private const val MISS_TTL_MS = 2L * 24 * 60 * 60 * 1000
    private const val TIMEOUT_MS = 10_000
    private const val MAX_SHOTS = 12
    private const val MAX_TEXT = 6_000

    data class Shot(val thumb: String, val full: String)

    enum class Pad { FULL, PARTIAL }

    data class Info(
        val summary: String = "", val about: String = "",
        val developer: String = "", val publisher: String = "", val released: String = "",
        val genres: List<String> = emptyList(), val modes: List<String> = emptyList(), val pad: Pad? = null,
        val shots: List<Shot> = emptyList(), val steamAppId: Long = 0L,
        /** The text or pictures come from the game's Steam page although it belongs to another store. */
        val viaSteam: Boolean = false,
    ) {
        val isEmpty: Boolean get() = summary.isBlank() && about.isBlank() && shots.isEmpty() && genres.isEmpty() && steamAppId == 0L

        /** This store's own answer, with [steam] filling what it leaves out. */
        internal fun filledFrom(steam: Info?): Info = if (steam == null) this else copy(
            summary = summary.ifBlank { if (about.isBlank()) steam.summary else "" }, about = about.ifBlank { steam.about },
            developer = developer.ifBlank { steam.developer }, publisher = publisher.ifBlank { steam.publisher },
            released = released.ifBlank { steam.released }, genres = genres.ifEmpty { steam.genres }, modes = modes.ifEmpty { steam.modes },
            pad = pad ?: steam.pad, shots = shots.ifEmpty { steam.shots }, steamAppId = steam.steamAppId,
            viaSteam = (about.isBlank() && steam.about.isNotBlank()) || (shots.isEmpty() && steam.shots.isNotEmpty()),
        )
    }

    /** [steamAppId] when the game is a Steam app; [exactOnly] for a game the user named, where a near match would be a guess. */
    data class Key(val store: Store?, val id: String?, val title: String, val steamAppId: Long = 0L, val exactOnly: Boolean = false) {
        internal val name: String get() = when {
            steamAppId > 0 -> "steam-$steamAppId"
            store != null && !id.isNullOrBlank() -> "${store.id}-${id.replace(UNSAFE, "_")}"
            else -> "title-${TitleMatch.normalize(title).replace(UNSAFE, "_").take(80)}"
        }
    }

    enum class Deck { VERIFIED, PLAYABLE, UNSUPPORTED }

    data class Compat(val deck: Deck?, val protonTier: String)

    private val UNSAFE = Regex("[^\\p{L}\\p{N}._-]")

    private class Entry(val info: Info?, val at: Long) {
        fun fresh(now: Long) = now - at < if (info != null) HIT_TTL_MS else MISS_TTL_MS
    }

    private val memory = ConcurrentHashMap<String, Entry>()
    private val compatMemory = ConcurrentHashMap<Long, Pair<Compat, Long>>()

    fun peek(key: Key): Info? = memory[slot(key)]?.info
    fun peekCompat(steamAppId: Long): Compat? = compatMemory[steamAppId]?.first

    @androidx.annotation.VisibleForTesting
    internal fun seed(key: Key, info: Info, compat: Compat? = null) {
        val now = System.currentTimeMillis()
        memory[slot(key)] = Entry(info, now)
        if (compat != null) compatMemory[info.steamAppId] = compat to now
    }

    private fun slot(key: Key) = "${key.name}-${language()}"

    /** What an earlier visit stored, however old. */
    fun cached(context: Context, key: Key): Info? = (memory[slot(key)] ?: disk(context, key))?.info

    fun load(context: Context, key: Key): Info? {
        val now = System.currentTimeMillis()
        val known = memory[slot(key)] ?: disk(context, key)
        if (known != null) {
            memory[slot(key)] = known
            if (known.fresh(now)) return known.info
        }
        val answer = fetch(context, key) ?: return known?.info
        val entry = Entry(answer.takeUnless { it.isEmpty }, now)
        memory[slot(key)] = entry
        write(file(context, slot(key)), JSONObject().put("at", now).apply { if (entry.info != null) put("info", toJson(entry.info)) })
        return entry.info
    }

    fun compat(context: Context, steamAppId: Long): Compat? {
        if (steamAppId <= 0) return null
        val now = System.currentTimeMillis()
        val file = file(context, "compat-$steamAppId")
        val known = compatMemory[steamAppId] ?: read(file)?.let { o ->
            Compat(Deck.entries.firstOrNull { it.name == o.optString("deck") }, o.optString("tier")) to o.optLong("at")
        }?.also { compatMemory[steamAppId] = it }
        if (known != null && now - known.second < HIT_TTL_MS / 2) return known.first
        val deck = GameFacts.storeGet("https://store.steampowered.com/saleaction/ajaxgetdeckappcompatibilityreport?nAppID=$steamAppId&l=english")
        val proton = StoreNet.get("https://www.protondb.com/api/v1/reports/summaries/$steamAppId.json", timeoutMs = TIMEOUT_MS)
        if (deck == null && proton == null) return known?.first
        val found = Compat(
            if (deck != null) deckRating(deck) else known?.first?.deck,
            if (proton != null) protonTier(proton) else known?.first?.protonTier.orEmpty(),
        )
        compatMemory[steamAppId] = found to now
        // ProtonDB answers 404 for a game nobody rated, which reads the same as no network, so only a full answer lasts.
        if (deck != null) write(file, JSONObject().put("at", now).put("deck", found.deck?.name.orEmpty()).put("tier", found.protonTier))
        return found
    }

    internal fun deckRating(body: String?): Deck? = when (json(body)?.optJSONObject("results")?.optInt("resolved_category")) {
        3 -> Deck.VERIFIED
        2 -> Deck.PLAYABLE
        1 -> Deck.UNSUPPORTED
        else -> null
    }

    internal fun protonTier(body: String?): String =
        json(body)?.optString("tier").orEmpty().lowercase().takeIf { it in setOf("platinum", "gold", "silver", "bronze", "borked", "native") }.orEmpty()

    /** Null when the network gave no answer, an empty [Info] when the store has nothing to say. */
    private fun fetch(context: Context, key: Key): Info? {
        if (key.steamAppId > 0) return steam(key.steamAppId)
        val own = when (key.store) {
            Store.GOG -> key.id?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.let { id -> gog(id) ?: return null }
            Store.XBOX -> key.id?.let { id -> xbox(id) ?: return null }
            else -> null
        } ?: Info()
        // Names on these two are often shared with an unrelated Steam game.
        if (key.store == Store.ITCH || key.store == Store.GAMEJOLT || key.title.isBlank()) return own
        val app = GameFacts.steamApp(context, key.title)
            ?: return if (!own.isEmpty || GameFacts.cachedSteamApp(context, key.title) == Lookup.None) own else null
        val match = steam(app, key.title, if (key.exactOnly) 3 else 2) ?: return own.takeUnless { it.isEmpty }
        return own.filledFrom(match.takeUnless { it.isEmpty })
    }

    private fun steam(appId: Long, title: String? = null, score: Int = 0): Info? {
        val body = GameFacts.storeGet(
            "https://store.steampowered.com/api/appdetails?appids=$appId&l=${steamLanguage(language())}" +
                "&filters=basic,developers,publishers,genres,categories,screenshots,release_date",
        ) ?: return null
        return parseSteam(appId, body, title, score)
    }

    internal fun parseSteam(appId: Long, body: String, title: String? = null, score: Int = 0): Info? {
        val app = json(body)?.optJSONObject("$appId") ?: return null
        val data = app.takeIf { it.optBoolean("success") }?.optJSONObject("data") ?: return Info()
        if (title != null && (data.optString("type") != "game" || TitleMatch.score(title, data.optString("name")) < score)) return Info()
        val categories = data.optJSONArray("categories").objects()
        val ids = categories.map { it.optInt("id") }
        return Info(
            summary = cleanStoreText(data.optString("short_description")).take(MAX_TEXT),
            about = cleanStoreText(data.optString("about_the_game")).take(MAX_TEXT),
            developer = data.optJSONArray("developers").strings().joinToString(", "),
            publisher = data.optJSONArray("publishers").strings().joinToString(", "),
            released = data.optJSONObject("release_date")?.optString("date").orEmpty(),
            genres = data.optJSONArray("genres").objects().map { it.optString("description") }.filter { it.isNotBlank() }.take(4),
            modes = categories.filter { it.optInt("id") in STEAM_MODES }.map { it.optString("description") }.filter { it.isNotBlank() },
            pad = when {
                data.optString("controller_support") == "full" || 28 in ids -> Pad.FULL
                data.optString("controller_support") == "partial" || 18 in ids -> Pad.PARTIAL
                else -> null
            },
            shots = data.optJSONArray("screenshots").objects().mapNotNull { shot(it.optString("path_thumbnail"), it.optString("path_full")) }.take(MAX_SHOTS),
            steamAppId = appId,
        )
    }

    // Steam's category ids: single-player, PvP, co-op, MMO, shared or split screen.
    private val STEAM_MODES = setOf(2, 49, 9, 20, 24)

    private fun gog(id: String): Info? {
        val tag = when (val code = StoreLanguage.tagFor(Locale.forLanguageTag(language()))) {
            "pt-BR" -> code
            "zh-Hans", "zh-Hant" -> "zh-Hans"
            else -> GOG_LOCALES[code.substringBefore('-')] ?: "en-US"
        }
        return StoreNet.get("https://api.gog.com/v2/games/$id?locale=$tag", timeoutMs = TIMEOUT_MS)?.let(::parseGog)
    }

    private val GOG_LOCALES = mapOf("de" to "de-DE", "fr" to "fr-FR", "pl" to "pl-PL", "ru" to "ru-RU", "es" to "es-ES", "it" to "it-IT")

    internal fun parseGog(body: String): Info? {
        val root = json(body) ?: return null
        val embedded = root.optJSONObject("_embedded") ?: JSONObject()
        val features = embedded.optJSONArray("features").objects()
        return Info(
            about = cleanStoreText(root.optString("description")).ifBlank { cleanStoreText(root.optString("overview")) }.take(MAX_TEXT),
            developer = embedded.optJSONArray("developers").objects().joinToString(", ") { it.optString("name") },
            publisher = embedded.optJSONObject("publisher")?.optString("name").orEmpty(),
            released = embedded.optJSONObject("product")?.optString("globalReleaseDate")?.takeIf { it != "null" }.orEmpty(),
            genres = embedded.optJSONArray("tags").objects().map { it.optString("name") }.filter { it.isNotBlank() }.take(3),
            modes = features.filter { it.optString("id") in GOG_MODES }.map { it.optString("name") }.filter { it.isNotBlank() },
            pad = if (features.any { it.optString("id").contains("controller") }) Pad.FULL else null,
            shots = embedded.optJSONArray("screenshots").objects().mapNotNull { shot ->
                val template = shot.optJSONObject("_links")?.optJSONObject("self")?.optString("href").orEmpty()
                if (!template.contains("{formatter}")) null
                else shot(template.replace("{formatter}", "product_card_screenshot_748"), template.replace("{formatter}", "1600"))
            }.take(MAX_SHOTS),
        )
    }

    private val GOG_MODES = setOf("single", "multi", "coop")

    private fun xbox(id: String): Info? = runCatching { XboxCatalog.rawProducts(listOf(id)) }.getOrNull()
        ?.let { found -> found.firstOrNull()?.let(::parseXbox) ?: Info() }

    internal fun parseXbox(product: JSONObject): Info {
        val local = product.optJSONArray("LocalizedProperties").objects().firstOrNull() ?: return Info()
        val properties = product.optJSONObject("Properties")
        return Info(
            summary = cleanStoreText(local.optString("ShortDescription")).take(MAX_TEXT),
            about = cleanStoreText(local.optString("ProductDescription")).take(MAX_TEXT),
            developer = local.optString("DeveloperName"), publisher = local.optString("PublisherName"),
            released = product.optJSONArray("MarketProperties").objects().firstOrNull()?.optString("OriginalReleaseDate").orEmpty(),
            genres = properties?.optJSONArray("Categories").strings()
                .ifEmpty { listOfNotNull(properties?.optString("Category")?.takeIf { it.isNotBlank() && it != "null" }) }.take(3),
            shots = local.optJSONArray("Images").objects().filter { it.optString("ImagePurpose") == "Screenshot" }.mapNotNull {
                val url = it.optString("Uri").let { raw -> if (raw.startsWith("//")) "https:$raw" else raw }
                shot("$url?w=748&q=80", "$url?w=1920&q=90")
            }.take(MAX_SHOTS),
        )
    }

    private fun shot(thumb: String, full: String): Shot? =
        if (thumb.startsWith("https://") && full.startsWith("https://")) Shot(thumb, full) else null

    private fun language(): String = AppLanguage.supportedTag(Locale.getDefault()) ?: "en"

    internal fun steamLanguage(tag: String): String = STEAM_LANGUAGES[tag] ?: "english"

    private val STEAM_LANGUAGES = mapOf(
        "fr" to "french", "ru" to "russian", "ja" to "japanese", "ko" to "koreana", "cs" to "czech", "da" to "danish", "de" to "german",
        "it" to "italian", "hu" to "hungarian", "nl" to "dutch", "nb" to "norwegian", "pl" to "polish", "ro" to "romanian", "fi" to "finnish",
        "sv" to "swedish", "vi" to "vietnamese", "tr" to "turkish", "el" to "greek", "bg" to "bulgarian", "uk" to "ukrainian", "ar" to "arabic",
        "th" to "thai", "id" to "indonesian", "ms" to "malay", "es" to "spanish", "es-419" to "latam", "pt-BR" to "brazilian", "pt-PT" to "portuguese",
        "zh-CN" to "schinese", "zh-TW" to "tchinese", "zh-HK" to "tchinese",
    )

    private fun json(body: String?): JSONObject? = body?.let { runCatching { JSONObject(it) }.getOrNull() }
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

    private fun file(context: Context, name: String) = File(context.filesDir, "game-info/$name.json")
    private fun read(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()
    private fun write(file: File, value: JSONObject) {
        runCatching { file.parentFile?.mkdirs(); file.writeText(value.toString()) }
    }

    private fun disk(context: Context, key: Key): Entry? =
        read(file(context, slot(key)))?.let { o -> Entry(o.optJSONObject("info")?.let(::fromJson), o.optLong("at")) }

    internal fun toJson(i: Info): JSONObject = JSONObject()
        .put("summary", i.summary).put("about", i.about).put("developer", i.developer).put("publisher", i.publisher).put("released", i.released)
        .put("genres", JSONArray(i.genres)).put("modes", JSONArray(i.modes)).put("pad", i.pad?.name.orEmpty()).put("steam", i.steamAppId).put("viaSteam", i.viaSteam)
        .put("shots", JSONArray().apply { i.shots.forEach { put(JSONObject().put("t", it.thumb).put("f", it.full)) } })

    internal fun fromJson(o: JSONObject): Info = Info(
        o.optString("summary"), o.optString("about"), o.optString("developer"), o.optString("publisher"), o.optString("released"),
        o.optJSONArray("genres").strings(), o.optJSONArray("modes").strings(), Pad.entries.firstOrNull { it.name == o.optString("pad") },
        o.optJSONArray("shots").objects().mapNotNull { shot(it.optString("t"), it.optString("f")) }, o.optLong("steam"), o.optBoolean("viaSteam"),
    )
}
