package com.droiddeck.launcher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.InputElementKind
import com.droiddeck.launcher.input.InputSurfaceElement
import com.droiddeck.launcher.input.frame
import kotlin.math.roundToInt

internal val LocalSurfaceDraft = staticCompositionLocalOf<SurfaceDraft?> { null }

internal enum class EditorInk { BACKGROUND, BORDER, TEXT }

internal class EditorPalette(val title: String, val initial: Int, private val ink: EditorInk, items: List<InputSurfaceElement>) {
    var current by mutableIntStateOf(initial)
    private val ids = items.map { it.id }.toSet()
    val right = items.isEmpty() || items.frame().let { it.x + it.width / 2 < .5f }

    fun targets(e: InputSurfaceElement) = e.id in ids && e.kind != InputElementKind.TRACKPAD

    fun preview(e: InputSurfaceElement): InputSurfaceElement {
        if (!targets(e)) return e
        val tinted = apply(e, current)
        return if (e.opacity < .2f) tinted.copy(opacity = .65f) else tinted
    }

    fun apply(e: InputSurfaceElement, color: Int): InputSurfaceElement {
        if (!targets(e)) return e
        return when (ink) {
            EditorInk.BACKGROUND -> e.copy(backgroundColor = color)
            EditorInk.BORDER -> e.copy(decoration = e.decoration.copy(strokeColor = color))
            EditorInk.TEXT -> e.copy(labelStyle = e.labelStyle.copy(color = color))
        }
    }
}

@Composable
internal fun EditorColorChip(title: String, color: Int, ink: EditorInk, mixed: Boolean = false, onChange: (Int) -> Unit) {
    val draft = LocalSurfaceDraft.current
    var picking by remember { mutableStateOf(false) }
    fun pick() {
        if (draft != null) {
            val items = draft.selectedItems.filter { ink != EditorInk.TEXT || it.id == draft.selected }
            draft.palette = EditorPalette(title, color, ink, items)
        } else picking = true
    }
    if (mixed) ValueChip(stringResource(R.string.editor_mixed), picking, onClick = ::pick)
    else ColorCube(Color(color), title, onClick = ::pick)
    if (picking) ColorPickerDialog(title, color, onDismiss = { picking = false }, onApply = onChange)
}

@Composable
internal fun EditorColorPanel(colors: EditorPalette, shown: MutableTransitionState<Boolean>, close: () -> Unit, ok: () -> Unit,
    valid: Boolean, scroll: ScrollState, wheel: @Composable () -> Unit, sliders: @Composable () -> Unit,
    hex: @Composable (Modifier) -> Unit, swatch: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().displayCutoutPadding().imePadding().padding(6.dp),
        contentAlignment = AbsoluteAlignment.TopLeft) {
        val density = LocalDensity.current
        val width = (maxWidth * .48f).coerceIn(288.dp, 384.dp).coerceAtMost(maxWidth)
        val limitX = with(density) { (maxWidth - width).toPx() }
        var measured by remember { mutableStateOf(IntSize.Zero) }
        val limitY = (with(density) { maxHeight.toPx() } - measured.height).coerceAtLeast(0f)
        var position by remember { mutableStateOf<Offset?>(null) }
        val origin = position ?: Offset(if (colors.right) limitX else 0f, limitY / 2)
        val start by rememberUpdatedState(origin)
        AnimatedVisibility(visibleState = shown, enter = fadeIn(Motion.tw(165)) + scaleIn(Motion.tw(180), initialScale = .96f),
            exit = fadeOut(Motion.tw(120)), modifier = Modifier.absoluteOffset {
                IntOffset(origin.x.coerceIn(0f, limitX).roundToInt(), origin.y.coerceIn(0f, limitY).roundToInt())
            }.width(width).onSizeChanged { measured = it }) {
            Surface(shape = Shape16, color = MaterialTheme.colorScheme.surfaceColorAtElevation(6.dp), shadowElevation = 8.dp,
                modifier = Modifier.testTag("input-palette")) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).testTag("input-palette-move").pointerInput(limitX, limitY) {
                        var here = Offset.Zero
                        detectDragGestures(onDragStart = { here = start }) { change, delta ->
                            change.consume()
                            here = Offset((here.x + delta.x).coerceIn(0f, limitX), (here.y + delta.y).coerceIn(0f, limitY))
                            position = here
                        }
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.DragIndicator, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Text(colors.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(scroll)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            wheel()
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                swatch()
                                hex(Modifier.fillMaxWidth())
                            }
                        }
                        CompositionLocalProvider(LocalCompactSettings provides true, LocalInputEditor provides true) { sliders() }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(stringResource(R.string.common_cancel), compact = true, modifier = Modifier.weight(1f), onClick = close)
                        PrimaryButton(stringResource(R.string.common_ok), compact = true, enabled = valid, modifier = Modifier.weight(1f),
                            fill = true, onClick = ok)
                    }
                }
            }
        }
    }
}
