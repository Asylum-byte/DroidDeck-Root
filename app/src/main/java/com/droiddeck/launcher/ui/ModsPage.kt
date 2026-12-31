package com.droiddeck.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.compose.AsyncImage
import com.droiddeck.launcher.R
import com.droiddeck.launcher.files.AllFilesAccess
import com.droiddeck.launcher.files.FileManagerActivity
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.mods.FileFilter
import com.droiddeck.launcher.mods.ModDetail
import com.droiddeck.launcher.mods.ModDownloads
import com.droiddeck.launcher.mods.ModSite
import com.droiddeck.launcher.mods.ModSites
import com.droiddeck.launcher.mods.ModSort
import com.droiddeck.launcher.mods.ModrinthSite
import com.droiddeck.launcher.mods.ModsSettings
import com.droiddeck.launcher.mods.OwnSite
import com.droiddeck.launcher.mods.OwnSites
import com.droiddeck.launcher.mods.SiteFile
import com.droiddeck.launcher.mods.SiteGame
import com.droiddeck.launcher.mods.SiteMod
import com.droiddeck.launcher.nexus.NexusOAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.NumberFormat

internal const val MODS_TAB = "mods"

/** The Mods tab's built-in sections: the Nexus Mods browser, Jackify, a browser per site that needs no key, and CurseForge. The user's own sites follow them. */
internal enum class ModsSection(val key: String) {
    NEXUS(NEXUS_TAB), JACKIFY(JACKIFY_TAB), GAMEBANANA("gamebanana"), THUNDERSTORE("thunderstore"), MODWORKSHOP("modworkshop"),
    MODRINTH("modrinth"), CURSEFORGE("curseforge");

    companion object {
        // Nexus Mods allows a public app only with an OAuth client it registered.
        fun listed(nexus: Boolean = NexusOAuth.available): List<ModsSection> = entries.filter { it != NEXUS || nexus }

        fun of(key: String?): ModsSection? = entries.firstOrNull { it.key == key }
    }
}

internal object ModsView {
    var section by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    /** Site key to the id of the game picked on it. */
    val game = mutableStateMapOf<String, String>()
    /** The mod whose page is open, with the game it was opened for, which its downloads keep. */
    var open by mutableStateOf<OpenMod?>(null)
    /** "site:Steam app id" to the site's game; a game the site lacks maps to null, a failed lookup stays out. */
    val games = mutableStateMapOf<String, SiteGame?>()
    /** The site behind a browser section; previews put sample data in its place. */
    var sites: (String) -> ModSite? = ModSites::of
    /** The page each of the user's own sites was last on, by site id, so going back to its section goes back to that page. */
    val pages = mutableMapOf<String, String>()
    /** The order the mod lists are read in. */
    var sort by mutableStateOf(ModSort.DOWNLOADS)
    /** Games found by name on a site, by site key, listed beside the installed ones until DroidDeck restarts. */
    val found = mutableStateMapOf<String, List<SiteGame>>()
    /** The site whose Find a game page is open. */
    var finding by mutableStateOf<String?>(null)
    /** The game the last Install or Remove in the Mods tab was for, whose installer status shows beside it. */
    var installInto by mutableStateOf<Long?>(null)

    data class OpenMod(val mod: SiteMod, val game: SiteGame)

    fun show(section: ModsSection) = show(section.key)

    /** Opens a section by its key: a [ModsSection]'s, a user's site's ([OwnSite.key]), [ADD_SITE], [ADD_NSFW_SITE] or [MODS_SETTINGS]. */
    fun show(key: String) {
        if (section == key) return
        section = key
        query = ""
        open = null
        finding = null
    }
}

@Composable
internal fun ModsPage(s: FrontEndState, modifier: Modifier) {
    val context = LocalContext.current
    remember {
        OwnSites.load(context)
        ModsSettings.load(context)
    }
    val nsfw = ModsSettings.nsfw
    val sections = ModsSection.listed()
    val sites = OwnSites.shown(nsfw)
    val own = sites.firstOrNull { it.key == ModsView.section }
    val addingNsfw = ModsView.section == ADD_NSFW_SITE && nsfw
    val adding = ModsView.section == ADD_SITE || addingNsfw
    val settings = ModsView.section == MODS_SETTINGS
    val current = ModsSection.of(ModsView.section)?.takeIf { it in sections } ?: sections.first().takeIf { own == null && !adding && !settings }
    val targets = remember(s.steamGames) { installable(s.steamGames) }
    CompositionLocalProvider(LocalModGames provides targets) {
        Column(modifier) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp).testTag("mods-sections"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (section in sections) SectionChip(sectionLabel(section), section == current, "mods-${section.key}") { ModsView.show(section) }
                for (site in sites) SectionChip(site.name, site == own, "mods-${site.key}") { ModsView.show(site.key) }
                SectionChip("+ " + stringResource(R.string.mods_add_site), adding, "mods-$ADD_SITE") { ModsView.show(ADD_SITE) }
                SectionChip(stringResource(R.string.mods_settings), settings, "mods-$MODS_SETTINGS") { ModsView.show(MODS_SETTINGS) }
            }
            val inner = Modifier.fillMaxWidth().weight(1f)
            when (current) {
                null -> when {
                    own != null -> OwnSiteSection(own, inner)
                    settings -> ModsSettingsSection(inner)
                    else -> AddModSite(inner, nsfw = addingNsfw)
                }
                ModsSection.NEXUS -> NexusPage(s, inner)
                ModsSection.JACKIFY -> JackifyPage(inner)
                ModsSection.CURSEFORGE -> CurseForgeSection(inner)
                else -> ModSiteBrowser(s, ModsView.sites(current.key) ?: return@Column, inner)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SectionChip(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val reveal = remember { BringIntoViewRequester() }
    var positioned by remember { mutableStateOf(false) }
    LaunchedEffect(selected, positioned) { if (selected && positioned) reveal.scrollIntoView() }
    TabChip(label, selected, Modifier.bringIntoViewRequester(reveal).onGloballyPositioned { positioned = true }.testTag(tag), onClick)
}

@Composable
private fun sectionLabel(section: ModsSection): String = when (section) {
    ModsSection.NEXUS -> stringResource(R.string.rail_nexus)
    ModsSection.JACKIFY -> stringResource(R.string.rail_jackify)
    ModsSection.CURSEFORGE -> stringResource(R.string.addons_source_curse)
    else -> ModsView.sites(section.key)?.name.orEmpty()
}

@Composable
private fun gameLabel(site: ModSite, game: SiteGame): String = if (site.fixed == null) game.name else when (game.id) {
    "mod" -> stringResource(R.string.mods_modrinth_mods)
    "modpack" -> stringResource(R.string.mods_modrinth_modpacks)
    "resourcepack" -> stringResource(R.string.mods_modrinth_resource_packs)
    "shader" -> stringResource(R.string.mods_modrinth_shaders)
    else -> game.name
}

/** The user's installed games that [site] has, looked up in the background; [done] once each has been looked up once. */
private data class SiteGames(val list: List<SiteGame>, val done: Boolean, val failed: Boolean, val busy: Boolean = false, val retry: () -> Unit = {})

@Composable
private fun rememberSiteGames(site: ModSite, games: List<Library.SteamGame>): SiteGames {
    site.fixed?.let { return SiteGames(it, done = true, failed = false) }
    val local = remember(games) { games.filter { it.gameFiles?.isDirectory == true }.distinctBy { it.gameId } }
    var asked by remember(site.key, local) { mutableStateOf(false) }
    var failed by remember(site.key, local) { mutableStateOf(false) }
    var busy by remember(site.key, local) { mutableStateOf(false) }
    var attempt by remember(site.key, local) { mutableIntStateOf(0) }
    // A lookup the site could not answer is asked again when DroidDeck comes back to the screen, or on Try again.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, site.key, local) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME && failed && !busy) attempt++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(site.key, local, attempt) {
        busy = true
        try {
            val missed = withContext(Dispatchers.IO) {
                local.filter { "${site.key}:${it.gameId}" !in ModsView.games }.count { g ->
                    val found = runCatching { site.findGame(g.name) }
                    found.onSuccess { withContext(Dispatchers.Main) { ModsView.games["${site.key}:${g.gameId}"] = it } }
                    found.isFailure
                }
            }
            failed = missed > 0
            asked = true
        } finally {
            busy = false
        }
    }
    val found = local.sortedWith(compareByDescending<Library.SteamGame> { it.lastPlayed }.thenBy { it.name.lowercase() })
        .mapNotNull { ModsView.games["${site.key}:${it.gameId}"] }.distinctBy { it.id }
    return SiteGames(found, asked || local.all { "${site.key}:${it.gameId}" in ModsView.games }, failed, busy) { if (!busy) attempt++ }
}

@Composable
private fun ModSiteBrowser(s: FrontEndState, site: ModSite, modifier: Modifier) {
    val games = rememberSiteGames(site, s.steamGames)
    val extra = ModsView.found[site.key].orEmpty()
    val list = remember(games.list, extra) { (games.list + extra).distinctBy { it.id } }
    val current = list.firstOrNull { it.id == ModsView.game[site.key] } ?: list.firstOrNull()
    val canFind = site.fixed == null
    val opened = ModsView.open
    if (opened != null) {
        BackHandler { ModsView.open = null }
        ModSiteDetail(site, opened.game, opened.mod, modifier)
        return
    }
    if (canFind && ModsView.finding == site.key) {
        BackHandler { ModsView.finding = null }
        FindModGame(site, modifier)
        return
    }
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        ModeHeader(
            site.name, ModsView.query, { ModsView.query = it }, placeholder = stringResource(R.string.mods_search, site.name), inlineWhenStacked = true,
            lead = {
                Text(site.name, fontSize = if (LocalNarrowPane.current) 20.sp else 24.sp, fontWeight = FontWeight.Bold,
                    color = colors.onBackground, maxLines = 1, modifier = Modifier.padding(end = 4.dp))
            },
        ) { DisplayButton() }
        when {
            current == null && !games.done -> {
                Note(stringResource(R.string.mods_finding_games, site.name))
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp).height(3.dp))
            }
            current == null -> Column(Modifier.verticalScroll(rememberScrollState())) {
                Note(stringResource(if (games.failed) R.string.mods_games_failed else R.string.mods_no_games, site.name))
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (games.failed && !games.busy) {
                        SecondaryButton(stringResource(R.string.store_try_again), compact = true, modifier = Modifier.testTag("mods-games-retry")) { games.retry() }
                    }
                    if (canFind) SecondaryButton(stringResource(R.string.mods_find_game), compact = true, modifier = Modifier.testTag("mods-find-game")) {
                        ModsView.finding = site.key
                    }
                }
            }
            else -> {
                if (games.failed) {
                    Note(stringResource(R.string.mods_games_some_failed, site.name))
                    if (!games.busy) {
                        SecondaryButton(stringResource(R.string.store_try_again), compact = true, modifier = Modifier.padding(top = 8.dp).testTag("mods-games-retry")) { games.retry() }
                    }
                }
                ModSiteList(site, list, current, canFind)
            }
        }
    }
}

@Composable
private fun ModSiteList(site: ModSite, games: List<SiteGame>, current: SiteGame, canFind: Boolean) {
    val scope = rememberCoroutineScope()
    val query = ModsView.query
    val nsfw = ModsSettings.nsfw
    val sorting = query.isBlank() || site.searchSorts
    val sort = if (sorting) ModsView.sort else ModSort.DOWNLOADS
    val mods = remember(site.key, current.id, query, nsfw, sort) { mutableStateListOf<SiteMod>() }
    var more by remember(site.key, current.id, query, nsfw, sort) { mutableStateOf(false) }
    var page by remember(site.key, current.id, query, nsfw, sort) { mutableStateOf(0) }
    var failed by remember(site.key, current.id, query, nsfw, sort) { mutableStateOf<String?>(null) }
    var loading by remember(site.key, current.id, query, nsfw, sort) { mutableStateOf(false) }
    val grid = rememberLazyGridState()
    fun load() {
        if (loading) return
        loading = true
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { site.mods(current, query, page, nsfw, sort) }
                mods.addAll(list.mods.filter { m -> (nsfw || !m.hidden) && mods.none { it.id == m.id } })
                more = list.more
                page++
                failed = null
            } catch (e: Exception) {
                failed = e.message ?: e.javaClass.simpleName
            } finally {
                loading = false
            }
        }
    }
    LaunchedEffect(site.key, current.id, query, nsfw, sort) {
        // Typing settles before the search goes out.
        if (query.isNotBlank()) delay(400)
        load()
    }
    if (games.size > 1 || canFind) Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (g in games) TabChip(gameLabel(site, g), g.id == current.id, Modifier.testTag("mods-game-${g.id}")) { ModsView.game[site.key] = g.id }
        if (canFind) TabChip("+ " + stringResource(R.string.mods_find_game), false, Modifier.testTag("mods-find-game")) { ModsView.finding = site.key }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (sorting) for (o in ModSort.entries) TabChip(sortLabel(o), o == sort, Modifier.testTag("mods-sort-${o.name.lowercase()}")) { ModsView.sort = o }
        else Small(stringResource(R.string.mods_sort_search, site.name))
    }
    ModDownloadStatus(site, current, bounded = true)
    val level = LibraryDisplay.level
    LazyVerticalGrid(
        columns = remember(level) { LevelCells(ModTileWidth, level) }, state = grid,
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp), modifier = Modifier.fillMaxSize().testTag("mods-list"),
    ) {
        failed?.let {
            item(key = "failed", span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Note(stringResource(R.string.mods_offline, site.name, it))
                    if (!loading) SecondaryButton(stringResource(R.string.store_try_again), compact = true, modifier = Modifier.testTag("mods-retry")) { load() }
                }
            }
        }
        if (!loading && failed == null && mods.isEmpty()) item(key = "empty", span = { GridItemSpan(maxLineSpan) }) { Note(stringResource(R.string.mods_no_mods)) }
        items(mods, key = { it.id }) { mod ->
            ModSiteTile(site, mod, first = mod === mods.first()) {
                // The page keeps the game the list showed, also when that game leaves the library while it is open.
                ModsView.game[site.key] = current.id
                ModsView.open = ModsView.OpenMod(mod, current)
            }
        }
        if (loading) item(key = "loading", span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp)) }
        else if (more) item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                SecondaryButton(stringResource(R.string.nexus_more), modifier = Modifier.testTag("mods-more")) { load() }
            }
        }
    }
}

private val ModTileWidth = 200.dp

@Composable
private fun sortLabel(sort: ModSort): String = stringResource(
    when (sort) {
        ModSort.DOWNLOADS -> R.string.mods_sort_downloads
        ModSort.NEWEST -> R.string.mods_sort_newest
        ModSort.UPDATED -> R.string.mods_sort_updated
    },
)

/** A search of [site]'s games by name, so the mods of a game that isn't installed can be browsed too. */
@Composable
private fun FindModGame(site: ModSite, modifier: Modifier) {
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember(site.key) { mutableStateOf("") }
    var attempt by remember(site.key) { mutableIntStateOf(0) }
    var results by remember(site.key) { mutableStateOf<List<SiteGame>?>(emptyList()) }
    var failed by remember(site.key) { mutableStateOf<String?>(null) }
    LaunchedEffect(site.key, query, attempt) {
        failed = null
        val q = query.trim()
        if (q.isEmpty()) {
            results = emptyList()
            return@LaunchedEffect
        }
        results = null
        // Typing settles before the search goes out.
        delay(400)
        try {
            results = withContext(Dispatchers.IO) { site.searchGames(q) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = e.message ?: e.javaClass.simpleName
        }
    }
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("mods-find")) {
        Box(Modifier.testTag("mods-find-back")) { BackLink(site.name) { ModsView.finding = null } }
        PageHeader(stringResource(R.string.mods_find_game))
        Note(stringResource(R.string.mods_find_game_about, site.name))
        Box(Modifier.widthIn(max = 560.dp).padding(top = 12.dp, bottom = 8.dp)) {
            AdbTextField(
                query, { query = it.take(100) }, stringResource(R.string.mods_find_game_name), KeyboardType.Text, ImeAction.Done,
                compact = true, modifier = Modifier.testTag("mods-find-name"), onDone = { keyboard?.hide() },
            )
        }
        val list = results
        val problem = failed
        when {
            problem != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Note(stringResource(R.string.mods_offline, site.name, problem))
                SecondaryButton(stringResource(R.string.store_try_again), compact = true, modifier = Modifier.testTag("mods-find-retry")) { attempt++ }
            }
            list == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp))
            list.isEmpty() && query.isNotBlank() -> Note(stringResource(R.string.mods_find_game_none, site.name))
            list.isNotEmpty() -> SettingsGroup(stringResource(R.string.mods_find_game_results)) {
                for (g in list) key(g.id) {
                    SettingsRow(g.name, null) {
                        SecondaryButton(stringResource(R.string.mods_find_game_browse), compact = true, modifier = Modifier.testTag("mods-find-${g.id}")) {
                            ModsView.found[site.key] = (ModsView.found[site.key].orEmpty() + g).distinctBy { it.id }
                            ModsView.game[site.key] = g.id
                            ModsView.finding = null
                        }
                    }
                }
            }
        }
    }
}

private fun count(n: Long): String = NumberFormat.getIntegerInstance().format(n)

@Composable
private fun ModSiteTile(site: ModSite, mod: SiteMod, first: Boolean, onOpen: () -> Unit) {
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src)
    Column(
        Modifier.fillMaxWidth().testTag("mods-mod-${mod.id}").paneItem("${site.key}:${mod.id}").then(if (first) Modifier.paneEntry() else Modifier)
            .clip(RoundedCornerShape(10.dp)).glideBorder(hot, RoundedCornerShape(10.dp), pal.signal, pal.line)
            .hoverable(src).clickable(role = Role.Button, interactionSource = src, indication = LocalIndication.current, onClick = onOpen)
            .controllerConfirm(onClick = onOpen),
    ) {
        ArtCard(mod.name, wide = mod.image, tall = null, download = null, hot = hot, capsule = false, chip = null, showDetail = true) {
            if (!LibraryDisplay.title && !hot) Text(mod.name, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(mod.author.ifEmpty { null }, mod.downloads.takeIf { it > 0 }?.let { "↓ ${count(it)}" }).joinToString(" · "),
                fontSize = 10.sp, color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ModDownloadStatus(site: ModSite, game: SiteGame, bounded: Boolean) {
    val folder = ModDownloads.folder(ModDownloads.shownRoot(), site, game).path
    DownloadStatus(stringResource(if (site.installs) R.string.mods_where_install else R.string.mods_where, folder), bounded)
}

/**
 * What the last download did, the one running and those waiting, a way to grant the storage access saving takes, and
 * [where] files go. [bounded] is for [InstallArea].
 */
@Composable
internal fun DownloadStatus(where: String, bounded: Boolean) {
    val context = LocalContext.current
    val busy = ModDownloads.busy
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).testTag("mods-status"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ModDownloads.note?.let { note ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Note(note) }
                ModDownloads.savedIn?.let { dir ->
                    SecondaryButton(stringResource(R.string.mods_show_in_files), compact = true, modifier = Modifier.testTag("mods-show-files")) { showInFiles(context, dir) }
                }
            }
        }
        InstallArea(bounded)
        if (busy != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Note(stringResource(R.string.mods_downloading, busy)) }
                SecondaryButton(stringResource(R.string.common_cancel), compact = true, modifier = Modifier.testTag("mods-cancel")) { ModDownloads.cancel(ModDownloads.busyUrl, ModDownloads.busyDir) }
            }
            val p = ModDownloads.progress
            if (p < 0f) LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
            else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().height(3.dp))
        }
        val waiting = ModDownloads.waiting
        if (waiting.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val names = waiting.take(3).joinToString(", ") { it.name } + if (waiting.size > 3) ", …" else ""
            Box(Modifier.weight(1f).padding(start = 4.dp)) { Small(stringResource(R.string.mods_waiting, waiting.size, names)) }
            SecondaryButton(stringResource(R.string.mods_cancel_waiting), compact = true, modifier = Modifier.testTag("mods-cancel-waiting")) { ModDownloads.dropAll() }
        }
        var missing by remember { mutableStateOf(accessMissing()) }
        // Access is granted on Android's own settings page, so the row checks again when DroidDeck comes back.
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) missing = accessMissing() }
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
        if (missing) {
            SettingsRow(stringResource(R.string.mods_storage_needed), null) {
                SecondaryButton(stringResource(R.string.mods_storage_allow), compact = true, modifier = Modifier.testTag("mods-storage")) { AllFilesAccess.open(context) }
            }
        }
        Text(where, fontSize = 12.sp, lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, end = 4.dp))
    }
}

private fun accessMissing() = runCatching { AllFilesAccess.missing() }.getOrDefault(false)

private fun showInFiles(context: android.content.Context, dir: File) {
    context.startActivity(android.content.Intent(context, FileManagerActivity::class.java).putExtra(FileManagerActivity.EXTRA_START_DIR, dir.absolutePath))
}

@Composable
private fun ModSiteDetail(site: ModSite, game: SiteGame, mod: SiteMod, modifier: Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val picked = remember(site.key, mod.id) { mutableStateMapOf<String, String>() }
    var attempt by remember(site.key, mod.id) { mutableIntStateOf(0) }
    var detail by remember(site.key, mod.id) { mutableStateOf<ModDetail?>(null) }
    var filters by remember(site.key, mod.id) { mutableStateOf(emptyList<FileFilter>()) }
    var failed by remember(site.key, mod.id) { mutableStateOf<String?>(null) }
    var fullText by remember(site.key, mod.id) { mutableStateOf(false) }
    val choice = picked.toMap()
    LaunchedEffect(site.key, mod.id, attempt, choice) {
        detail = null
        failed = null
        try {
            val d = withContext(Dispatchers.IO) { site.detail(game, mod, choice) }
            if (d.filters.isNotEmpty()) filters = d.filters
            detail = d
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = e.message ?: e.javaClass.simpleName
        }
    }
    BoxWithConstraints(modifier) {
        val stacked = maxWidth < 640.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("mods-detail-${mod.id}")) {
            Box(Modifier.testTag("mods-back")) { BackLink(site.name) { ModsView.open = null } }
            Row(horizontalArrangement = Arrangement.spacedBy(if (stacked) 14.dp else 22.dp), modifier = Modifier.padding(top = 8.dp)) {
                Box(Modifier.width(if (stacked) 150.dp else 300.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(artBrush(hueOf(mod.name)))) {
                    mod.image?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(mod.name, fontSize = if (stacked) 22.sp else 26.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
                    if (mod.author.isNotEmpty()) Text(mod.author, fontSize = 14.sp, color = colors.onSurfaceVariant)
                    if (mod.summary.isNotBlank()) Text(mod.summary, fontSize = 14.sp, lineHeight = 20.sp, color = colors.onBackground)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (mod.downloads > 0) Chip(stringResource(R.string.nexus_downloads_count, count(mod.downloads)), ok = false)
                        if (mod.rated) Chip(stringResource(R.string.mods_rated, site.name), ok = false)
                    }
                }
            }
            ModDownloadStatus(site, game, bounded = false)
            failed?.let {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Note(stringResource(R.string.mods_offline, site.name, it))
                    SecondaryButton(stringResource(R.string.store_try_again), compact = true, modifier = Modifier.testTag("mods-files-retry")) { attempt++ }
                }
            }
            if (mod.siteOnly) Box(Modifier.padding(top = 8.dp)) { Note(stringResource(R.string.mods_site_only, site.name)) }
            if (!mod.siteOnly) for (filter in filters) key(filter.key) {
                FileFilterRow(filter, picked[filter.key]) { value -> if (value == null) picked.remove(filter.key) else picked[filter.key] = value }
            }
            val list = detail?.files
            if (detail == null && failed == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp).height(3.dp))
            if (list != null && !mod.siteOnly) SettingsGroup(stringResource(R.string.nexus_section_files), detail = gameLabel(site, game)) {
                if (list.isEmpty()) SettingsRow(stringResource(R.string.mods_no_files), null) {}
                for (f in list) key(f.url ?: f.name) {
                    val size = f.size.takeIf { it > 0 }?.let { android.text.format.Formatter.formatShortFileSize(context, it) }
                    val hint = listOfNotNull(f.detail.lineSequence().firstOrNull()?.take(160)?.ifBlank { null }, size).joinToString(" · ") +
                        (if (f.needs.isNotEmpty()) "\n" + stringResource(R.string.mods_needs, f.needs.joinToString(", ")) else "") +
                        (if (f.url == null) "\n" + stringResource(R.string.mods_not_checked, site.name) else "")
                    SettingsRow(f.name, hint.ifBlank { null }, hintLines = 4) {
                        if (f.url != null) FileButtons(site, game, mod, f)
                        else SecondaryButton(stringResource(R.string.nexus_open), compact = true) { openUrl(context, mod.page) }
                    }
                }
            }
            SettingsGroup(stringResource(R.string.nexus_section_about)) {
                SettingsRow(stringResource(R.string.mods_open_site, site.name), mod.page.removePrefix("https://")) {
                    SecondaryButton(stringResource(R.string.nexus_open), compact = true, modifier = Modifier.testTag("mods-site")) { openUrl(context, mod.page) }
                }
                val about = detail?.about.orEmpty()
                if (about.isNotBlank()) {
                    Text(if (fullText || about.length <= 1200) about else about.take(1200).substringBeforeLast(' ') + " …", fontSize = 13.sp, lineHeight = 19.sp,
                        color = colors.onBackground, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("mods-about"))
                    if (about.length > 1200) SettingsRow(stringResource(R.string.nexus_description), null) {
                        SecondaryButton(stringResource(if (fullText) R.string.nexus_hide else R.string.nexus_show), compact = true) { fullText = !fullText }
                    }
                }
            }
        }
    }
}

/** Download, or Cancel while the file waits or downloads; Thunderstore files also offer the packages they need. */
@Composable
private fun FileButtons(site: ModSite, game: SiteGame, mod: SiteMod, file: SiteFile) {
    val context = LocalContext.current
    val url = file.url ?: return
    // This game's download of the file: the same file asked for in another game's folder is a download of its own.
    val dir = ModDownloads.folder(ModDownloads.root(), site, game)
    val running = ModDownloads.busyUrl == url && ModDownloads.busyDir == dir
    val queued = ModDownloads.waiting.any { it.url == url && it.dir == dir }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (running || queued) {
            SecondaryButton(stringResource(R.string.common_cancel), compact = true, modifier = Modifier.testTag("mods-cancel-${file.name}")) {
                if (running) ModDownloads.cancel(url, dir) else ModDownloads.drop(url, dir)
            }
        } else {
            PrimaryButton(stringResource(R.string.mods_download), compact = true, modifier = Modifier.testTag("mods-download-${file.name}")) {
                ModDownloads.start(context, site, game, file, mod = mod)
            }
            if (site.downloadsNeeds && file.deps.isNotEmpty()) {
                SecondaryButton(stringResource(R.string.mods_download_with_needs), compact = true, modifier = Modifier.testTag("mods-download-needs-${file.name}")) {
                    ModDownloads.startWithNeeds(context, site, game, file, mod)
                }
            }
        }
    }
}

@Composable
private fun FileFilterRow(filter: FileFilter, picked: String?, onPick: (String?) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(filterLabel(filter.key), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        TabChip(stringResource(R.string.mods_filter_any), picked == null, Modifier.testTag("mods-filter-${filter.key}-any")) { onPick(null) }
        for (value in filter.values) TabChip(value.replaceFirstChar { it.uppercase() }, picked == value, Modifier.testTag("mods-filter-${filter.key}-$value")) { onPick(value) }
    }
}

@Composable
private fun filterLabel(key: String): String = when (key) {
    ModrinthSite.LOADER -> stringResource(R.string.mods_filter_loader)
    ModrinthSite.GAME_VERSION -> stringResource(R.string.mods_filter_version)
    else -> key
}

@Composable
private fun CurseForgeSection(modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        PageHeader(stringResource(R.string.addons_source_curse))
        Note(stringResource(R.string.mods_curseforge_wow))
        Box(Modifier.padding(top = 8.dp)) { Note(stringResource(R.string.mods_curseforge_key)) }
    }
}
