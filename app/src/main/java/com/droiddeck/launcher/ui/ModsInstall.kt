package com.droiddeck.launcher.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.mods.ModDownloads
import com.droiddeck.launcher.mods.ModSite
import com.droiddeck.launcher.mods.ModSites
import com.droiddeck.launcher.mods.SiteFile
import com.droiddeck.launcher.mods.SiteMod
import com.droiddeck.launcher.mods.SiteGame
import com.droiddeck.launcher.nexus.NexusGames
import com.droiddeck.launcher.nexus.NexusInstaller
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The user's installed games that have a game folder, the most recently played first, which a downloaded mod can go into. */
internal val LocalModGames = staticCompositionLocalOf<List<Library.SteamGame>> { emptyList() }

internal fun installable(games: List<Library.SteamGame>): List<Library.SteamGame> =
    games.filter { it.gameFiles?.isDirectory == true }.distinctBy { it.gameId }.sortedByDescending { it.lastPlayed }

private val ARCHIVES = setOf("zip", "7z", "rar")

/**
 * The installed game [saved] was downloaded for, when exactly one of [games] is that site game; null when none or more
 * than one are, such as the same game from two stores, so the user picks.
 */
internal fun downloadedFor(saved: ModDownloads.Saved, games: List<Library.SteamGame>, known: (String) -> SiteGame? = { ModsView.games[it] }): Library.SteamGame? {
    return installsOf(saved.from.site, saved.from.game, games, known).singleOrNull()
}

/** The installed games of [games] that are [game] on the site [site]. */
private fun installsOf(site: String, game: SiteGame, games: List<Library.SteamGame>, known: (String) -> SiteGame?): List<Library.SteamGame> =
    games.filter { known("$site:${it.gameId}")?.id == game.id }

private fun installableSaved(): ModDownloads.Saved? = ModDownloads.saved?.takeIf { it.from.installs && it.file.extension.lowercase() in ARCHIVES }

/**
 * The game whose install or removal the installer is working on, waiting on choices for or has a result for, when the
 * Mods tab started it. The Nexus Mods section's own notes stay in that section.
 */
private fun installerGame(): Long? = ModsView.installInto?.takeIf {
    NexusInstaller.busy != null || NexusInstaller.choosing != null || (NexusInstaller.note != null && NexusInstaller.noteFor == it)
}

/**
 * Install's game lookup and hand-over to the installer, kept outside [InstallSaved] so that leaving the section while
 * the game is looked up does not drop the install: it goes on, and its result or problem is there on coming back.
 */
internal object ModsInstalling {
    private val main = Handler(Looper.getMainLooper())

    /** The saved file whose game is being looked up, so a second tap cannot start a second install behind the first. */
    var looking by mutableStateOf<File?>(null)
        private set

    /** Why the install of a saved file did not start, shown while that file is the saved one. */
    var problem by mutableStateOf<Pair<File, String>?>(null)
        private set

    /** The saved file that its own Install button put in the game, which needs no second offer to install it. */
    var direct by mutableStateOf<File?>(null)

    fun reported(saved: ModDownloads.Saved?) = saved != null && direct == saved.file && problem?.first != saved.file

    fun clear() {
        looking = null
        problem = null
        direct = null
    }

    /** Looks up [game]'s Nexus Mods entry off the main thread, then installs [saved] into it. False while one is looked up. */
    fun install(
        context: Context, saved: ModDownloads.Saved, game: Library.SteamGame,
        find: (Context, Long, String) -> NexusGames.Lookup = NexusGames::find,
    ): Boolean {
        val dir = game.gameFiles ?: return false
        if (looking != null) return false
        val app = context.applicationContext
        problem = null
        looking = saved.file
        Thread({
            // The game's Nexus Mods entry says how its mods are laid out (Data for Bethesda games, Mods for SMAPI); a
            // game Nexus does not list gets the archive's files at the top of its folder, as the installer does there.
            val lookup = runCatching { find(app, game.gameId, game.name) }.getOrElse { NexusGames.Lookup(null, failed = true) }
            main.post {
                looking = null
                if (lookup.failed) {
                    problem = saved.file to app.getString(R.string.mods_install_lookup_failed, game.name)
                    return@post
                }
                ModsView.installInto = game.gameId
                val target = NexusInstaller.Target(game.gameId, game.name, dir, game.protonPrefix)
                if (!NexusInstaller.installFile(app, target, lookup.game?.domain.orEmpty(), 0, saved.from.modName, saved.file, saved.from.site, saved.from.mod, saved.name, saved.url)) {
                    problem = saved.file to app.getString(R.string.nexus_busy)
                }
            }
        }, "mods-install-lookup").start()
        return true
    }
}

/**
 * Install, for the archive the last download saved: into the installed game it was downloaded for, or into one the user
 * picks when the site lists no game or that game is not installed. The Nexus Mods section's installer does the work, by
 * the rules of the game's Nexus Mods entry, and this shows its progress, its result and any choices the archive asks for.
 */
@Composable
internal fun InstallSaved() {
    val saved = installableSaved() ?: return
    val context = LocalContext.current
    val games = LocalModGames.current
    var picking by remember(saved) { mutableStateOf(false) }
    val problem = ModsInstalling.problem?.takeIf { it.first == saved.file }?.second
    val forGame = if (settled(saved.from.site, games)) downloadedFor(saved, games) else null
    val records = rememberInstalled(saved.from.site)
    if (ModsInstalling.reported(saved)) return
    if (forGame != null && records.any { it.holds(forGame.gameId, saved.from.mod, saved.name, saved.url) }) return
    val idle = installerIdle()
    fun install(game: Library.SteamGame) {
        picking = false
        ModsInstalling.install(context, saved, game)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val hint = if (forGame != null) stringResource(R.string.mods_install_into, saved.file.name, forGame.name)
            else stringResource(R.string.mods_install_pick, saved.file.name)
            Box(Modifier.weight(1f).padding(start = 4.dp)) { Small(hint) }
            SecondaryButton(stringResource(R.string.mods_install), enabled = idle && !picking, compact = true, modifier = Modifier.testTag("mods-install")) {
                if (forGame != null) install(forGame) else picking = true
            }
        }
        if (picking) {
            SettingsGroup(stringResource(R.string.mods_install_choose), detail = saved.file.name, tag = "mods-install-games") {
                if (games.isEmpty()) Note(stringResource(R.string.mods_install_no_games))
                for (g in games) key(g.gameId) {
                    SettingsRow(g.name, null) {
                        SecondaryButton(stringResource(R.string.mods_install_here), enabled = idle, compact = true, modifier = Modifier.testTag("mods-install-${g.gameId}")) { install(g) }
                    }
                }
                Box(Modifier.padding(top = 8.dp)) {
                    SecondaryButton(stringResource(R.string.common_cancel), compact = true, modifier = Modifier.testTag("mods-install-cancel")) { picking = false }
                }
            }
        }
        problem?.let { Note(it) }
    }
}

/**
 * [InstallSaved] and the installer's progress, result and archive choices, which stay while a choice waits even when
 * another download replaces the saved one.
 */
@Composable
internal fun InstallArea() {
    val game = installerGame()
    if (installableSaved() == null && game == null) return
    Column(Modifier.fillMaxWidth().testTag("mods-install-area"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        InstallSaved()
        game?.let { NexusStatus(it) }
    }
}

/** What the mods of the site [site] have in the user's games, read again after each install and removal. */
@Composable
private fun rememberInstalled(site: String): List<NexusInstaller.Installed> {
    val context = LocalContext.current
    val revision = NexusInstaller.revision.intValue
    val records by produceState(emptyList<NexusInstaller.Installed>(), site, revision) {
        value = withContext(Dispatchers.IO) { NexusInstaller.installed(context).filter { it.site == site } }
    }
    return records
}

/** The ids of [site]'s mods that are in an installed copy of [game]. */
@Composable
internal fun installedMods(site: ModSite, game: SiteGame): Set<String> {
    val keys = installsOf(site.key, game, LocalModGames.current) { ModsView.games[it] }.map { it.gameId }.toSet()
    return rememberInstalled(site.key).filter { it.key in keys }.map { it.siteMod }.toSet()
}

@Composable
internal fun BoxScope.InstalledBadge() {
    Box(Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.7f))) {
        StateChip(headingUppercase(stringResource(R.string.nexus_section_installed)), ChipTone.OK, small = true)
    }
}

/** Whether [site] was asked about each of [games]; until then one of them may be another copy of a mod's game. */
private fun settled(site: String, games: List<Library.SteamGame>): Boolean = games.all { "$site:${it.gameId}" in ModsView.games }

@Composable
internal fun installerIdle(): Boolean = NexusInstaller.busy == null && NexusInstaller.choosing == null && ModsInstalling.looking == null

/** The one installed copy of [game] that [file] can go into, or null when it is no archive or the user has to pick a game. */
@Composable
internal fun installTarget(site: ModSite, game: SiteGame, file: SiteFile): Library.SteamGame? {
    val games = LocalModGames.current
    if (File(file.name).extension.lowercase() !in ARCHIVES || !settled(site.key, games)) return null
    return installsOf(site.key, game, games) { ModsView.games[it] }.singleOrNull()
}

internal fun NexusInstaller.Installed.holds(key: Long, mod: String, name: String, url: String) =
    this.key == key && complete && siteMod == mod && fileName == name && (siteFile.isEmpty() || siteFile == url)

/** Whether [file] of [mod] is in the game [key]. */
@Composable
internal fun fileInstalled(site: ModSite, mod: SiteMod, file: SiteFile, key: Long): Boolean =
    rememberInstalled(site.key).any { it.holds(key, mod.id, file.name, file.url.orEmpty()) }

/** The files of [mod] that are in installed copies of [game], each with Remove. */
@Composable
internal fun InstalledFiles(site: ModSite, game: SiteGame, mod: SiteMod) {
    val context = LocalContext.current
    val targets = installsOf(site.key, game, LocalModGames.current) { ModsView.games[it] }.associateBy { it.gameId }
    val records = rememberInstalled(site.key).filter { it.siteMod == mod.id && it.key in targets }
    if (records.isEmpty()) return
    val idle = installerIdle()
    SettingsGroup(stringResource(R.string.nexus_section_installed)) {
        for (m in records) key(m.layer) {
            SettingsRow(m.fileName, if (m.complete) targets.getValue(m.key).name else stringResource(R.string.nexus_incomplete)) {
                SecondaryButton(stringResource(R.string.nexus_remove), enabled = idle, compact = true, modifier = Modifier.testTag("mods-file-remove-${m.layer}")) {
                    ModsView.installInto = m.key
                    NexusInstaller.remove(context, m, targets.getValue(m.key).gameFiles)
                }
            }
        }
    }
}

/** Install, Update or Remove for [mod] in each installed copy of [game], for a site whose packages DroidDeck lays out itself. */
@Composable
internal fun InstallPackage(site: ModSite, game: SiteGame, mod: SiteMod, file: SiteFile) {
    val context = LocalContext.current
    val targets = installsOf(site.key, game, LocalModGames.current) { ModsView.games[it] }
    val records = rememberInstalled(site.key)
    val idle = NexusInstaller.busy == null && NexusInstaller.choosing == null
    SettingsGroup(stringResource(R.string.mods_install), tag = "mods-packages") {
        if (targets.isEmpty()) SettingsRow(game.name, stringResource(R.string.mods_install_not_installed)) {}
        for (g in targets) key(g.gameId) {
            val record = records.firstOrNull { it.key == g.gameId && it.siteMod == mod.id }
            val current = record?.complete == true && record.version == file.detail
            val hint = when {
                record?.complete == false -> stringResource(R.string.nexus_incomplete)
                current -> stringResource(R.string.mods_installed_version, file.detail)
                record != null -> stringResource(R.string.mods_update_version, record.version, file.detail)
                file.needs.isNotEmpty() -> stringResource(R.string.mods_install_with, file.needs.joinToString(", "))
                else -> null
            }
            SettingsRow(g.name, hint) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!current) PrimaryButton(stringResource(if (record?.complete == true) R.string.mods_update else R.string.mods_install), enabled = idle, compact = true,
                        modifier = Modifier.testTag("mods-package-install-${g.gameId}")) {
                        val dir = g.gameFiles ?: return@PrimaryButton
                        val app = context.applicationContext
                        ModsView.installInto = g.gameId
                        NexusInstaller.installPackages(app, NexusInstaller.Target(g.gameId, g.name, dir, g.protonPrefix), mod.name) { have ->
                            site.packages(app, game, mod, file, dir, have)
                        }
                    }
                    if (record != null) SecondaryButton(stringResource(R.string.nexus_remove), enabled = idle, compact = true,
                        modifier = Modifier.testTag("mods-package-remove-${g.gameId}")) {
                        ModsView.installInto = g.gameId
                        NexusInstaller.remove(context, record, g.gameFiles)
                    }
                }
            }
        }
    }
}

/** What DroidDeck installed from the Mods tab's sites, in any game, each with Remove. */
@Composable
internal fun InstalledFromSites() {
    val context = LocalContext.current
    val games = LocalModGames.current
    val revision = NexusInstaller.revision.intValue
    val records by produceState(emptyList<NexusInstaller.Installed>(), revision) {
        value = withContext(Dispatchers.IO) { NexusInstaller.installed(context).filter { it.site.isNotEmpty() }.sortedByDescending { it.at } }
    }
    if (records.isNotEmpty()) SettingsGroup(stringResource(R.string.mods_installed_group), tag = "mods-installed") {
        for (m in records) key(m.key, m.layer) {
            val game = games.firstOrNull { it.gameId == m.key }
            val hint = listOfNotNull(ModSites.label(m.site), game?.name, m.fileName.takeIf { it != m.modName }).joinToString(" · ") +
                (if (!m.complete) "\n" + stringResource(R.string.nexus_incomplete) else "") +
                (if (m.missing.isNotEmpty()) "\n" + stringResource(R.string.nexus_missing_masters, m.missing.joinToString(", ")) else "")
            SettingsRow(m.modName, hint) {
                SecondaryButton(stringResource(R.string.nexus_remove), enabled = NexusInstaller.busy == null && NexusInstaller.choosing == null, compact = true,
                    modifier = Modifier.testTag("mods-installed-remove-${m.layer}")) {
                    ModsView.installInto = m.key
                    NexusInstaller.remove(context, m, game?.gameFiles)
                }
            }
        }
    }
    installerGame()?.let { NexusStatus(it) }
}

/** The hint the Nexus Mods section shows for a record from another site, which has no Nexus Mods page to open. */
@Composable
internal fun installedFrom(m: NexusInstaller.Installed): String? =
    m.site.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.mods_installed_from, ModSites.label(it)) }
