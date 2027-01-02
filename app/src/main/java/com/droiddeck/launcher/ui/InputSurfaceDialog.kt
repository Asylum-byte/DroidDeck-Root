package com.droiddeck.launcher.ui

import android.app.Presentation
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ControlCamera
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.SmartButton
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.composed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.droiddeck.launcher.R
import com.droiddeck.launcher.FrontEndActivity
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.input.*
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionState

internal data class SurfaceSnapshot(val elements: List<InputSurfaceElement>, val actions: Map<String, InputAction>,
    val clicks: Map<String, InputAction>, val scale: Float, val aspect: Float, val hidden: Set<InputCommand>,
    val gamepad: GamepadScaler?, val safeArea: InputSafeArea, val selection: Set<String>?)

internal class GamepadScaler(private val context: android.content.Context, val width: Int, val height: Int,
    private val layout: SavedInputLayout) {
    private fun generator(scale: Float) = LegacyGamepadLayout(context, width, height, scale = scale)
    val ids = generator(1f).elements().map { it.id }.toSet()
    fun stock(scale: Float) = generator(scale).elements()
    private fun placed(scale: Float) = OnScreenLayout.editorElements(context,
        layout.copy(elements = stock(scale), aspect = 0f, rotated = emptyList(), scale = scale), width, height)
    fun rescale(stored: List<InputSurfaceElement>, from: Float, to: Float) =
        if (PadKit.forOverlay(context, layout) == null || OnScreenLayout.generatedSize(context, layout.copy(elements = stored, scale = from), width, height) != null)
            generator(to).rescale(stored, generator(from))
        else rescaleBetween(stored, placed(from), placed(to), stock(from), stock(to))
    fun reset(stored: List<InputSurfaceElement>) = generator(1f).regenerate(stored).associateBy { it.id }.let { placed -> stored.map { placed[it.id] ?: it } }
}

internal class SurfaceDraft(val layout: SavedInputLayout, val preset: SavedInputBindings, val defaults: List<InputSurfaceElement>? = null,
    private val defaultsFrame: Float = 0f, private var gamepad: GamepadScaler? = null, snap: Boolean = true) {
    val hasGamepad get() = gamepad != null
    val gamepadFrame get() = gamepad?.let { it.width to it.height }
    var elements by mutableStateOf(layout.elements)
    var actions by mutableStateOf(preset.elements)
    var clicks by mutableStateOf(preset.clicks)
    var selected by mutableStateOf<String?>(null)
    var multiple by mutableStateOf<Set<String>?>(null)
        private set
    var area by mutableStateOf(EditorArea())
    var testing by mutableStateOf(false)
    var palette by mutableStateOf<EditorPalette?>(null)
    var finding by mutableStateOf(false)
    var clipboard by mutableStateOf<ControlAppearance?>(null)
    val transparent get() = shown.filter { it.opacity == 0f }.logicalControls()
    val selectedItems get() = multiple?.let { ids -> shown.filter { it.id in ids } }
        ?: shown.firstOrNull { it.id == selected }?.let { shown.groupOf(it) }.orEmpty()
    fun selectMany(ids: Set<String>?) {
        selected = null
        finding = false
        if (ids != null && multiple == null) toolsExpanded = true
        multiple = ids
        lastAssigned = null
        pieceBase = null
    }
    var toolsExpanded by mutableStateOf(false)
    var compactPanel by mutableStateOf(false)
    var dragging by mutableStateOf(false)
    var toolsX by mutableFloatStateOf(-1f)
    var toolsY by mutableFloatStateOf(.02f)
    var panelBounds: PanelBounds? = null
    var imageWindow: ((String, Boolean) -> android.graphics.Path?)? = null
    var cutout by mutableStateOf(Rect())
    var snap by mutableStateOf(snap)
    var grid by mutableIntStateOf(0)
    var hidden by mutableStateOf(layout.style.hidden)
    var safeArea by mutableStateOf(layout.safeArea)
        private set
    var adding by mutableStateOf(false)
    var properties by mutableStateOf(false)
    var clickProperties by mutableStateOf(false)
    var history by mutableStateOf<List<SurfaceSnapshot>>(emptyList())
    var canvas by mutableStateOf(IntSize.Zero)
    var layoutScale by mutableFloatStateOf(layout.scale)
    var aspect by mutableFloatStateOf(layout.aspect)
    private var scaleBase by mutableStateOf<Triple<List<InputSurfaceElement>, List<InputSurfaceElement>, Float>?>(null)
    private var scaleValue by mutableIntStateOf(100)
    private var pieceBase by mutableStateOf<Triple<List<InputSurfaceElement>, List<InputSurfaceElement>, Int>?>(null)
    private var pieceLayout: List<InputSurfaceElement>? = null
    private val piece get() = multiple?.let { ids -> elements.filter { it.id in ids } }
        ?: element?.let { e -> (if (elements.any { it.id == e.id }) elements else shown).groupOf(e) }.orEmpty()
    val scaleRange get() = if (piece.isEmpty()) 80..125 else 50..200
    private val rescales get() = gamepad?.let { pad -> elements.any { it.id in pad.ids } } == true
    val scale get() = when {
        piece.isNotEmpty() -> pieceBase?.takeIf { it.second == piece && pieceLayout == elements }?.third ?: 100
        scaleBase?.second == elements -> scaleValue
        rescales -> ((if (canvas.width > 0 && canvas.height > 0 && aspect > 0f && (aspect < 1f) != (canvasAspect < 1f))
            OnScreenLayout.oriented(layout, canvas.width, canvas.height).scale else layoutScale) * 100).roundToInt()
        else -> 100
    }
    val positioned get() = (if (rescales) gamepad!!.reset(elements) else defaults?.let { elements.withPositionsOf(refit(it, defaultsFrame)) })
        ?.takeIf { it != elements || rescales && layoutScale != 1f }

    private fun refit(placed: List<InputSurfaceElement>, from: Float): List<InputSurfaceElement> {
        if (from <= 0f || aspect <= 0f || abs(from / aspect - 1f) < .01f) return placed
        return OnScreenLayout.fit(placed, from, 1f, (aspect * 1000).roundToInt().coerceAtLeast(1), 1000, Rect())
    }
    val element get() = elements.firstOrNull { it.id == selected } ?: shown.firstOrNull { it.id == selected }
    val dirty get() = elements != layout.elements || actions != preset.elements || clicks != preset.clicks || layoutScale != layout.scale ||
        aspect != layout.aspect || hidden != layout.style.hidden || safeArea != layout.safeArea
    private var lastAssigned: String? = null
    fun checkpoint() {
        lastAssigned = null
        history = (history + SurfaceSnapshot(elements, actions, clicks, layoutScale, aspect, hidden, gamepad, safeArea, multiple)).takeLast(40)
    }
    fun changeSafeArea(area: InputSafeArea, side: SafeEdge? = null) {
        if (area == safeArea) return
        val margin = area.marginDp != safeArea.marginDp || area.margins != safeArea.margins
        val key = "margin/$side"
        if (!margin || lastAssigned != key) checkpoint()
        if (margin) lastAssigned = key
        safeArea = area
    }
    fun undo() {
        val saved = history.lastOrNull() ?: return
        lastAssigned = null
        elements = saved.elements
        actions = saved.actions
        clicks = saved.clicks
        layoutScale = saved.scale
        aspect = saved.aspect
        hidden = saved.hidden
        safeArea = saved.safeArea
        gamepad = saved.gamepad
        if (multiple != null) multiple = saved.selection ?: multiple.orEmpty().intersect(elements.map { it.id }.toSet())
        if (selected != null && elements.none { it.id == selected }) selected = null
        scaleBase = null
        pieceBase = null
        pieceLayout = null
        history = history.dropLast(1)
    }
    private val rotated get() = canvas.width > 0 && canvas.height > 0 && shown.isNotEmpty() && aspect > 0f && (aspect < 1f) != (canvasAspect < 1f)

    private fun adoptDisplayedFrame(context: android.content.Context): Boolean {
        if (!rotated) return false
        val open = toolsExpanded
        beginEdit(shown, canvasAspect, gamepad?.let { GamepadScaler(context, canvas.width, canvas.height, layout) })
        toolsExpanded = open
        return true
    }

    fun beginEdit(displayed: List<InputSurfaceElement>, aspect: Float, scaler: GamepadScaler? = gamepad) {
        checkpoint()
        if (multiple == null) toolsExpanded = false
        elements = OnScreenLayout.editorFrame(layout.copy(elements = elements), displayed)
        if (this.aspect > 0f && aspect > 0f && (this.aspect < 1f) != (aspect < 1f)) layoutScale = OnScreenLayout.oriented(layout, (aspect * 1000).roundToInt(), 1000).scale
        this.aspect = aspect
        scaler?.let { gamepad = it }
    }
    fun scaleAll(context: android.content.Context, percent: Int) {
        val adopted = adoptDisplayedFrame(context)
        val base = scaleBase?.takeIf { it.second == elements } ?: Triple(elements, elements, if (rescales) layoutScale else 0f).also { if (!adopted) checkpoint() }
        val factor = percent / 100f
        val pad = gamepad
        elements = if (base.third > 0f && pad != null) {
            layoutScale = factor
            val others = base.first.filterNot { it.id in pad.ids }.scaled(factor / base.third).associateBy { it.id }
            pad.rescale(base.first, base.third, factor).map { others[it.id] ?: it }
        } else base.first.scaled(factor)
        scaleValue = percent; scaleBase = Triple(base.first, elements, base.third)
    }
    fun scaleSelected(context: android.content.Context, percent: Int) {
        if (selectedItems.isEmpty()) return
        val adopted = adoptDisplayedFrame(context)
        val base = pieceBase?.takeIf { it.second == piece && pieceLayout == elements } ?: run {
            if (!adopted && canvas.width > 0 && canvas.height > 0 && shown.isNotEmpty()) {
                val open = toolsExpanded
                beginEdit(shown, canvasAspect)
                toolsExpanded = open
            } else if (!adopted) checkpoint()
            val start = piece.ifEmpty { return }
            Triple(start, start, 100)
        }
        val box = base.first.fitScale(percent / 100f, area)
        val resized = base.first.inFrame(box)
        val byId = resized.associateBy { it.id }
        elements = elements.map { byId[it.id] ?: it }
        pieceBase = Triple(base.first, resized, (box.width / base.first.frame().width * 100).roundToInt())
        pieceLayout = elements
    }
    var shown by mutableStateOf<List<InputSurfaceElement>>(emptyList())
    private val canvasAspect get() = canvas.width.toFloat() / canvas.height.coerceAtLeast(1)
    /** The orientation on screen; [aspect] keeps the saved frame until an edit adopts the screen's. */
    val shownAspect get() = if (canvas.width > 0 && canvas.height > 0) canvasAspect else aspect

    private fun stored(id: String): Boolean {
        if (elements.any { it.id == id }) return true
        if (shown.none { it.id == id }) return false
        beginEdit(shown, canvasAspect)
        return true
    }

    fun missing(context: android.content.Context): List<InputSurfaceElement> {
        val pad = gamepad ?: return emptyList()
        if (canvas.width <= 0 || canvas.height <= 0) return emptyList()
        val ids = shown.map { it.id }.toSet()
        return OnScreenLayout.editorElements(context, layout.copy(elements = pad.stock(layoutScale), aspect = 0f, rotated = emptyList(), scale = layoutScale),
            canvas.width, canvas.height).filter { it.id !in ids }
    }

    fun restore(context: android.content.Context, element: InputSurfaceElement) {
        val legacy = gamepad?.stock(layoutScale)?.firstOrNull { it.id == element.id }
        val generated = OnScreenLayout.generatedSize(context, layout.copy(elements = elements), canvas.width, canvas.height) != null
        if (generated && legacy != null) { checkpoint(); elements = elements + legacy }
        else { beginEdit(shown, canvasAspect); elements = elements + element }
        if (element.id == "builtin:keyboard" && actions[element.id] == null) actions = actions + (element.id to InputAction.Command(InputCommand.KEYBOARD))
        selected = element.id
    }

    private val displayedFrame get() = OnScreenLayout.editorFrame(layout.copy(elements = elements), shown)
    private val occupied get() = shown.takeIf { it.isNotEmpty() && shownAspect > 0f && abs(aspect / shownAspect - 1f) < .01f } ?: elements
    val canAdd get() = (if (rotated) displayedFrame else elements).size < 64

    fun add(context: android.content.Context, kind: InputElementKind, binding: InputAction.Keys? = null) {
        if (!canAdd) return
        if (!adoptDisplayedFrame(context)) checkpoint()
        val ratio = aspect.takeIf { it > 0f } ?: shownAspect.takeIf { it > 0f } ?: 1f
        val size = if (kind.control.dimensions == 2) .3f else .15f
        val w = (size / maxOf(1f, ratio)).coerceAtLeast(.03f)
        val h = (size * minOf(1f, ratio)).coerceAtLeast(.03f)
        val name = "${context.getString(kind.label())} ${elements.count { it.kind == kind } + 1}"
        val fresh = InputSurfaceElement(kind.control, (1f - w) / 2, (1f - h) / 2, w, h, newInputId(), kind, name,
            buttonStyle = if (kind == InputElementKind.TRACKPAD) InputButtonStyle.AUTO else InputButtonStyle.GLASS,
            followBinding = kind == InputElementKind.BUTTON || kind == InputElementKind.TRIGGER)
        val element = if (binding != null) fresh.withBindingLabel(context, binding, null) else fresh
        if (binding != null) actions = actions + (element.id to binding)
        val neighbours = if (layout.screen == InputLayoutScreen.SECONDARY && element.isButton)
            occupied.filterNot { it.kind == InputElementKind.TRACKPAD } else occupied
        elements = elements + element.placedNear(neighbours)
        selected = element.id
    }

    fun remove(id: String) {
        if (elements.any { it.id == id }) checkpoint() else stored(id)
        elements = elements.filterNot { it.id == id }; actions = actions - id; clicks = clicks - id; selected = null
    }

    fun finishAdjustment() { lastAssigned = null }

    fun update(element: InputSurfaceElement, checkpointed: Boolean = false) {
        val existing = elements.firstOrNull { it.id == element.id }
        if (existing == element) return
        if (existing != null && element.circular && existing.fixedAspect != 1f && element.fixedAspect == 1f &&
            shown.any { it.id == element.id }) {
            if (!checkpointed) beginEdit(shown, shownAspect)
            val current = elements.first { it.id == element.id }
            val fitted = element.copy(x = current.x, y = current.y, width = current.width, height = current.height)
                .fitAspect(shownAspect, area).bounded()
            elements = elements.map { if (it.id == fitted.id) fitted else it }
            pieceBase = null
            return
        }
        if (existing == null && !stored(element.id)) return
        if (existing != null && !checkpointed) {
            val imageChanged = existing.image != element.image || existing.imageCrop != element.imageCrop ||
                existing.decoration.backgroundImage != element.decoration.backgroundImage || existing.decoration.crop != element.decoration.crop
            val key = when {
                imageChanged -> null
                existing.turboSettings.rate != element.turboSettings.rate -> "rate/${element.id}"
                existing.turboSettings.count != element.turboSettings.count -> "count/${element.id}"
                else -> "look/${element.id}"
            }
            if (key == null || lastAssigned != key) { checkpoint(); lastAssigned = key }
        }
        val base = pieceBase?.takeIf { it.second == piece && pieceLayout == elements }
        val groupLook = element.dpadPiece && existing != null &&
            (element.buttonStyle != existing.buttonStyle || element.buttonShape != existing.buttonShape ||
                element.opacity != existing.opacity || element.backgroundColor != existing.backgroundColor ||
                element.decoration != existing.decoration)
        elements = elements.map {
            when {
                it.id == element.id -> element
                groupLook && it.dpadPiece -> it.copy(buttonStyle = element.buttonStyle, buttonShape = element.buttonShape,
                    opacity = element.opacity, backgroundColor = element.backgroundColor, decoration = element.decoration)
                else -> it
            }
        }
        if (base != null) {
            val updated = piece
            pieceBase = Triple(updated.withPositionsOf(base.first), updated, base.third)
            pieceLayout = elements
        }
    }

    /** A D-pad arm is part of one control and can't be copied on its own. */
    fun canDuplicate(e: InputSurfaceElement): Boolean {
        if (e.dpadPiece) return false
        val frame = if (rotated || elements.none { it.id == e.id }) displayedFrame else elements
        return frame.size < 64 && frame.any { it.id == e.id }
    }

    /** Adds a copy of [id] next to it, doing what the original does, and selects it. */
    fun duplicate(context: android.content.Context, id: String) {
        val original = (elements.firstOrNull { it.id == id } ?: shown.firstOrNull { it.id == id })?.takeIf(::canDuplicate) ?: return
        if (!adoptDisplayedFrame(context)) {
            if (elements.any { it.id == id }) checkpoint() else if (!stored(id)) return
        }
        val frame = occupied
        val source = frame.firstOrNull { it.id == id } ?: original
        val placed = original.copy(x = source.x, y = source.y, width = source.width, height = source.height).bounded().placedNear(frame, source)
        val copy = makeCopy(area.place(placed, placed.x, placed.y))
        elements = elements + copy
        selected = copy.id
    }

    /** Sets what [id] does (or, with [click], what clicking it does), keeping one undo step per control. */
    fun assign(id: String, action: InputAction, click: Boolean, context: android.content.Context, kit: PadKit?) {
        val e = elements.firstOrNull { it.id == id } ?: shown.firstOrNull { it.id == id } ?: return
        if (if (click) clickAction(e) == action else action(e) == action) return
        val key = "$id/$click"
        if (lastAssigned != key) { checkpoint(); lastAssigned = key }
        stored(id)
        if (click) clicks = clicks + (id to action) else {
            actions = actions + (id to action)
            if (e.followBinding) update(e.withBindingLabel(context, action, kit), checkpointed = true)
        }
    }

    private val originalLooks = defaults.orEmpty().associateBy { it.id }
    private fun resetLook(e: InputSurfaceElement): InputSurfaceElement {
        val base = originalLooks[e.id]
        return e.copy(opacity = base?.opacity ?: 1f, buttonStyle = base?.buttonStyle ?:
            if (e.kind == InputElementKind.TRACKPAD) InputButtonStyle.AUTO else InputButtonStyle.GLASS,
            buttonShape = base?.buttonShape ?: InputButtonShape.ROUNDED, lockedAspect = base?.lockedAspect,
            backgroundColor = base?.backgroundColor, decoration = base?.decoration ?: InputDecoration.DEFAULT,
            labelStyle = base?.labelStyle ?: InputLabelStyle.DEFAULT, showLabel = base?.showLabel ?: true,
            dpadStyle = base?.dpadStyle ?: InputDpadStyle.CROSS, image = base?.image.orEmpty(), imageCrop = base?.imageCrop,
            icon = base?.icon ?: e.icon)
    }
    val hasCustomLook get() = elements.any { resetLook(it) != it }
    fun canResetSelection() = selectedItems.any { resetLook(it) != it }
    fun resetSelection() = editSelected { items -> items.map(::resetLook) }

    fun resetControls(context: android.content.Context, positions: Boolean, styles: Boolean) {
        val adopted = positions && adoptDisplayedFrame(context)
        if (!adopted) checkpoint()
        if (positions) positioned?.let { elements = it; if (rescales) layoutScale = 1f }
        if (styles) elements = elements.map(::resetLook)
        pieceBase = null
        scaleBase = null
    }

    fun editSelected(key: String? = null, change: (List<InputSurfaceElement>) -> List<InputSurfaceElement>) {
        val source = selectedItems
        if (source.isEmpty()) return
        val result = change(source)
        if (source == result) return
        val geometry = result.zip(source).any { (a, b) -> a.x != b.x || a.y != b.y || a.width != b.width || a.height != b.height }
        val adopt = geometry || source.any { item -> elements.none { it.id == item.id } }
        if (adopt) beginEdit(shown, shownAspect) else if (key == null || lastAssigned != key) checkpoint()
        lastAssigned = key
        val changes = result.associateBy { it.id }
        elements = elements.map { e ->
            val item = changes[e.id] ?: return@map e
            if (geometry) item.bounded() else item.copy(x = e.x, y = e.y, width = e.width, height = e.height)
        }
    }

    fun paste() {
        val look = clipboard ?: return
        editSelected { selected -> selected.map { look.applyTo(it, shownAspect, area) } }
    }

    fun toggleLock(element: InputSurfaceElement) {
        if (element.circular && element.fixedAspect != null) return
        val lock = element.fixedAspect == null
        editSelected { group -> group.map { e ->
            when {
                !lock -> e.copy(lockedAspect = null)
                e.circular -> e.copy(lockedAspect = 1f).fitAspect(shownAspect, area)
                else -> e.copy(lockedAspect = e.width * shownAspect / e.height)
            }
        } }
    }

    fun restoreOpacity(items: List<InputSurfaceElement>) {
        val ids = items.filter { it.opacity == 0f }.map { it.id }.toSet()
        if (ids.isEmpty()) return
        if (ids.any { id -> elements.none { it.id == id } }) beginEdit(shown, shownAspect) else checkpoint()
        elements = elements.map { if (it.id in ids) it.copy(opacity = 1f) else it }
    }

    fun removeSelection() {
        val ids = multiple?.takeIf { it.isNotEmpty() } ?: return
        beginEdit(shown, shownAspect)
        elements = elements.filterNot { it.id in ids }
        actions = actions - ids
        clicks = clicks - ids
        selectMany(emptySet())
    }

    val canCopySelection get() = selectedItems.isNotEmpty() && displayedFrame.size + selectedItems.size <= 64

    fun duplicateSelection() {
        if (!canCopySelection) return
        val picked = selectedItems
        val frame = picked.frame()
        val dest = frame.placedNear(shown, frame)
        val target = area.place(frame, dest.x, dest.y)
        beginEdit(shown, shownAspect)
        val copies = picked.inFrame(target).map { e -> makeCopy(e) }
        elements = elements + copies
        selectMany(copies.map { it.id }.toSet())
    }

    private fun makeCopy(original: InputSurfaceElement): InputSurfaceElement {
        val copy = original.copy(id = newInputId(), control = original.kind.control,
            buttonStyle = if (original.buttonStyle == InputButtonStyle.AUTO && original.id.startsWith("legacy:") && layout.overlay &&
                (original.isButton || original.kind == InputElementKind.STICK)) InputButtonStyle.GLASS else original.buttonStyle)
        fun resolved(action: InputAction) = if (action is InputAction.Native && action.target == null && original.kind != InputElementKind.DPAD)
            InputAction.Native(original.control) else action
        actions = actions + (copy.id to (resolved(action(original)).takeIf { it.validFor(copy) } ?: InputAction.Disabled))
        if (copy.hasClick) clickAction(original).takeIf { it.validForClick() }?.let { clicks = clicks + (copy.id to it) }
        return copy
    }
    fun action(e: InputSurfaceElement) = preset.copy(elements = actions).action(e)
    fun clickAction(e: InputSurfaceElement) = preset.copy(elements = actions, clicks = clicks).clickAction(e)
}

@Composable
internal fun InputSurfaceDialog(profile: String, onDismiss: () -> Unit, onChanged: () -> Unit,
    role: InputRole = InputRole.SECONDARY, layoutId: String? = null, bindingsId: String? = null, initialSelection: String? = null,
    scope: String? = null, gameEdit: GameInputEdit? = null) {
    val context = LocalContext.current
    val host = LocalInputActivity.current ?: context.findActivity() as? ComponentActivity
    val library = remember { InputLibraries.read(context) }
    val savedLayout = remember { library.layouts.first { it.id == (layoutId ?: library.profile(profile).parts.getValue(role).layout) } }
    val savedBindings = remember {
        val id = bindingsId ?: library.profile(profile).binding(role)
        library.bindings.firstOrNull { it.id == id } ?: SavedInputBindings(id, savedLayout.name, false, savedLayout.id)
    }
    val layoutUsers = if (gameEdit == null) library.usersOfLayout(savedLayout.id).size else 1
    val bindingUsers = if (gameEdit == null) library.usersOfBindings(savedBindings.id).size else 1
    val draft = remember {
        val (display, metrics) = InputLibraries.primaryDisplay(context)
        val gamepad = savedLayout.elements.takeIf { e -> e.any { it.id.startsWith("legacy:") } }?.let {
            val (w, h) = OnScreenLayout.generatedSize(context, savedLayout, metrics.widthPixels, metrics.heightPixels) ?: (metrics.widthPixels to metrics.heightPixels)
            GamepadScaler(display, w, h, savedLayout)
        }
        val defaults = InputLibraries.defaultPositions(context, library, savedLayout)
        SurfaceDraft(savedLayout, savedBindings, defaults?.first, defaults?.second ?: 0f, gamepad, ControllerPrefs.snap(context))
            .also { it.grid = ControllerPrefs.editorGrid(context); it.selected = initialSelection }
    }
    val manager = remember { context.getSystemService(DisplayManager::class.java) }
    var revision by remember { mutableIntStateOf(0) }
    var discard by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val target = remember(revision, role) {
        if (host is SessionActivity) host.inputEditorDisplay(role)
        else if (role == InputRole.PRIMARY) host?.window?.decorView?.display
        else {
            val displays = SecondScreenDisplays.available(manager, host?.window?.decorView?.display?.displayId ?: Display.DEFAULT_DISPLAY)
            manager.getDisplay(displays.firstOrNull { it.id == SessionState.secondScreenDisplay }?.id ?: displays.firstOrNull()?.id ?: -1)
        }
    }
    val remote = target != null && target.displayId != host?.window?.decorView?.display?.displayId
    if (host is FrontEndActivity && role == InputRole.PRIMARY && !remote) DisposableEffect(host) {
        val previous = host.requestedOrientation
        val gameOrientation = SessionPrefs.orientation(host)
        if (previous == ActivityInfo.SCREEN_ORIENTATION_USER) host.requestedOrientation = gameOrientation
        onDispose {
            if (previous == ActivityInfo.SCREEN_ORIENTATION_USER && host.requestedOrientation == gameOrientation)
                host.requestedOrientation = previous
        }
    }
    fun leave() { if (draft.dirty) discard = true else onDismiss() }
    fun save() {
        if (!draft.dirty) {
            onDismiss()
            return
        }
        fun change(library: InputLibrary, layoutId: String, bindingsId: String): InputLibrary {
            val layout = library.layouts.first { it.id == layoutId }
            check(layout.editable)
            val bindings = library.bindings.firstOrNull { it.id == bindingsId }
                ?: savedBindings.also { check(it.id == bindingsId && it.compatible(layout)) }
            // A name cleared while typing keeps the control's earlier name rather than failing the save.
            val named = draft.elements.map { e -> if (e.name.isNotBlank()) e
                else if (e.followBinding && draft.action(e) != InputAction.Disabled)
                    e.withBindingLabel(context, draft.action(e), PadKit.forOverlay(context, layout))
                else e.copy(name = savedLayout.elements.firstOrNull { it.id == e.id }?.name?.takeIf { it.isNotBlank() } ?: e.control.label) }
            val framed = OnScreenLayout.withFrame(context, layout, named, draft.aspect, draft.layoutScale, draft.gamepadFrame)
            return library.withLayout(framed.copy(style = framed.style.copy(hidden = draft.hidden), safeArea = draft.safeArea)).withPreset(bindings.copy(
                    elements = draft.actions.filterKeys { id -> draft.elements.any { it.id == id } },
                    clicks = draft.clicks.filterKeys { id -> draft.elements.any { it.id == id && it.hasClick } },
                ))
        }
        var forked: String? = null
        runCatching {
            InputLibraries.update(context) { latest ->
                if (gameEdit == null) change(latest, savedLayout.id, savedBindings.id)
                else gameEdit.apply(latest) { editable, part ->
                    forked = requireNotNull(part.layout).takeIf { it != savedLayout.id }
                    change(editable, requireNotNull(part.layout), part.bindings)
                }
            }
        }.onSuccess {
            forked?.let { com.droiddeck.launcher.input.AirTriggerPrefs.copyLayout(context, savedLayout.id, it) }
            onChanged(); onDismiss()
        }.onFailure { failure = it.message ?: context.getString(R.string.input_save_failed) }
    }
    DisposableEffect(manager) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) { revision++ }
            override fun onDisplayRemoved(id: Int) { revision++ }
            override fun onDisplayChanged(id: Int) = Unit
        }
        manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager.unregisterDisplayListener(listener) }
    }
    if (remote && host != null) DisposableEffect(target!!.displayId, host) {
        val presentation = SurfaceEditorPresentation(host, target, transparent = host is SessionActivity && role == InputRole.PRIMARY) {
            SurfaceCanvas(draft, transparent = host is SessionActivity && role == InputRole.PRIMARY)
        }
        (host as? SessionActivity)?.inputWindowShown(target.displayId)
        runCatching { presentation.show() }.onFailure { failure = it.message }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !host.screenIsOff()) presentation.hide()
            if (event == Lifecycle.Event.ON_START) runCatching { presentation.show() }
        }
        host.lifecycle.addObserver(observer)
        onDispose {
            host.lifecycle.removeObserver(observer)
            presentation.dismiss()
            (host as? SessionActivity)?.inputWindowClosed(target.displayId)
        }
    }
    val editorFullscreen = if (host is SessionActivity && role == InputRole.PRIMARY && !remote)
        host.hidesSessionSystemBars(LocalConfiguration.current.orientation) else true
    // Compose 1.6 custom dialog sizing subtracts system bars even when they are hidden.
    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = false)) {
        val editorWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(editorWindow, editorFullscreen) {
            editorWindow?.prepareInputEditor(editorFullscreen)
            if (host is SessionActivity && role == InputRole.PRIMARY) editorWindow?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            onDispose { }
        }
        Surface(Modifier.fillMaxSize(), color = if (host is SessionActivity && role == InputRole.PRIMARY && !draft.properties && !remote)
            androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.surface) {
            val element = draft.element
            BackHandler {
                when {
                    draft.palette != null -> draft.palette = null
                    draft.testing -> draft.testing = false
                    draft.finding -> draft.finding = false
                    draft.multiple != null -> draft.selectMany(null)
                    draft.properties -> draft.properties = false
                    else -> leave()
                }
            }
            when {
                draft.properties && element != null -> {
                    var properties by remember(element.id) { mutableStateOf(element) }
                    InputActionEditor(if (draft.clickProperties) InputControl.A else element.control,
                        if (draft.clickProperties) draft.clickAction(element) else draft.action(element),
                        if (draft.clickProperties) stringResource(R.string.input_click_name, element.name) else element.name,
                        onBack = { draft.properties = false }, element = element, click = draft.clickProperties,
                        properties = { action ->
                            if (!draft.clickProperties) InputElementProperties(properties, action) { properties = it }
                            if (layoutUsers > 1) Text(stringResource(R.string.input_editor_shared, layoutUsers),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 12.dp))
                        }, detail = if (bindingUsers > 1) stringResource(R.string.input_shared_detail, savedBindings.name, bindingUsers)
                            else "${library.profile(profile).name} · ${roleLabel(role)}", onSave = { action ->
                            draft.checkpoint()
                            if (draft.clickProperties) draft.clicks = draft.clicks + (element.id to action) else draft.actions = draft.actions + (element.id to action)
                            val edited = properties.copy(name = properties.name.trim().ifBlank { element.name })
                            draft.update(if (draft.clickProperties) edited else edited.withBindingLabel(context, action,
                                PadKit.forOverlay(context, savedLayout)), checkpointed = true)
                            draft.properties = false
                        })
                }
                target == null -> SettingsPage(rememberMenuHost(), savedLayout.name, ::leave) {
                    Text(stringResource(R.string.input_display_unavailable))
                    PrimaryButton(stringResource(R.string.input_editor_done)) { save() }
                }
                remote -> SettingsPage(rememberMenuHost(), stringResource(R.string.input_editor_remote), ::leave,
                    lede = if (layoutUsers > 1) stringResource(R.string.input_editor_shared, layoutUsers) else savedLayout.name) {
                    SurfaceToolbar(draft, ::save, ::leave)
                    SurfaceSelection(draft)
                }
                else -> Box(Modifier.fillMaxSize().then(if (editorFullscreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.systemBars))) {
                    val session = (host as? SessionActivity)?.takeIf { role == InputRole.PRIMARY }
                    var frame by remember(session) { mutableStateOf(session?.inputEditorFrame()) }
                    if (session != null) DisposableEffect(session) {
                        val stop = session.watchInputEditorFrame { frame = session.inputEditorFrame() }
                        onDispose { stop() }
                    }
                    val bounds = frame?.let { Modifier.onScreenFrame(it) } ?: Modifier.fillMaxSize()
                    val transparent = host is SessionActivity && role == InputRole.PRIMARY
                    val visible by animateFloatAsState(if (draft.testing || draft.palette != null) 0f else 1f, Motion.tw(150), label = "editingTools")
                    SurfaceCanvas(draft, transparent, bounds.graphicsLayer { alpha = if (draft.testing) 0f else 1f },
                        session?.inputEditorInsets()?.takeIf { frame != null })
                    Box(Modifier.fillMaxSize().displayCutoutPadding().layout { measurable, constraints ->
                        val panel = measurable.measure(constraints)
                        layout(panel.width, panel.height) {
                            if (visible > 0f) panel.place(0, 0)
                        }
                    }.graphicsLayer {
                        alpha = visible
                        scaleX = .97f + .03f * visible
                        scaleY = scaleX
                    }) {
                        CompositionLocalProvider(LocalSurfaceDraft provides draft) {
                            val selected = draft.element
                            if (selected != null) DockedElementPanel(draft, selected, ::save, scope)
                            else FloatingSurfaceTools(draft, ::save, ::leave, scope)
                        }
                    }
                    draft.palette?.let { colors ->
                        ColorPickerDialog(colors.title, colors.initial, onDismiss = { draft.palette = null }, editor = colors) { color ->
                            draft.editSelected { selected -> selected.map { colors.apply(it, color) } }
                        }
                    }
                    AnimatedVisibility(draft.testing, enter = fadeIn(Motion.tw(150)), exit = fadeOut(Motion.tw(100))) {
                        Surface(Modifier.fillMaxSize(), color = Color.Transparent) {
                            LayoutTestMode(draft, role, bounds, transparent)
                        }
                    }
                }
            }
        }
    }
    if (draft.adding) AddControlDialog(draft)
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text(stringResource(R.string.input_editor_discard)) },
        confirmButton = { PadTextButton(onClick = onDismiss) { Text(stringResource(R.string.common_ok)) } },
        dismissButton = { PadTextButton(onClick = { discard = false }) { Text(stringResource(R.string.common_cancel)) } })
    failure?.let { AlertDialog(onDismissRequest = { failure = null }, title = { Text(stringResource(R.string.input_save_failed)) }, text = { Text(it) },
        confirmButton = { PadTextButton(onClick = { failure = null }) { Text(stringResource(R.string.common_ok)) } }) }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun AddControlDialog(draft: SurfaceDraft) {
    val context = LocalContext.current
    var keyboard by remember { mutableStateOf(false) }
    fun finish() {
        draft.adding = false
        draft.toolsExpanded = false
        draft.compactPanel = false
    }
    if (keyboard) {
        ActionKeyPicker(emptyList(), { draft.adding = false }) { binding ->
            draft.add(context, InputElementKind.BUTTON, binding)
            finish()
        }
        return
    }
    val shown = rememberShown { draft.adding = false }
    val close = { shown.targetState = false }
    val palette = LocalPalette.current
    val missing = remember(draft.elements, draft.canvas) { draft.missing(context) }
    val kit = remember(draft.layout) { PadKit.forOverlay(context, draft.layout) }
    AppDialog(shown, close, "addControl", wide = false, maxWidth = 460.dp) {
        DialogTitleRow(stringResource(R.string.input_add_element), close)
        val choices = listOf(InputElementKind.BUTTON, null, InputElementKind.STICK, InputElementKind.DPAD,
            InputElementKind.TRACKPAD, InputElementKind.TRIGGER)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (pair in choices.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                for (kind in pair) {
                    val icon = when (kind) {
                        InputElementKind.BUTTON -> Icons.Default.RadioButtonChecked
                        InputElementKind.STICK -> Icons.Default.ControlCamera
                        InputElementKind.DPAD -> Icons.Default.Gamepad
                        InputElementKind.TRACKPAD -> Icons.Default.TouchApp
                        InputElementKind.TRIGGER -> Icons.Default.SmartButton
                        null -> Icons.Default.Keyboard
                    }
                    Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp).background(palette.surface, Shape12)
                        .focusRow(Shape12) {
                            if (kind == null) keyboard = true else {
                                draft.add(context, kind)
                                finish()
                            }
                        }.padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, Modifier.size(22.dp), tint = palette.primary)
                        Text(stringResource(kind?.label() ?: R.string.input_keyboard_key), style = MaterialTheme.typography.labelLarge,
                            color = palette.onBackground)
                    }
                }
            }
        }
        if (missing.isNotEmpty()) {
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (element in missing) SecondaryButton(kit?.name(element.control)?.takeIf { element.name == element.control.label } ?: element.name,
                    compact = true) { draft.restore(context, element); finish() }
            }
        }
    }
}

@Composable
private fun SurfaceCanvas(draft: SurfaceDraft, transparent: Boolean = false, modifier: Modifier = Modifier.fillMaxSize(),
    sessionInsets: android.graphics.Rect? = null) {
    AndroidView(factory = { InputSurfaceEditorView(it) }, modifier = modifier.testTag("input-layout-canvas"),
        update = { view ->
            view.setBackgroundColor(if (transparent) android.graphics.Color.TRANSPARENT else android.graphics.Color.rgb(10, 11, 13))
            view.onArea = { draft.area = it }
            view.onCutout = { draft.cutout = it }
            view.onDisplayed = { draft.shown = it }
            view.sessionInsets = sessionInsets
            draft.imageWindow = view::imageWindow
            view.style = draft.layout.style.copy(hidden = emptySet())
            view.display(draft.layout.copy(scale = draft.layoutScale, safeArea = draft.safeArea), draft.aspect, draft.elements)
            view.showSafeArea = draft.toolsExpanded && draft.selected == null
            view.selected = draft.selected; view.snap = draft.snap
            view.isEnabled = !draft.properties && !draft.adding && !draft.testing && draft.palette == null
            view.colorPreview = draft.palette
            view.multiple = draft.multiple
            view.findTransparent = draft.finding
            view.onMultiple = { draft.selectMany(it) }
            view.grid = if (draft.grid > 0) 1f / draft.grid else 0f
            view.onSelect = { if (!draft.properties) { draft.finding = false; draft.selected = it } }
            view.onBeginEdit = { e, w, h -> draft.beginEdit(e, w.toFloat() / h, if (draft.hasGamepad) GamepadScaler(view.context, w, h, draft.layout) else null) }
            view.onDraggingChanged = { draft.dragging = it }
            view.onResize = { w, h -> draft.canvas = IntSize(w, h) }
            view.onChange = { changed -> if (!draft.properties) changed.associateBy { it.id }.let { byId -> draft.elements = draft.elements.map { byId[it.id] ?: it } } }
        })
}

internal data class PanelBounds(val docked: Boolean, val rect: ComposeRect)

private class SliderPreview {
    var active by mutableStateOf<Any?>(null)
    var bounds by mutableStateOf(ComposeRect.Zero)
}

private val LocalSliderPreview = staticCompositionLocalOf<SliderPreview?> { null }

@Composable
internal fun PreviewSliderRow(label: String, value: Int, range: IntRange, step: Int = 1,
    format: (Int) -> String, modifier: Modifier, valueModifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    val preview = LocalSliderPreview.current
    val owner = remember { Any() }
    var row by remember { mutableStateOf(ComposeRect.Zero) }
    fun finish() {
        if (preview?.active === owner) preview.active = null
    }
    DisposableEffect(preview) { onDispose { finish() } }
    SliderRow(label, null, value, range, step, format = format, modifier = modifier.onGloballyPositioned {
        row = it.boundsInRoot()
        if (preview?.active === owner) preview.bounds = row
    }, onDragging = { dragging ->
        if (dragging && preview != null && !row.isEmpty) {
            preview.bounds = row
            preview.active = owner
        } else finish()
    }, valueModifier = valueModifier, onChange = onChange)
}

@Composable
private fun EditorPanel(draft: SurfaceDraft, docked: Boolean, modifier: Modifier,
    press: MutableInteractionSource? = null, content: @Composable () -> Unit) {
    val from = remember { draft.panelBounds?.takeIf { it.docked != docked }?.rect }
    var to by remember { mutableStateOf<ComposeRect?>(null) }
    val preview = remember { SliderPreview() }
    val isolate by animateFloatAsState(if (preview.active != null) 1f else 0f,
        Motion.tw(if (preview.active != null) 100 else 160), label = "editorSliderPreview")
    val pressed = press?.collectIsPressedAsState()?.value == true
    val highlight by animateColorAsState(if (pressed) MaterialTheme.colorScheme.onSurface.copy(alpha = .08f) else Color.Transparent,
        Motion.tw(if (pressed) 75 else 140), label = "editorToolPress")
    val progress = remember { Animatable(if (from == null) 1f else 0f) }
    val moving by remember {
        derivedStateOf {
            val end = to
            if (from == null || end == null || progress.value >= 1f) null else lerp(from, end, progress.value)
        }
    }
    val duration = Motion.tw<Float>(320)
    LaunchedEffect(to != null) {
        if (to != null && from != null) progress.animateTo(1f, duration)
    }
    Box(modifier.onGloballyPositioned { coordinates ->
        val rect = coordinates.boundsInRoot()
        if (!rect.isEmpty) {
            to = rect
            draft.panelBounds = PanelBounds(docked, rect)
        }
    }, propagateMinConstraints = true) {
        Surface(Modifier.graphicsLayer {
            val end = to
            val rect = moving
            if (rect != null && end != null) {
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = rect.left - end.left
                translationY = rect.top - end.top
                scaleX = rect.width / end.width
                scaleY = rect.height / end.height
            } else if (from != null && end == null) alpha = 0f
        }.drawWithCache {
            if (preview.bounds.isEmpty) return@drawWithCache onDrawWithContent { drawContent() }
            val row = preview.bounds.translate(-(to?.topLeft ?: Offset.Zero))
            val window = Path().apply { addRoundRect(RoundRect(row, CornerRadius(12.dp.toPx()))) }
            val paint = Paint()
            onDrawWithContent {
                when {
                    isolate <= 0f -> drawContent()
                    isolate >= 1f -> clipPath(window) { this@onDrawWithContent.drawContent() }
                    else -> drawContext.canvas.withSaveLayer(ComposeRect(Offset.Zero, size), paint) {
                        drawContent()
                        clipPath(window, ClipOp.Difference) {
                            drawRect(Color.Black, alpha = isolate, blendMode = BlendMode.DstOut)
                        }
                    }
                }
            }
        }, shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceColorAtElevation(6.dp).copy(alpha = 1f - .4f * isolate),
            contentColor = MaterialTheme.colorScheme.onSurface, tonalElevation = 6.dp, shadowElevation = 10.dp * (1f - isolate)) {
            Box(Modifier.graphicsLayer {
                val end = to
                val rect = moving
                if (rect != null && end != null) {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = end.width / rect.width
                    scaleY = end.height / rect.height
                }
                alpha = ((progress.value - .58f) / .42f).coerceIn(0f, 1f)
            }.drawBehind { drawRect(highlight) }, propagateMinConstraints = true) {
                CompositionLocalProvider(LocalSliderPreview provides preview, content = content)
                if (preview.active != null) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures {} })
            }
        }
    }
}

@Composable
private fun FloatingSurfaceTools(draft: SurfaceDraft, onSave: () -> Unit, onLeave: () -> Unit, scope: String? = null) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val screenWidth = with(density) { maxWidth.toPx() }
        val screenHeight = with(density) { maxHeight.toPx() }
        val margin = with(density) { 8.dp.toPx() }
        val bounds = remember { Rect() }
        val multi = draft.multiple != null
        val expanded = draft.toolsExpanded || draft.finding
        val expandedWidth = minOf(420.dp, maxWidth - 16.dp,
            if (multi || draft.finding) (maxWidth * .54f).coerceAtLeast(320.dp) else maxWidth)
        val count = if (multi) draft.selectedItems.logicalControls().size else 0
        val compactTitle = if (multi) stringResource(R.string.fm_selected_count, count) else stringResource(R.string.input_tools)
        val title = when {
            draft.finding -> stringResource(R.string.editor_invisible, draft.transparent.size)
            !multi && expanded -> stringResource(R.string.input_hide_tools)
            else -> compactTitle
        }
        val measurer = rememberTextMeasurer()
        val style = MaterialTheme.typography.titleSmall
        val titleWidth = remember(compactTitle, measurer, style, density) {
            with(density) { measurer.measure(compactTitle, style, maxLines = 1).size.width.toDp() }
        }
        val actions = when {
            multi -> 44.dp * 3
            draft.transparent.isNotEmpty() -> 44.dp * 3 + 48.dp
            else -> 44.dp * 2 + 48.dp
        }
        val compactWidth = minOf(expandedWidth, titleWidth + 44.dp + actions)
        val press = remember { MutableInteractionSource() }
        val toggle = { if (draft.finding) draft.finding = false else draft.toolsExpanded = !draft.toolsExpanded }
        val visibility by animateFloatAsState(if (draft.dragging && multi) 0f else 1f, Motion.tw(110), label = "groupDrag")
        val transition = updateTransition(expanded, label = "editorTools")
        val progress by transition.animateFloat(transitionSpec = { Motion.sp(.86f, 480f) }, label = "reveal") {
            if (it) 1f else 0f
        }
        val moving = transition.isRunning || transition.currentState != expanded
        val placement = Modifier.layout { measurable, limits ->
            val gap = margin.roundToInt()
            val panel = measurable.measure(Constraints(maxWidth = limits.maxWidth - gap * 2, maxHeight = limits.maxHeight - gap * 2))
            layout(limits.maxWidth, limits.maxHeight) {
                val left = if (draft.toolsX < 0f) (screenWidth - panel.width) / 2f else draft.toolsX * screenWidth
                val x = left.roundToInt().coerceIn(gap, (limits.maxWidth - gap - panel.width).coerceAtLeast(gap))
                val y = (draft.toolsY * screenHeight).roundToInt().coerceIn(gap, (limits.maxHeight - gap - panel.height).coerceAtLeast(gap))
                bounds.set(x, y, x + panel.width, y + panel.height)
                panel.place(x, y)
            }
        }
        EditorPanel(draft, false, placement.graphicsLayer { alpha = visibility }.testTag("input-tools-panel"), press) {
            Layout(content = {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .pointerInput(screenWidth, screenHeight) {
                        var position = Offset.Zero
                        detectDragGestures(onDragStart = { position = Offset(bounds.left.toFloat(), bounds.top.toFloat()) }) { change, delta ->
                            change.consume()
                            position = Offset((position.x + delta.x).coerceIn(margin, (screenWidth - bounds.width() - margin).coerceAtLeast(margin)),
                                (position.y + delta.y).coerceIn(margin, (screenHeight - bounds.height() - margin).coerceAtLeast(margin)))
                            draft.toolsX = position.x / screenWidth
                            draft.toolsY = position.y / screenHeight
                        }
                    }.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 52.dp).testTag("input-editor-tools").focusGlide(Shape16)
                        .clickable(press, indication = null, onClick = toggle).controllerConfirm(onClick = toggle)
                        .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.DragIndicator, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                        val short = multi && titleWidth + 44.dp + (if (expanded) 220.dp else actions) > expandedWidth
                        Box(Modifier.weight(1f, fill = false).testTag("input-tools-title")) {
                            if (moving && !multi && !draft.finding) {
                                Text(compactTitle, style = style, maxLines = 1, modifier = Modifier.graphicsLayer {
                                    alpha = (1f - progress * 3f).coerceIn(0f, 1f)
                                })
                                Text(stringResource(R.string.input_hide_tools), style = style, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.graphicsLayer {
                                        alpha = ((progress - .32f) * 2.5f).coerceIn(0f, 1f)
                                    })
                            } else Text(if (short) count.toString() else title, style = style, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { if (short) contentDescription = title })
                        }
                        if (!multi && !draft.finding && expanded && scope != null) ScopePill(editingLabel(scope, draft.shownAspect))
                    }
                    EditorToolActions(draft)
                    if (!multi && (!expanded || moving)) {
                        Box(Modifier.clipToBounds().layout { measurable, limits ->
                            val add = measurable.measure(limits)
                            val shown = 1f - progress.coerceIn(0f, 1f)
                            val width = (add.width * shown).roundToInt()
                            layout(width, add.height) {
                                add.placeWithLayer((width - add.width) / 2, 0) {
                                    alpha = shown
                                    scaleX = shown
                                    scaleY = shown
                                }
                            }
                        }) { AddControlButton(draft) }
                    }
                }
                if (expanded || moving) {
                    AnimatedContent(if (multi) 2 else if (draft.finding) 1 else 0, transitionSpec = {
                        (fadeIn(Motion.tw(165, 65)) + slideInHorizontally(Motion.tw(230)) { it / 12 }) togetherWith fadeOut(Motion.tw(100))
                    }, label = "editorToolPage") { mode ->
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
                            HorizontalDivider()
                            CompositionLocalProvider(LocalCompactSettings provides true, LocalInputEditor provides true) {
                                when (mode) {
                                    2 -> BatchControls(draft)
                                    1 -> InvisibleControls(draft)
                                    else -> {
                                        SurfaceToolbar(draft, onSave, onLeave)
                                        HorizontalDivider()
                                        SurfaceSelection(draft)
                                    }
                                }
                            }
                        }
                    }
                }
            }) { children, limits ->
                val full = expandedWidth.roundToPx().coerceAtMost(limits.maxWidth)
                val start = compactWidth.roundToPx().coerceAtMost(full)
                val t = progress.coerceIn(0f, 1f)
                val width = start + ((full - start) * (1f - (1f - t) * (1f - t))).roundToInt()
                val header = children.first().measure(Constraints.fixedWidth(width).copy(maxHeight = limits.maxHeight))
                val body = children.getOrNull(1)?.measure(Constraints.fixedWidth(full).copy(maxHeight = limits.maxHeight - header.height))
                layout(width, header.height + ((body?.height ?: 0) * t).roundToInt()) {
                    body?.placeWithLayer((width - full) / 2, header.height) {
                        alpha = ((t - .32f) / .68f).coerceIn(0f, 1f)
                        scaleX = width.toFloat() / full.coerceAtLeast(1)
                        scaleY = scaleX
                        transformOrigin = TransformOrigin(.5f, 0f)
                    }
                    header.place(0, 0)
                }
            }
        }
    }
}

@Composable
private fun AddControlButton(draft: SurfaceDraft, size: Dp = 48.dp) {
    HeaderIconButton(stringResource(R.string.input_add_element), Icons.Default.Add, "editor-add",
        Modifier.size(size).testTag("input-editor-add"), enabled = draft.canAdd) { draft.adding = true }
}

@Composable
private fun ElementShortcuts(draft: SurfaceDraft, element: InputSurfaceElement, onKeys: () -> Unit, size: Dp = 48.dp) {
    val context = LocalContext.current
    AddControlButton(draft, size)
    HeaderIconButton(stringResource(R.string.flow_duplicate), Icons.Default.ContentCopy, "editor-duplicate",
        Modifier.size(size).testTag("input-editor-duplicate"), enabled = draft.canDuplicate(element)) { draft.duplicate(context, element.id) }
    HeaderIconButton(stringResource(R.string.input_keys), Icons.Default.Keyboard, "editor-keys",
        Modifier.size(size).testTag("input-editor-keys"), onClick = onKeys)
}

private val wasd = InputAction.Directions(up = 17, right = 32, down = 31, left = 30)
private val arrows = InputAction.Directions(up = 103, right = 106, down = 108, left = 105)

@Composable
private fun QuickBinding(label: String, active: Boolean, tag: String, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val bg by animateColorAsState(if (active) palette.signal else MaterialTheme.colorScheme.surfaceVariant,
        Motion.tw(180), label = "quickBinding")
    val ink by animateColorAsState(if (active) palette.onSignal else palette.onBackground, Motion.tw(180), label = "quickBindingText")
    Box(Modifier.widthIn(min = 46.dp).heightIn(min = 36.dp).background(bg, RoundedCornerShape(10.dp))
        .testTag(tag).semantics { selected = active }.focusRow(onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
private fun QuickBindings(element: InputSurfaceElement, clicking: Boolean, draft: InputActionDraft, kit: PadKit?) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!clicking && element.control.dimensions == 2) {
            QuickBinding(gestureActionTitle("wasd"), draft.action == wasd, "input-editor-wasd") { draft.select(wasd) }
            QuickBinding(stringResource(R.string.gesture_arrows), draft.action == arrows, "input-editor-arrows") { draft.select(arrows) }
            QuickBinding(stringResource(R.string.input_pointer), draft.action is InputAction.Pointer, "input-editor-pointer") {
                draft.switch("pointer") { InputAction.Pointer() }
            }
        } else {
            val buttons = if (element.kind == InputElementKind.TRIGGER) listOf(InputControl.LT, InputControl.RT)
                else listOf(InputControl.A, InputControl.B, InputControl.X, InputControl.Y)
            val native = draft.action as? InputAction.Native
            for (button in buttons) {
                val action = InputAction.Native(button)
                if (!action.validAs(element.control, element, clicking)) continue
                val active = native != null && (native.target ?: element.control) == button
                QuickBinding(kit?.name(button) ?: button.label, active, "input-editor-bind-${button.id}") {
                    draft.select(if (button == element.control && !clicking && element.id.startsWith("legacy:")) InputAction.Native() else action)
                }
            }
        }
    }
}

@Composable
private fun CompactPanel(draft: SurfaceDraft, element: InputSurfaceElement, title: String, current: InputAction,
    clicking: Boolean, kit: PadKit?, onKeys: () -> Unit, onSave: () -> Unit) {
    Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        HeaderIconButton(stringResource(R.string.input_properties), Icons.Default.UnfoldMore, "editor-expand",
            Modifier.size(48.dp).testTag("input-editor-expand")) { draft.compactPanel = false }
        Column(Modifier.weight(1f)) {
            Text(if (clicking) stringResource(R.string.input_click_name, title) else title,
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val binding = when (current) {
                wasd -> gestureActionTitle("wasd")
                arrows -> stringResource(R.string.gesture_arrows)
                else -> actionLabel(current, kit)
            }
            Text(binding, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ElementShortcuts(draft, element, onKeys)
        HeaderIconButton(stringResource(R.string.input_editor_undo), Icons.AutoMirrored.Filled.Undo, "editor-undo",
            Modifier.size(48.dp), enabled = draft.history.isNotEmpty()) { draft.undo() }
        HeaderIconButton(stringResource(R.string.input_editor_done), Icons.Default.Check, "editor-done",
            Modifier.size(48.dp).testTag("input-editor-done"), onClick = onSave)
    }
}

@Composable
private fun DockedElementPanel(draft: SurfaceDraft, element: InputSurfaceElement, onSave: () -> Unit, scope: String? = null) {
    val context = LocalContext.current
    val kit = remember(draft.layout) { PadKit.forOverlay(context, draft.layout) }
    var page by remember(element.id) { mutableStateOf(ElementPage.ACTION) }
    val clicking = page == ElementPage.CLICK
    val current = if (clicking) draft.clickAction(element) else draft.action(element)
    val actionDraft = remember(element.id, clicking) { InputActionDraft(current) }
    val control = if (clicking) InputControl.A else element.control
    LaunchedEffect(actionDraft, actionDraft.action) {
        if (actionDraft.action.validAs(control, element.takeUnless { clicking }, clicking)) {
            draft.assign(element.id, actionDraft.action, clicking, context, kit)
        }
    }
    LaunchedEffect(actionDraft, current) { if (actionDraft.action != current) actionDraft.select(current) }
    var keys by remember(element.id, clicking) { mutableStateOf(false) }
    if (keys) ActionKeyPicker(actionDraft) { keys = false }
    val frame = draft.shown.firstOrNull { it.id == element.id }?.let { draft.shown.groupOf(it).frame() } ?: element
    val title = when {
        element.dpadPiece -> stringResource(R.string.input_element_dpad)
        element.isButton && element.name.isBlank() -> element.withBindingLabel(context, draft.action(element), kit).name
        element.name != element.control.label -> element.name
        element.control == InputControl.LS -> stringResource(R.string.touch_left_stick)
        element.control == InputControl.RS -> stringResource(R.string.touch_right_stick)
        else -> element.name
    }
    val visible = remember(element.id) { MutableTransitionState(!draft.dragging && draft.panelBounds?.docked == false) }
    visible.targetState = !draft.dragging
    AnimatedVisibility(visibleState = visible,
        enter = fadeIn(Motion.tw(170)) + scaleIn(Motion.sp(.82f), initialScale = .96f),
        exit = fadeOut(Motion.tw(90)), label = "editorPanel") {
        AnimatedContent(draft.compactPanel, transitionSpec = {
            (fadeIn(Motion.tw(190, 40)) + scaleIn(Motion.sp(.8f), initialScale = .94f)) togetherWith
                (fadeOut(Motion.tw(120)) + scaleOut(Motion.tw(140), targetScale = .96f))
        }, label = "editorCollapse") { compact ->
            BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
                val tall = draft.shownAspect < 1f
                val below = frame.y + frame.height / 2 < .5f
                val onRight = frame.x + frame.width / 2 < .5f
                val edge = if (below) Alignment.BottomCenter else Alignment.TopCenter
                val roomY = maxHeight * maxOf(frame.y, 1f - frame.y - frame.height)
                val roomX = maxWidth * maxOf(frame.x, 1f - frame.x - frame.width)
                val placement = when {
                    compact -> Modifier.align(edge).widthIn(max = 440.dp).fillMaxWidth()
                    tall -> Modifier.align(edge).fillMaxWidth().height(minOf(maxHeight * .46f, roomY.coerceAtLeast(260.dp)))
                    else -> Modifier.align(if (onRight) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft)
                        .width(minOf(380.dp, maxWidth * .48f, roomX.coerceAtLeast(288.dp))).fillMaxHeight()
                }
                EditorPanel(draft, true, placement.padding(6.dp).testTag("input-editor-panel")) {
                    if (compact) CompactPanel(draft, element, title, current, clicking, kit, { keys = true }, onSave)
                    else CompositionLocalProvider(LocalCompactSettings provides true, LocalInputEditor provides true, LocalNarrowPane provides false) {
                        ElementPanelContents(draft, element, title, scope, actionDraft, kit, page, { page = it }, { keys = true }, onSave)
                    }
                }
            }
        }
    }
}

@Composable
private fun ElementPanelContents(draft: SurfaceDraft, element: InputSurfaceElement, title: String, scope: String?,
    action: InputActionDraft, kit: PadKit?, page: ElementPage, onPage: (ElementPage) -> Unit, onKeys: () -> Unit, onSave: () -> Unit) {
    val context = LocalContext.current
    val inputMode = LocalInputModeManager.current
    val focusManager = LocalFocusManager.current
    var rename by remember(element.id) { mutableStateOf(false) }
    val namePage = if (element.isButton) ElementPage.TEXT else ElementPage.APPEARANCE
    val pages = buildList {
        add(ElementPage.ACTION)
        if (element.hasClick) add(ElementPage.CLICK)
        add(ElementPage.APPEARANCE)
        if (element.isButton) add(ElementPage.TEXT)
        add(ElementPage.MORE)
    }
    val labels = pages.map { stringResource(when (it) {
        ElementPage.ACTION -> R.string.input_action
        ElementPage.CLICK -> R.string.gesture_tap
        ElementPage.APPEARANCE -> R.string.apps_appearance
        ElementPage.TEXT -> R.string.input_button_text
        ElementPage.MORE -> R.string.drawer_page_more
    }) }
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            HeaderIconButton(stringResource(R.string.input_hide_tools), Icons.Default.UnfoldLess, "editor-collapse",
                Modifier.size(42.dp).testTag("input-editor-collapse")) { draft.compactPanel = true }
            Column(Modifier.weight(1f)) {
                val name = stringResource(R.string.input_name)
                if (page == namePage) {
                    val colors = MaterialTheme.colorScheme
                    val requester = remember { FocusRequester() }
                    val keyboard = LocalSoftwareKeyboardController.current
                    var value by remember(element.id) { mutableStateOf(TextFieldValue(element.name)) }
                    LaunchedEffect(rename) {
                        if (rename) {
                            focusSoon { requester }
                            value = TextFieldValue(element.name, TextRange(0, element.name.length))
                            keyboard?.show()
                            rename = false
                        }
                    }
                    BasicTextField(value.copy(text = element.name), {
                        value = it
                        if (it.text != element.name) draft.update(element.renamed(it.text))
                    }, modifier = Modifier.fillMaxWidth().focusRequester(requester).semantics { contentDescription = name },
                        singleLine = true, textStyle = MaterialTheme.typography.titleMedium.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary), decorationBox = { field ->
                            Row(Modifier.background(colors.surfaceVariant, Shape12).heightIn(min = 38.dp).padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.weight(1f)) {
                                    if (element.name.isEmpty()) Text(name, color = colors.onSurfaceVariant, maxLines = 1)
                                    field()
                                }
                                Icon(Icons.Default.Edit, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                            }
                        })
                } else {
                    val edit = { rename = true; onPage(namePage) }
                    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("input-editor-name")
                        .pointerInput(element.id) { detectTapGestures(onDoubleTap = { edit() }) }
                        .semantics(mergeDescendants = true) { onClick(name) { edit(); true } }, contentAlignment = Alignment.CenterStart) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                scope?.let { ScopePill(editingLabel(it, draft.shownAspect)) }
            }
            HeaderIconButton(stringResource(R.string.input_editor_undo), Icons.AutoMirrored.Filled.Undo, "editor-undo",
                Modifier.size(44.dp).testTag("input-editor-undo"), enabled = draft.history.isNotEmpty()) { draft.undo() }
            PrimaryButton(stringResource(R.string.input_editor_done), compact = true, modifier = Modifier.testTag("input-editor-done")) {
                focusManager.clearFocus()
                onSave()
            }
        }
        InputTabs(labels, pages.indexOf(page), pages.map { "input-editor-${it.name.lowercase()}" }) { onPage(pages[it]) }
        key(element.id) {
            AnimatedContent(page, modifier = Modifier.weight(1f).fillMaxWidth(), transitionSpec = {
                val sign = if (targetState.ordinal > initialState.ordinal) 1 else -1
                (slideInHorizontally(Motion.tw(240)) { sign * it / 7 } + fadeIn(Motion.tw(180, 40))) togetherWith
                    (slideOutHorizontally(Motion.tw(160)) { -sign * it / 7 } + fadeOut(Motion.tw(130)))
            }, label = "editorPage") { shown ->
                val dense = shown == ElementPage.TEXT || shown == ElementPage.APPEARANCE
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = if (dense) 0.dp else 4.dp),
                    verticalArrangement = Arrangement.spacedBy(if (dense) 0.dp else 3.dp)) {
                    if (shown == ElementPage.ACTION || shown == ElementPage.CLICK) {
                        val click = shown == ElementPage.CLICK
                        val original = remember { action }
                        val fields = if (shown == page) action else original
                        QuickBindings(element, click, fields, kit)
                        InputActionFields(rememberMenuHost(), if (click) InputControl.A else element.control, fields,
                            element.takeUnless { click }, click = click, kit = kit)
                    } else {
                        if (shown == ElementPage.APPEARANCE) AppearanceTools(draft, element)
                        InputElementProperties(element, draft.action(element), shown) {
                            draft.update(it)
                        }
                    }
                    if (shown == ElementPage.ACTION || shown == ElementPage.APPEARANCE) {
                        PreviewSliderRow(stringResource(R.string.flow_size_control), draft.scale, draft.scaleRange, step = 5,
                            format = { "$it%" }, modifier = Modifier.testTag("input-editor-scale")
                                .focusProperties { canFocus = inputMode.inputMode == InputMode.Keyboard }) { draft.scaleSelected(context, it) }
                    }
                }
            }
        }
        HorizontalDivider()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val close = stringResource(R.string.common_close)
            val label = rememberTextMeasurer().measure(close, MaterialTheme.typography.labelLarge, maxLines = 1)
            val needed = with(LocalDensity.current) { label.size.width.toDp() } + 24.dp
            val size = ((maxWidth - 44.dp - maxOf(58.dp, needed)) / 4).coerceIn(40.dp, 48.dp)
            val showLabel = maxWidth - size * 4 - 44.dp >= maxOf(58.dp, needed)
            val button = Modifier.testTag("input-editor-close")
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically) {
                ElementShortcuts(draft, element, onKeys, size)
                HeaderIconButton(stringResource(R.string.input_remove_element), Icons.Default.DeleteOutline, "editor-delete",
                    Modifier.size(size)) { draft.remove(element.id) }
                TestLayoutButton(draft)
                if (showLabel)
                    PadTextButton(onClick = { draft.selected = null }, modifier = button) { Text(close) }
                else HeaderIconButton(close, Icons.Default.Close, "editor-close", button.size(size)) { draft.selected = null }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SurfaceToolbar(draft: SurfaceDraft, onSave: () -> Unit, onLeave: () -> Unit) {
    val context = LocalContext.current
    val host = rememberMenuHost()
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SecondaryButton(stringResource(R.string.common_cancel), compact = true, onClick = onLeave)
        SecondaryButton(stringResource(R.string.input_editor_add), enabled = draft.canAdd, compact = true) { draft.adding = true }
        SecondaryButton(stringResource(R.string.input_editor_undo), enabled = draft.history.isNotEmpty(), compact = true) { draft.undo() }
        ResetControlsButton(draft)
        PrimaryButton(stringResource(R.string.input_editor_done), compact = true, onClick = onSave)
    }
    if (draft.elements.isNotEmpty()) PreviewSliderRow(stringResource(if (draft.element != null) R.string.flow_size_control else R.string.flow_size_layout), draft.scale, draft.scaleRange, step = 5,
        format = { "$it%" }, modifier = Modifier.testTag("input-editor-scale")) { if (draft.element != null) draft.scaleSelected(context, it) else draft.scaleAll(context, it) }
    // One choice for both kinds of snapping: lining up with other controls, and lining up with other controls or a grid.
    val snapping = when { draft.grid == 50 -> "fine"; draft.grid == 25 -> "coarse"; draft.snap -> "controls"; else -> "off" }
    ChoiceRow(host, "editor-snap", stringResource(R.string.ctrl_editor_snap), null, listOf("off" to stringResource(R.string.widgets_off),
        "controls" to stringResource(R.string.flow_snap_controls), "fine" to stringResource(R.string.flow_grid_fine),
        "coarse" to stringResource(R.string.flow_grid_coarse)), snapping) { pick ->
        draft.snap = pick != "off"; ControllerPrefs.setSnap(context, draft.snap)
        draft.grid = when (pick) { "fine" -> 50; "coarse" -> 25; else -> 0 }; ControllerPrefs.setEditorGrid(context, draft.grid)
    }
    SafeAreaFields(draft)
    for (button in QUICK_BUTTONS.filter { b -> draft.elements.any { it.quickButton == b } }) {
        ToggleRow(host, "editor-quick-${button.name.lowercase()}", stringResource(quickButtonLabel(button)), null, button !in draft.hidden) { shown ->
            draft.checkpoint(); draft.hidden = if (shown) draft.hidden - button else draft.hidden + button
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SurfaceSelection(draft: SurfaceDraft) {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 4.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        draft.element?.let { e ->
            Text(e.name, style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PrimaryButton(stringResource(R.string.input_properties), compact = true) { draft.clickProperties = false; draft.properties = true }
                if (e.hasClick) SecondaryButton(stringResource(R.string.input_click_properties), compact = true) { draft.clickProperties = true; draft.properties = true }
                SecondaryButton(stringResource(R.string.flow_duplicate), enabled = draft.canDuplicate(e), compact = true) { draft.duplicate(context, e.id) }
                SecondaryButton(stringResource(R.string.input_remove_element), compact = true) { draft.remove(e.id) }
            }
        } ?: Text(stringResource(R.string.flow_editor_hint) + " " + stringResource(if (draft.shownAspect > 0f && draft.shownAspect < 1f) R.string.flow_landscape_separate else R.string.flow_portrait_separate),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun InputElementKind.label() = when (this) {
    InputElementKind.BUTTON -> R.string.input_element_button
    InputElementKind.STICK -> R.string.input_element_stick
    InputElementKind.TRACKPAD -> R.string.input_element_trackpad
    InputElementKind.DPAD -> R.string.input_element_dpad
    InputElementKind.TRIGGER -> R.string.input_element_trigger
}

private class SurfaceEditorPresentation(private val host: ComponentActivity, display: Display, private val transparent: Boolean, private val content: @Composable () -> Unit) : Presentation(host, display) {
    private var view: ComposeView? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setCancelable(false)
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        window?.prepareInputEditor(extendCutout = false)
        window?.decorView?.let {
            it.setViewTreeLifecycleOwner(host); it.setViewTreeViewModelStoreOwner(host)
            it.setViewTreeSavedStateRegistryOwner(host); it.setViewTreeOnBackPressedDispatcherOwner(host)
        }
        window?.decorView?.defaultFocusHighlightEnabled = false
        window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        view = ComposeView(context).also {
            it.defaultFocusHighlightEnabled = false
            it.setContent { DroidDeckTheme {
            Surface(Modifier.fillMaxSize(), color = if (transparent) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.surface) { content() }
        } }; setContentView(it) }
    }
    override fun dismiss() { view?.disposeComposition(); view = null; super.dismiss() }
}

@Suppress("DEPRECATION")
internal fun Window.prepareInputEditor(fullscreen: Boolean = true, extendCutout: Boolean = fullscreen) {
    addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    if (fullscreen) addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
    else clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
    setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    extendIntoCutout(extendCutout)
    decorView.systemUiVisibility = if (fullscreen)
        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    else View.SYSTEM_UI_FLAG_LAYOUT_STABLE
}

internal fun Window.extendIntoCutout(fullscreen: Boolean = true) {
    if (Build.VERSION.SDK_INT < 28) return
    attributes = attributes.apply {
        layoutInDisplayCutoutMode = when {
            !fullscreen -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            Build.VERSION.SDK_INT >= 30 -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
}

/**
 * Places this node over [frame], given in screen pixels. The session leaves room for system bars that the editor's
 * full-screen window hides, so its controls are laid out in a smaller frame than the editor's own.
 */
private fun Modifier.onScreenFrame(frame: android.graphics.Rect): Modifier = composed {
    val view = LocalView.current
    var origin by remember { mutableStateOf<IntOffset?>(null) }
    onGloballyPositioned { coordinates ->
        val screen = IntArray(2).also(view::getLocationOnScreen)
        val window = IntArray(2).also(view::getLocationInWindow)
        val at = coordinates.positionInWindow()
        origin = IntOffset(screen[0] - window[0] + at.x.roundToInt(), screen[1] - window[1] + at.y.roundToInt())
    }.layout { measurable, constraints ->
        val o = origin
        val width = if (o == null) constraints.maxWidth else frame.width().coerceIn(0, constraints.maxWidth)
        val height = if (o == null) constraints.maxHeight else frame.height().coerceIn(0, constraints.maxHeight)
        val placeable = measurable.measure(Constraints.fixed(width, height))
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(if (o == null) 0 else frame.left - o.x, if (o == null) 0 else frame.top - o.y)
        }
    }
}
