package com.droiddeck.launcher.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
private fun Tool(label: Int, icon: ImageVector, tag: String, enabled: Boolean = true, active: Boolean = false, size: Dp = 44.dp,
    onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.primary
    HeaderIconButton(stringResource(label), icon, "editor-$tag", Modifier.size(size).testTag("input-$tag")
        .background(tint.copy(alpha = if (active) .2f else 0f), Shape12)
        .semantics { if (active) selected = true }, enabled, onClick)
}

@Composable
internal fun ResetControlsButton(draft: SurfaceDraft) {
    val context = LocalContext.current
    val moved = draft.positioned != null
    if (!draft.hasCustomLook) {
        if (draft.defaults != null) SecondaryButton(stringResource(R.string.input_reset_positions), enabled = moved, compact = true) {
            draft.resetControls(context, positions = true, styles = false)
        }
        return
    }
    var open by remember { mutableStateOf(false) }
    Box {
        val label = stringResource(R.string.ctrl_reset)
        SecondaryButton(label, compact = true, modifier = Modifier.testTag("input-reset")) { open = true }
        AnchoredMenu(open, onDismiss = { open = false }, title = label, compact = true) { focus ->
            fun reset(positions: Boolean, styles: Boolean) {
                open = false
                draft.resetControls(context, positions, styles)
            }
            MenuItem(stringResource(R.string.editor_reset_style), false, focusRequester = focus) { reset(false, true) }
            if (draft.defaults != null) {
                MenuItem(stringResource(R.string.input_reset_positions), false, enabled = moved) { reset(true, false) }
                MenuItem(stringResource(R.string.editor_reset_both), false) { reset(true, true) }
            }
        }
    }
}

@Composable
internal fun SafeAreaFields(draft: SurfaceDraft) {
    var side by remember { mutableStateOf<SafeEdge?>(null) }
    val area = draft.safeArea
    val mixed = stringResource(R.string.editor_mixed)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.input_safe_margin), Modifier.weight(1f).padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge)
        Tool(R.string.editor_edges, Icons.Default.BorderOuter, "edge-all", active = side == null, size = 40.dp) { side = null }
        for (edge in SafeEdge.entries) {
            val (label, icon) = when (edge) {
                SafeEdge.LEFT -> R.string.display_position_left to Icons.Default.BorderLeft
                SafeEdge.TOP -> R.string.editor_edge_top to Icons.Default.BorderTop
                SafeEdge.RIGHT -> R.string.display_position_right to Icons.Default.BorderRight
                SafeEdge.BOTTOM -> R.string.editor_edge_bottom to Icons.Default.BorderBottom
            }
            Tool(label, icon, "edge-${edge.name.lowercase()}", active = side == edge, size = 40.dp) { side = edge }
        }
    }
    val label = when (side) {
        SafeEdge.LEFT -> R.string.display_position_left
        SafeEdge.TOP -> R.string.editor_edge_top
        SafeEdge.RIGHT -> R.string.display_position_right
        SafeEdge.BOTTOM -> R.string.editor_edge_bottom
        null -> R.string.editor_edges
    }
    PreviewSliderRow(stringResource(label), area.margin(side), InputSafeArea.MARGIN,
        format = { if (side == null && area.margins.isNotEmpty()) mixed else "$it dp" },
        modifier = Modifier.testTag("input-safe-margin")) { draft.changeSafeArea(area.withMargin(side, it), side) }
    val cutout = draft.cutout
    val inset = when (side) {
        SafeEdge.LEFT -> cutout.left
        SafeEdge.TOP -> cutout.top
        SafeEdge.RIGHT -> cutout.right
        SafeEdge.BOTTOM -> cutout.bottom
        null -> maxOf(cutout.left, cutout.top, cutout.right, cutout.bottom)
    }
    AnimatedVisibility(inset > 0, enter = fadeIn(Motion.tw(140)), exit = fadeOut(Motion.tw(90))) {
        ToggleRow(rememberMenuHost(), "editor-cutout", stringResource(R.string.input_avoid_cutout),
            if (side == null && area.cutouts.isNotEmpty()) mixed else null, area.avoids(side)) {
            draft.changeSafeArea(area.withCutout(side, it), side)
        }
    }
}

@Composable
internal fun TestLayoutButton(draft: SurfaceDraft) {
    Tool(R.string.editor_test, Icons.Default.PlayArrow, "test", draft.shown.isNotEmpty()) { draft.testing = true }
}

@Composable
internal fun EditorToolActions(draft: SurfaceDraft) {
    if (draft.multiple != null) {
        if (draft.toolsExpanded) {
            Tool(R.string.soundtracks_select_all, Icons.Default.SelectAll, "select-all") {
                draft.selectMany(draft.shown.map { it.id }.toSet())
            }
            Tool(R.string.soundtracks_deselect_all, Icons.Default.Deselect, "select-none", draft.selectedItems.isNotEmpty()) {
                draft.selectMany(emptySet())
            }
        }
        Tool(R.string.input_editor_undo, Icons.AutoMirrored.Filled.Undo, "batch-undo", draft.history.isNotEmpty()) { draft.undo() }
        TestLayoutButton(draft)
        Tool(R.string.common_close, Icons.Default.Close, "multi-close") { draft.selectMany(null) }
    } else if (draft.finding) {
        Tool(R.string.input_editor_undo, Icons.AutoMirrored.Filled.Undo, "invisible-undo", draft.history.isNotEmpty()) { draft.undo() }
        Tool(R.string.common_close, Icons.Default.Close, "invisible-close") { draft.finding = false }
    } else {
        if (draft.transparent.isNotEmpty()) {
            Tool(R.string.editor_find, Icons.Default.Visibility, "find") { draft.finding = true }
        }
        Tool(R.string.editor_multi, Icons.Default.Checklist, "multi", draft.shown.isNotEmpty()) { draft.selectMany(emptySet()) }
        TestLayoutButton(draft)
    }
}

@Composable
internal fun InvisibleControls(draft: SurfaceDraft) {
    val groups = draft.transparent
    LaunchedEffect(groups.isEmpty()) { if (groups.isEmpty()) draft.finding = false }
    for ((index, group) in groups.withIndex()) {
        val e = group.first()
        val name = if (e.dpadPiece) stringResource(R.string.input_element_dpad) else e.name.ifBlank { e.control.label }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).testTag("input-locate-${e.id}").clickable {
                draft.finding = false
                draft.selected = e.id
                draft.compactPanel = false
            }.heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                Text(name, Modifier.padding(horizontal = 10.dp).weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.MyLocation, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Tool(R.string.common_restore, Icons.Default.Visibility, "restore-${e.id}") {
                draft.restoreOpacity(group)
            }
        }
    }
}

@Composable
private fun PasteStyle(draft: SurfaceDraft) {
    Tool(R.string.editor_paste, Icons.Default.ContentPaste, "style-paste", draft.clipboard != null) { draft.paste() }
}

@Composable
internal fun AppearanceTools(draft: SurfaceDraft, element: InputSurfaceElement) {
    val context = LocalContext.current
    var copies by remember(element.id) { mutableIntStateOf(0) }
    LaunchedEffect(copies) {
        if (copies != 0) { delay(1250); copies = 0 }
    }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        AnimatedContent(copies != 0, modifier = Modifier.weight(1f), transitionSpec = {
            fadeIn(Motion.tw(150, 60)) togetherWith fadeOut(Motion.tw(80))
        }, label = "styleConfirmation") { copied ->
            Text(stringResource(if (copied) R.string.editor_copied else R.string.editor_ratio),
                style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
        val locked = element.fixedAspect != null
        Tool(R.string.editor_ratio, if (locked) Icons.Default.Lock else Icons.Default.LockOpen, "lock",
            enabled = !element.circular || !locked, active = locked) { draft.toggleLock(element) }
        Tool(R.string.editor_copy, if (copies != 0) Icons.Default.Check else Icons.Default.FormatPaint, "style-copy", active = copies != 0) {
            draft.clipboard = ControlAppearance(element, PadKit.forOverlay(context, draft.layout) != null)
            copies++
        }
        PasteStyle(draft)
        Tool(R.string.editor_reset_style, Icons.Default.RestartAlt, "style-reset",
            enabled = draft.canResetSelection(), onClick = draft::resetSelection)
    }
    HorizontalDivider()
}

@Composable
private fun ArrangementTools(count: Int, onArrange: (Arrange) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val size = (maxWidth / if (count > 2) 8 else 6).coerceIn(36.dp, 44.dp)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.SpaceEvenly) {
        for (mode in Arrange.entries) {
            val (title, icon) = when (mode) {
                Arrange.LEFT -> R.string.editor_left to Icons.Default.AlignHorizontalLeft
                Arrange.CENTER_X -> R.string.editor_center_x to Icons.Default.AlignHorizontalCenter
                Arrange.RIGHT -> R.string.editor_right to Icons.Default.AlignHorizontalRight
                Arrange.TOP -> R.string.editor_top to Icons.Default.AlignVerticalTop
                Arrange.CENTER_Y -> R.string.editor_center_y to Icons.Default.AlignVerticalCenter
                Arrange.BOTTOM -> R.string.editor_bottom to Icons.Default.AlignVerticalBottom
                Arrange.SPACE_X -> R.string.editor_space_x to Icons.Default.HorizontalDistribute
                Arrange.SPACE_Y -> R.string.editor_space_y to Icons.Default.VerticalDistribute
            }
            if (count >= 3 || mode != Arrange.SPACE_X && mode != Arrange.SPACE_Y)
                Tool(title, icon, "arrange-${mode.name.lowercase()}", size = size) { onArrange(mode) }
        }
    }
}

@Composable
internal fun BatchControls(draft: SurfaceDraft) {
    val items = draft.selectedItems
    val count = items.logicalControls().size
    val context = LocalContext.current
    if (count == 0) {
        Text(stringResource(R.string.editor_pick), modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Tool(R.string.flow_duplicate, Icons.Default.ContentCopy, "batch-duplicate", draft.canCopySelection) { draft.duplicateSelection() }
        PasteStyle(draft)
        if (items.any { it.opacity == 0f })
            Tool(R.string.common_restore, Icons.Default.Visibility, "batch-restore") { draft.restoreOpacity(items) }
        Tool(R.string.input_remove_element, Icons.Default.DeleteOutline, "batch-delete") { draft.removeSelection() }
    }
    if (count > 1) {
        HorizontalDivider()
        ArrangementTools(count) { mode -> draft.editSelected { it.arranged(mode) } }
    }
    HorizontalDivider()
    PreviewSliderRow(stringResource(R.string.flow_size_control), draft.scale, draft.scaleRange, step = 5,
        format = { "$it%" }, modifier = Modifier.testTag("input-batch-size")) { draft.scaleSelected(context, it) }
    val mixed = stringResource(R.string.editor_mixed)
    val opacity = items.map { it.opacity }.distinct().singleOrNull()
    PreviewSliderRow(stringResource(R.string.ctrl_opacity), ((opacity ?: .5f) * 100).roundToInt(), 0..100, step = 5,
        format = { if (opacity == null) mixed else "$it%" }, modifier = Modifier.testTag("input-batch-opacity")) { percent ->
        draft.editSelected("batch-opacity") { selection -> selection.map { it.copy(opacity = percent / 100f) } }
    }
    val painted = items.filter { it.kind != InputElementKind.TRACKPAD }
    if (painted.isNotEmpty()) {
        val styles = painted.map { it.displayStyle }.distinct()
        val options = buttonStyles(painted.any { it.hasDefaultStyle }, painted.any { it.isButton })
        val current = styles.singleOrNull()
        val label = stringResource(R.string.theme_custom_background)
        val host = rememberMenuHost()
        SettingsRow(label, null, highlighted = host.open == "batch-style") {
            ChoiceChip(host, "batch-style", label, options, current, emptyText = mixed) { style ->
                draft.editSelected { selection -> selection.map {
                    if (it.kind == InputElementKind.TRACKPAD || style == InputButtonStyle.OUTLINE && !it.isButton ||
                        style == InputButtonStyle.AUTO && !it.hasDefaultStyle) it
                    else it.copy(buttonStyle = style)
                } }
            }
        }
        val decorations = painted.map { it.decoration }
        fun decorate(key: String?, change: (InputDecoration) -> InputDecoration) {
            draft.editSelected(key) { selection -> selection.map {
                if (it.kind == InputElementKind.TRACKPAD) it else it.copy(decoration = change(it.decoration))
            } }
        }
        BackgroundImageField(decorations, null, ::decorate)
        val colors = painted.map { it.backgroundColor }.distinct()
        BackgroundColorField(painted.first(), mixed = colors.size > 1) { color ->
            draft.editSelected { selection -> selection.map {
                if (it.kind == InputElementKind.TRACKPAD) it else it.copy(backgroundColor = color)
            } }
        }
        StrokeFields(decorations, ::decorate)
        Spacer(Modifier.height(6.dp))
    }
}
