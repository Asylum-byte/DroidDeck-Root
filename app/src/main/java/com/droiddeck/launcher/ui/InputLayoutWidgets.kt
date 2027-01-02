package com.droiddeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*

@Composable
internal fun layoutLabel(layout: SavedInputLayout, role: InputRole): String {
    if (layout.id == InputLibraries.OVERLAY && layout.name == "Gamepad") return stringResource(R.string.flow_profile_game)
    val suffix = " / " + role.name.lowercase()
    return if (layout.origin != null && layout.name.endsWith(suffix))
        layout.name.removeSuffix(suffix) + " · " + roleLabel(role) else layout.name
}

@Composable
internal fun InputLayoutRow(layout: SavedInputLayout, role: InputRole, current: Boolean, onEdit: () -> Unit,
    onRename: () -> Unit, onExport: () -> Unit, onDelete: (() -> Unit)?, onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(colors.surface, shape)
        .border(1.dp, if (current) colors.primary.copy(alpha = .65f) else LocalPalette.current.line, shape)
        .padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.width(76.dp).height(46.dp)) { InputLayoutThumbnail(layout, role) }
            Column(Modifier.weight(1f).testTag("layout-rename-${layout.id}").focusRow(onClick = onRename)
                .padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(layoutLabel(layout, role), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Default.DriveFileRenameOutline, stringResource(R.string.input_rename),
                        Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                }
                Text(if (current) stringResource(R.string.input_current_layout) else stringResource(R.string.input_layout_count, layout.elements.size),
                    style = MaterialTheme.typography.bodySmall, color = if (current) colors.primary else colors.onSurfaceVariant)
            }
            if (!current) PadTextButton(onClick = onPick, modifier = Modifier.testTag("layout-use-${layout.id}")) {
                Text(stringResource(R.string.flow_use))
            }
        }
        if (layout.editable) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PadTextButton(onClick = onEdit, modifier = Modifier.weight(1f).testTag("layout-edit-${layout.id}")) {
                Icon(Icons.Default.Edit, null, Modifier.size(17.dp))
                Spacer(Modifier.width(5.dp))
                Text(stringResource(R.string.ctrl_edit))
            }
            PadTextButton(onClick = onExport, modifier = Modifier.weight(1f).testTag("layout-export-${layout.id}")) {
                Icon(Icons.Default.FileUpload, null, Modifier.size(18.dp))
                Spacer(Modifier.width(5.dp))
                Text(stringResource(R.string.screen_key_layout_export))
            }
            if (onDelete != null) HeaderIconButton(stringResource(R.string.input_delete), Icons.Default.DeleteOutline,
                "layout-delete-${layout.id}", Modifier.size(42.dp).testTag("layout-delete-${layout.id}"), onClick = onDelete)
        }
    }
}
@Composable
internal fun InputLayoutThumbnail(layout: SavedInputLayout, role: InputRole) {
    AndroidView(factory = { InputLayoutPreviewView(it) }, modifier = Modifier.width(112.dp).height(76.dp).testTag("layout-preview-${layout.id}"),
        update = { it.update(layout, role) })
}

internal class InputLayoutPreviewView(context: Context) : View(context) {
    private val renderer = InputSurfaceView(context)
    private var sourceHeight = 563
    fun update(layout: SavedInputLayout, role: InputRole) {
        sourceHeight = if (role == InputRole.PRIMARY) 563 else 870
        val primary = role == InputRole.PRIMARY
        val artwork = if (primary) PadKit.forOverlay(context, layout) else null
        val elements = if (artwork != null) OnScreenLayout.editorElements(context, layout, 1000, sourceHeight) else layout.elements
        renderer.updateCustomLayout(elements)
        renderer.updateStyle(layout.style.copy(opacity = 100), artwork)
        renderer.measure(MeasureSpec.makeMeasureSpec(1000, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(sourceHeight, MeasureSpec.EXACTLY))
        renderer.layout(0, 0, 1000, sourceHeight)
        contentDescription = layout.name
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(0, 0, width, height)
        canvas.drawColor(android.graphics.Color.rgb(10, 11, 13))
        val scale = minOf(width / 1000f, height / sourceHeight.toFloat())
        canvas.translate((width - 1000 * scale) / 2, (height - sourceHeight * scale) / 2)
        canvas.scale(scale, scale)
        renderer.draw(canvas)
        canvas.restore()
    }
}

@Composable
internal fun InputColorRow(host: MenuHost, value: Int?, onPick: (Int?) -> Unit) {
    val open = host.open == "layout-color"
    val tints = listOf<Pair<Int?, Int>>(null to R.string.ctrl_tint_gray) + ControllerPrefs.tints
    SettingsRow(stringResource(R.string.ctrl_color), null, highlighted = open) {
        Box {
            ValueChip(tints.firstOrNull { it.first == value }?.second?.let { stringResource(it) }
                ?: stringResource(R.string.ctrl_custom), open, modifier = Modifier.testTag("setting-layout-color")) {
                host.open = if (open) null else "layout-color"
            }
            AnchoredMenu(open, onDismiss = { if (host.open == "layout-color") host.open = null }, title = stringResource(R.string.ctrl_color)) { firstItemFocus ->
                tints.forEachIndexed { index, (color, name) ->
                    MenuItem(stringResource(name), checked = value == color, leading = {
                        Box(Modifier.size(14.dp).background(Color(color ?: GRAY_SWATCH), CircleShape).border(1.dp, Color.White.copy(alpha = .35f), CircleShape))
                    }, focusRequester = if (index == 0) firstItemFocus else null) {
                        onPick(color)
                        host.open = null
                    }
                }
            }
        }
    }
}

private const val GRAY_SWATCH = 0xFF26292E.toInt()
