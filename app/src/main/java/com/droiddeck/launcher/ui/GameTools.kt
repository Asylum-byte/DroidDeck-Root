package com.droiddeck.launcher.ui

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.session.NoSteamLaunch

internal enum class ToolGroup(@StringRes val label: Int) {
    FILES(R.string.setup_tool_files),
    WINDOWS(R.string.stores_itch_platform_windows),
    SHORTCUT(R.string.game_shortcut),
    LIBRARY(R.string.rail_games),
}

/** One thing to do with an installed game. [quick] also puts it next to Play; every tool is on the Manage tab. */
internal class GameTool(
    val id: String, val group: ToolGroup, val icon: ImageVector, @StringRes val label: Int,
    val quick: Boolean = false, val onClick: () -> Unit,
)

@Composable
internal fun rememberGameTools(game: Library.SteamGame, a: FrontEndActions): List<GameTool> {
    val ctx = LocalContext.current
    val files = game.gameFiles?.takeIf { it.isDirectory }
    val inAndroid = files?.let { rememberAndroidGameFiles(it) }
    val prefix = game.protonPrefix?.takeIf { it.isDirectory }
    val editArt = rememberEditArt(game)
    rememberHiddenSync()
    val hideKey = hideKey(game)
    val hidden = LibraryHidden.isHidden(hideKey, game)
    val hideFailed = stringResource(R.string.game_hide_failed)
    return buildList {
        if (files != null) add(GameTool("files", ToolGroup.FILES, Icons.Outlined.Folder, R.string.games_files, quick = true) { a.onBrowseFiles(files) })
        if (inAndroid != null) add(GameTool("android-files", ToolGroup.FILES, Icons.Outlined.FolderOpen, R.string.games_files_android, onClick = inAndroid))
        if (prefix != null) add(GameTool("prefix", ToolGroup.FILES, Icons.Outlined.Settings, R.string.games_prefix) { a.onBrowseFiles(prefix) })
        if (NoSteamLaunch.hasWindowsDesktop(game)) add(GameTool("windows-desktop", ToolGroup.WINDOWS, Icons.Outlined.DesktopWindows, R.string.games_windows_desktop, quick = true) { a.onWindowsDesktop(game) })
        if (NoSteamLaunch.hasWindowsDesktop(game)) add(GameTool("run-program", ToolGroup.WINDOWS, Icons.Outlined.PlayCircle, R.string.games_run_program) { GamesDialogState.runningOn = game })
        add(GameTool("home-screen", ToolGroup.SHORTCUT, Icons.Outlined.AddToHomeScreen, R.string.game_shortcut_add, quick = true) { a.onGameShortcut(game) })
        add(GameTool("export", ToolGroup.SHORTCUT, Icons.Outlined.IosShare, R.string.game_file_export) { a.onExportGameFile(game) })
        add(GameTool("copy-link", ToolGroup.SHORTCUT, Icons.Outlined.Link, R.string.game_link_copy) { a.onCopyGameLink(game) })
        if (editArt != null) add(GameTool("edit-art", ToolGroup.LIBRARY, Icons.Outlined.Edit, R.string.game_edit_art, onClick = editArt))
        add(GameTool("hide", ToolGroup.LIBRARY, if (hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, if (hidden) R.string.game_unhide else R.string.common_hide) {
            if (!LibraryHidden.set(ctx, hideKey, game, !hidden)) Toast.makeText(ctx, hideFailed, Toast.LENGTH_LONG).show()
        })
    }
}

/** The quick tools under a full-width Play: equal tiles, so none is cut off on a narrow screen. */
@Composable
internal fun GameToolTiles(tools: List<GameTool>, modifier: Modifier = Modifier) {
    if (tools.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        balancedRows(tools, 4).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { ToolTile(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
}

@Composable
private fun ToolTile(tool: GameTool, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        modifier = modifier.paneItem("tool:${tool.id}").testTag("tool-${tool.id}").heightIn(min = 64.dp).glass(Shape16)
            .background(if (hot) pal.signal.copy(alpha = 0.14f) else Color.Transparent)
            .glideBorder(hot, Shape16, pal.signal, Color.Transparent)
            .hoverable(src).clickable(interactionSource = src, indication = LocalIndication.current, role = Role.Button, onClick = tool.onClick)
            .controllerConfirm(onClick = tool.onClick).padding(horizontal = 6.dp, vertical = 10.dp),
    ) {
        Icon(tool.icon, contentDescription = null, tint = if (hot) pal.signal else colors.onBackground, modifier = Modifier.size(20.dp))
        Text(
            stringResource(tool.label), fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The quick tools beside Play. */
@Composable
internal fun GameToolPill(tool: GameTool) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src)
    Row(
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.paneItem("tool:${tool.id}").testTag("tool-${tool.id}").heightIn(min = 40.dp).glass(PillShape)
            .background(if (hot) pal.signal.copy(alpha = 0.14f) else Color.Transparent)
            .glideBorder(hot, PillShape, pal.signal, Color.Transparent)
            .hoverable(src).clickable(interactionSource = src, indication = LocalIndication.current, role = Role.Button, onClick = tool.onClick)
            .controllerConfirm(onClick = tool.onClick).padding(horizontal = 14.dp),
    ) {
        Icon(tool.icon, contentDescription = null, tint = if (hot) pal.signal else colors.onBackground, modifier = Modifier.size(17.dp))
        Text(stringResource(tool.label), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp, color = colors.onBackground, maxLines = 1)
    }
}

private val PillShape = androidx.compose.foundation.shape.CircleShape

@Composable
internal fun GameToolList(tools: List<GameTool>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().tabPanel(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ToolGroup.entries.forEach { group ->
            val entries = tools.filter { it.group == group }
            if (entries.isNotEmpty()) SectionLabel(stringResource(group.label))
            entries.forEach { ToolRow(it) }
        }
    }
}

@Composable
private fun ToolRow(tool: GameTool) {
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src)
    Row(
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("manage-${tool.id}").clip(Shape12).background(if (hot) Color.White.copy(alpha = 0.07f) else Color.Transparent)
            .glideBorder(hot, Shape12, pal.signal, Color.Transparent)
            .hoverable(src).clickable(interactionSource = src, indication = LocalIndication.current, role = Role.Button, onClick = tool.onClick)
            .controllerConfirm(onClick = tool.onClick).heightIn(min = 44.dp).padding(horizontal = 8.dp),
    ) {
        Icon(tool.icon, contentDescription = null, tint = if (hot) pal.signal else colors.onSurfaceVariant, modifier = Modifier.size(19.dp))
        Text(stringResource(tool.label), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Rows of at most [most], as even as they go: five of at most three make 3 + 2, four make 2 + 2. */
internal fun <T> balancedRows(items: List<T>, most: Int): List<List<T>> {
    if (items.isEmpty()) return emptyList()
    val rows = (items.size + most - 1) / most
    val base = items.size / rows
    val longer = items.size % rows
    var at = 0
    return (0 until rows).map { r ->
        val size = base + if (r < longer) 1 else 0
        items.subList(at, at + size).also { at += size }
    }
}
