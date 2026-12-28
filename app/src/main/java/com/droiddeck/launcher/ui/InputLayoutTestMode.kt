package com.droiddeck.launcher.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*
import kotlin.math.roundToInt

internal class LayoutTestOutput(private val context: Context, profile: InputProfile, private val kit: PadKit?) :
    InputOutput, LocalSurfaceOutput {
    override val router = InputRouter(this).apply { setProfile(profile) }
    private val pressed = mutableStateMapOf<Any, String>()
    private val keys = mutableStateListOf<Int>()
    private val downLabel = context.getString(R.string.editor_pressed)
    private val upLabel = context.getString(R.string.editor_released)
    private val padLabel = context.getString(R.string.input_element_dpad)
    private var recent by mutableStateOf("")
    private val handler = Handler(Looper.getMainLooper())
    private val clearMessage = Runnable { recent = "" }
    private val motion = object : Runnable {
        override fun run() { if (router.tick(.016f)) handler.postDelayed(this, 16) }
    }
    val lines get() = buildList {
        if (keys.isNotEmpty()) add(keys.joinToString(" + ") { pcKeyLabel(context, it) } + "  $downLabel")
        addAll(pressed.values)
        if (recent.isNotEmpty()) add(recent)
    }

    private fun show(value: String) {
        recent = value
        handler.removeCallbacks(clearMessage)
        handler.postDelayed(clearMessage, 520)
    }

    override fun key(code: Int, down: Boolean) {
        if (down) { keys.add(code); recent = "" }
        else if (keys.remove(code)) show(pcKeyLabel(context, code) + "  $upLabel")
    }
    override fun button(code: Int, down: Boolean) {
        val name = actionLabel(context, InputAction.MouseButton(code), kit)
        if (down) pressed[code] = "$name  $downLabel" else if (pressed.remove(code) != null) show("$name  $upLabel")
    }
    override fun native(owner: Any, target: InputControl?, x: Float, y: Float, touching: Boolean, dpad: Boolean) {
        if (target == null || x == 0f && y == 0f && !touching) {
            val last = pressed.remove(owner)
            if (target != null && last != null && (target.dimensions == 1 || dpad))
                show(last.substringBefore("  ") + "  $upLabel")
            return
        }
        val name = when (target) {
            InputControl.LS -> context.getString(R.string.touch_left_stick)
            InputControl.RS -> context.getString(R.string.touch_right_stick)
            InputControl.LEFT_PAD -> context.getString(R.string.deck_left_trackpad)
            InputControl.RIGHT_PAD -> context.getString(R.string.deck_right_trackpad)
            InputControl.UP -> "$padLabel ↑"
            InputControl.DOWN -> "$padLabel ↓"
            InputControl.LEFT -> "$padLabel ←"
            InputControl.RIGHT -> "$padLabel →"
            else -> kit?.label(target) ?: target.label
        }
        pressed[owner] = when {
            dpad -> "$padLabel " + (if (y < 0) "↑" else if (y > 0) "↓" else "") +
                (if (x < 0) "←" else if (x > 0) "→" else "") + "  $downLabel"
            target.dimensions == 2 -> "$name  " + android.text.BidiFormatter.getInstance().unicodeWrap("X %.2f  Y %.2f".format(x, y))
            target == InputControl.LT || target == InputControl.RT -> "$name  ${(x * 100).roundToInt()}%"
            else -> "$name  $downLabel"
        }
    }
    override fun pointer(dx: Float, dy: Float) = show(context.getString(R.string.input_pointer) + "  %.1f, %.1f".format(dx, dy))
    override fun scroll(steps: Int) = show(context.getString(R.string.input_scroll_vertical) + "  $steps")
    override fun scrollHorizontal(steps: Int) = show(context.getString(R.string.input_scroll_horizontal) + "  $steps")
    override fun command(command: InputCommand) = show(actionLabel(context, InputAction.Command(command), kit))
    override fun requestMotion() { handler.removeCallbacks(motion); handler.post(motion) }
    fun clear() {
        router.releaseAll()
        handler.removeCallbacks(motion)
        handler.removeCallbacks(clearMessage)
        keys.clear()
        pressed.clear()
        recent = ""
    }
}

@Composable
internal fun LayoutTestMode(draft: SurfaceDraft, role: InputRole, frame: Modifier, transparent: Boolean) {
    val context = LocalContext.current
    val kit = remember { PadKit.forOverlay(context, draft.layout) }
    val output = remember {
        LayoutTestOutput(context, InputProfile(InputProfile.GAME, bindings = mapOf(role to draft.preset.controls),
            elements = mapOf(role to draft.actions), clicks = mapOf(role to draft.clicks)), kit)
    }
    val surface = remember {
        InputSurfaceView(context, inputRole = role, haptics = true).apply {
            if (!transparent) setBackgroundColor(android.graphics.Color.rgb(10, 11, 13))
            simulate(output)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun stop() { surface.releaseInputs(); output.clear() }
    DisposableEffect(lifecycle, surface) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    val style = draft.layout.style.copy(hidden = draft.hidden)
    AndroidView(factory = { surface }, modifier = frame.testTag("input-test-surface"), update = {
        it.updateStyle(style, kit)
        it.updateCustomLayout(draft.shown)
        it.isEnabled = draft.testing
        if (!draft.testing) stop()
    })
    var feedback by remember { mutableStateOf(true) }
    BoxWithConstraints(Modifier.fillMaxSize().displayCutoutPadding().padding(8.dp)) {
        val density = LocalDensity.current
        val width = with(density) { (maxWidth - 112.dp).toPx().coerceAtLeast(0f) }
        val height = with(density) { (maxHeight - 44.dp).toPx().coerceAtLeast(0f) }
        var pos by remember { mutableStateOf(Offset(width / 2, 0f)) }
        AnimatedVisibility(feedback && output.lines.isNotEmpty(),
            modifier = Modifier.align(Alignment.Center),
            enter = fadeIn(Motion.tw(90)), exit = fadeOut(Motion.tw(140))) {
            Column(Modifier.widthIn(max = minOf(maxWidth, 380.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = .82f), Shape12)
                .padding(horizontal = 12.dp, vertical = 6.dp).testTag("input-test-events")) {
                output.lines.take(6).forEach { Text(it, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        Row(Modifier.absoluteOffset { IntOffset(pos.x.coerceIn(0f, width).roundToInt(), pos.y.coerceIn(0f, height).roundToInt()) }
            .background(MaterialTheme.colorScheme.surface.copy(alpha = .9f), Shape12)
            .testTag("input-test-handle").pointerInput(width, height) {
                detectDragGestures { change, delta ->
                    change.consume()
                    pos = Offset((pos.x + delta.x).coerceIn(0f, width), (pos.y + delta.y).coerceIn(0f, height))
                }
            }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.DragIndicator, null, Modifier.width(24.dp), tint = MaterialTheme.colorScheme.primary)
            HeaderIconButton(stringResource(R.string.editor_feedback), if (feedback) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                "test-feedback", Modifier.size(44.dp).testTag("input-test-feedback")) { feedback = !feedback }
            HeaderIconButton(stringResource(R.string.editor_stop), Icons.Default.Stop, "test-stop",
                Modifier.size(44.dp).testTag("input-test-stop")) { stop(); draft.testing = false }
        }
    }
}
