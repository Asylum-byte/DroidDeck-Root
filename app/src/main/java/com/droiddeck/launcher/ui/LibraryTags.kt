package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.session.SessionPrefs

internal object LibraryTags {
    var byGame by mutableStateOf<Map<String, Set<String>>>(emptyMap())
        private set
    var names by mutableStateOf<List<String>>(emptyList())
        private set
    /** The tags picked in each section of the library: another section starts unfiltered. */
    var filters by mutableStateOf<Map<String, Set<String>>>(emptyMap())
        private set
    /** Whether a game needs every picked tag, or any one of them. */
    var matchAll by mutableStateOf(true)
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        byGame = decodeTags(SessionPrefs.libraryTags(context))
        names = sortedTags((SessionPrefs.libraryTagNames(context) ?: COMMON_TAGS) + byGame.values.flatten())
    }

    fun toggle(context: Context, key: String, tag: String) {
        load(context)
        save(context, names, tagged(byGame, key, toggled(byGame[key].orEmpty(), tag)))
    }

    /** Puts [typed] on the game, as a new tag unless one goes by that name. */
    fun add(context: Context, key: String, typed: String) {
        load(context)
        val tag = tagFor(typed, names) ?: return
        save(context, names + tag, tagged(byGame, key, byGame[key].orEmpty() + tag))
    }

    fun clear(context: Context, key: String) {
        load(context)
        save(context, names, byGame - key)
    }

    fun setFilter(source: String, tags: Set<String>) {
        filters = tagged(filters, source, tags)
    }

    fun rename(context: Context, tag: String, typed: String) {
        load(context)
        val others = names - tag
        val next = tagFor(typed, others) ?: return
        save(context, others + next, renamedTag(byGame, tag, next))
        filters = renamedTag(filters, tag, next)
    }

    fun delete(context: Context, tag: String) {
        load(context)
        save(context, names - tag, withoutTag(byGame, tag))
        filters = withoutTag(filters, tag)
    }

    private fun save(context: Context, tags: List<String>, games: Map<String, Set<String>>) {
        names = sortedTags(tags)
        byGame = games
        SessionPrefs.setLibraryTags(context, encodeTags(games), names.toSet())
    }
}

internal val COMMON_TAGS = listOf(
    "Action", "Adventure", "Arcade", "Beat 'em up", "Board game", "Building", "Bullet hell", "Card game", "Casual", "City builder",
    "Co-op", "Competitive", "Crafting", "Dating sim", "Deckbuilder", "Dungeon crawler", "Educational", "Family", "Farming", "Fighting",
    "First-person", "FPS", "Hack and slash", "Hidden object", "Horror", "Idle", "Indie", "JRPG", "Management", "Metroidvania", "MMO",
    "Multiplayer", "Music", "Mystery", "Open world", "Party", "Pinball", "Platformer", "Point and click", "Puzzle", "Racing", "Retro",
    "Rhythm", "Roguelike", "Roguelite", "RPG", "RTS", "Sandbox", "Shoot 'em up", "Shooter", "Simulation", "Single-player",
    "Souls-like", "Sports", "Stealth", "Strategy", "Survival", "Tactical", "Third-person", "Tower defense", "Turn-based",
    "Visual novel", "VR", "Walking simulator",
)

private const val SEPARATOR = '\t'
private const val TAG_LENGTH = 30

internal fun encodeTags(byGame: Map<String, Set<String>>): Set<String> =
    byGame.flatMap { (key, tags) -> tags.map { "$key$SEPARATOR$it" } }.toSet()

internal fun decodeTags(saved: Set<String>): Map<String, Set<String>> =
    saved.filter { SEPARATOR in it }.groupBy({ it.substringBefore(SEPARATOR) }, { it.substringAfter(SEPARATOR) }).mapValues { it.value.toSet() }

internal fun sortedTags(tags: Collection<String>): List<String> =
    tags.sortedWith(String.CASE_INSENSITIVE_ORDER).distinctBy { it.lowercase() }

internal fun tagged(byGame: Map<String, Set<String>>, key: String, tags: Set<String>): Map<String, Set<String>> =
    if (tags.isEmpty()) byGame - key else byGame + (key to tags)

internal fun renamedTag(byGame: Map<String, Set<String>>, from: String, to: String): Map<String, Set<String>> =
    byGame.mapValues { (_, tags) -> if (from in tags) tags - from + to else tags }

internal fun withoutTag(byGame: Map<String, Set<String>>, tag: String): Map<String, Set<String>> =
    byGame.mapValues { (_, tags) -> tags - tag }.filterValues { it.isNotEmpty() }

/** The tags the picker lists for [query]: those a word of which starts with it come first. */
internal fun searchTags(names: List<String>, query: String): List<String> {
    val q = query.trim()
    if (q.isEmpty()) return names
    val (starts, rest) = names.filter { it.contains(q, ignoreCase = true) }
        .partition { name -> name.split(' ', '-').any { it.startsWith(q, ignoreCase = true) } || name.startsWith(q, ignoreCase = true) }
    return starts + rest
}

/** The tag [typed] stands for: one in use keeps its spelling, so "rpg" joins "RPG". */
internal fun tagFor(typed: String, known: List<String>): String? {
    val tag = typed.trim().replace(Regex("\\s+"), " ").take(TAG_LENGTH).dropLastWhile { it.isHighSurrogate() }.trim()
    return if (tag.isEmpty()) null else known.firstOrNull { it.equals(tag, ignoreCase = true) } ?: tag
}

internal fun keepsTags(picked: Set<String>, matchAll: Boolean, own: Set<String>): Boolean =
    picked.isEmpty() || if (matchAll) own.containsAll(picked) else picked.any { it in own }

/** How many of [entries] carry each tag, in the order the filter lists them. The [picked] ones stay listed at zero, so they can be let go. */
internal fun tagCounts(entries: List<LibraryEntry>, byGame: Map<String, Set<String>>, picked: Set<String> = emptySet()): List<Pair<String, Int>> {
    val used = entries.associate { it.favoriteKey to byGame[it.favoriteKey].orEmpty() }.values
    return sortedTags(used.flatten() + picked).map { tag -> tag to used.count { tag in it } }
}
