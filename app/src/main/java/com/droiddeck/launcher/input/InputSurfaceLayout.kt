package com.droiddeck.launcher.input

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

enum class InputElementKind(val control: InputControl) {
    BUTTON(InputControl.A), STICK(InputControl.LS), TRACKPAD(InputControl.LEFT_PAD),
    DPAD(InputControl.LS), TRIGGER(InputControl.LT);

    companion object {
        fun from(control: InputControl) = when {
            control.isTrackpad -> TRACKPAD
            control.dimensions == 2 -> STICK
            control == InputControl.LT || control == InputControl.RT -> TRIGGER
            else -> BUTTON
        }
    }
}

enum class InputButtonShape { ROUNDED, PILL, CIRCLE, RECTANGLE }

enum class InputStickShape { STICK, DPAD }

enum class InputDpadWays { EIGHT, FOUR }

enum class InputDpadStyle { CROSS, BUTTONS }

enum class InputButtonStyle { AUTO, GLASS, SOLID, OUTLINE }

data class InputImageCrop(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    init { require(zoom in 1f..5f && x in -1f..1f && y in -1f..1f) }

    fun moved(dx: Float, dy: Float, factor: Float, width: Float, height: Float, imageAspect: Float): InputImageCrop {
        val next = (zoom * factor).coerceIn(1f, 5f)
        val roomX = (maxOf(width, height * imageAspect) * next - width) / 2f
        val roomY = (maxOf(height, width / imageAspect) * next - height) / 2f
        fun move(p: Float, delta: Float, room: Float) =
            if (room < .01f) 0f else (p + delta / room).coerceIn(-1f, 1f)
        return InputImageCrop(next, move(x, dx, roomX), move(y, dy, roomY))
    }
}

data class InputDecoration(val backgroundImage: String = "", val strokeColor: Int? = null, val strokeDp: Int? = null,
    val crop: InputImageCrop = InputImageCrop()) {
    companion object {
        val DEFAULT = InputDecoration()
        val WIDTH = 0..8
    }
}

data class TurboSettings(val rate: Int = 10, val count: Int = 0) {
    companion object {
        val DEFAULT = TurboSettings()
        val RATE = 1..30
        val COUNT = 0..60
    }
}

data class InputLabelStyle(val scale: Int = 100, val bold: Boolean = true, val italic: Boolean = false, val color: Int? = null) {
    companion object {
        val DEFAULT = InputLabelStyle()
        val SCALE = 50..200
    }
}

data class InputSurfaceElement(
    val control: InputControl, val x: Float, val y: Float, val width: Float, val height: Float,
    val id: String = "legacy:${control.id}",
    val kind: InputElementKind = InputElementKind.from(control),
    val name: String = control.label,
    val floating: Boolean = true,
    val hideWhenIdle: Boolean = false,
    val mouseGestures: Boolean = false,
    val toggle: Boolean = false,
    val icon: Int = 0,
    val image: String = "",
    val opacity: Float = 1f,
    val buttonShape: InputButtonShape = InputButtonShape.ROUNDED,
    val buttonStyle: InputButtonStyle = InputButtonStyle.AUTO,
    val showLabel: Boolean = true,
    val alwaysShown: Boolean = false,
    val adaptiveCapture: Boolean? = null,
    val turbo: Boolean = false,
    val stickShape: InputStickShape = InputStickShape.STICK,
    val dpadWays: InputDpadWays = InputDpadWays.EIGHT,
    val dpadStyle: InputDpadStyle = InputDpadStyle.CROSS,
    val hapticAmplitude: Int? = null,
    val hapticDurationMs: Int? = null,
    val labelStyle: InputLabelStyle = InputLabelStyle.DEFAULT,
    val backgroundColor: Int? = null,
    val followBinding: Boolean = false,
    val lockedAspect: Float? = null,
    val decoration: InputDecoration = InputDecoration.DEFAULT,
    val turboSettings: TurboSettings = TurboSettings.DEFAULT,
    val imageCrop: InputImageCrop? = null,
) {
    // Old layouts encoded Adaptive sticks as Floating + Hide when idle.
    val adaptiveStick get() = kind == InputElementKind.STICK && floating && (adaptiveCapture ?: hideWhenIdle)
    val hideStickAtRest get() = hideWhenIdle && (adaptiveCapture != null || !adaptiveStick)

    val hasClick get() = kind == InputElementKind.STICK || kind == InputElementKind.TRACKPAD
    val isButton get() = kind == InputElementKind.BUTTON || kind == InputElementKind.TRIGGER
    val usesDefaultArt get() = buttonStyle == InputButtonStyle.AUTO && labelStyle == InputLabelStyle.DEFAULT &&
        backgroundColor == null

    fun bounded() = copy(x = x.coerceIn(0f, 0.97f), y = y.coerceIn(0f, 0.97f),
        width = width.coerceIn(0.03f, (1f - x.coerceIn(0f, 0.97f)).coerceAtLeast(0.03f)), height = height.coerceIn(0.03f, (1f - y.coerceIn(0f, 0.97f)).coerceAtLeast(0.03f)))
}

internal val QUICK_BUTTONS = listOf(InputCommand.STEAM, InputCommand.QUICK_ACCESS, InputCommand.KEYBOARD)

internal fun InputSurfaceElement.placedNear(occupied: List<InputSurfaceElement>, source: InputSurfaceElement? = null): InputSurfaceElement {
    fun overlap(left: Float, top: Float, other: InputSurfaceElement): Float {
        val w = min(left + width, other.x + other.width) - max(left, other.x)
        val h = min(top + height, other.y + other.height) - max(top, other.y)
        return max(0f, w) * max(0f, h)
    }
    if (occupied.none { overlap(x, y, it) > 0f }) return this
    val gap = .01f
    val xs = (listOf(x) + occupied.flatMap { listOf(it.x + it.width + gap, it.x - width - gap) })
        .map { it.coerceIn(0f, 1f - width) }.distinct()
    val ys = (listOf(y) + occupied.flatMap { listOf(it.y + it.height + gap, it.y - height - gap) })
        .map { it.coerceIn(0f, 1f - height) }.distinct()
    var best = this
    var bestSource = Float.POSITIVE_INFINITY
    var bestOverlap = Float.POSITIVE_INFINITY
    var bestDistance = Float.POSITIVE_INFINITY
    for (left in xs) for (top in ys) {
        val dx = (left - x) / width
        val dy = (top - y) / height
        val distance = dx * dx + dy * dy
        if (bestOverlap == 0f && distance >= bestDistance) continue
        val covered = source?.let { overlap(left, top, it) } ?: 0f
        if (covered > bestSource) continue
        val total = occupied.fold(0f) { sum, e -> sum + overlap(left, top, e) }
        if (covered == bestSource && (total > bestOverlap || total == bestOverlap && distance >= bestDistance)) continue
        best = copy(x = left, y = top).bounded()
        bestSource = covered
        bestOverlap = total
        bestDistance = distance
    }
    return best
}

val InputSurfaceElement.quickButton: InputCommand? get() = when {
    id == "legacy:${InputControl.GUIDE.id}" -> InputCommand.STEAM
    id == "legacy:${InputControl.QAM.id}" -> InputCommand.QUICK_ACCESS
    id == "builtin:keyboard" -> InputCommand.KEYBOARD
    else -> null
}

internal fun List<InputSurfaceElement>.scaled(factor: Float): List<InputSurfaceElement> = map { e ->
    fun anchor(centre: Float) = when { centre < 1f / 3f -> 0f; centre > 2f / 3f -> 1f; else -> .5f }
    val w = (e.width * factor).coerceIn(.03f, 1f)
    val h = (e.height * factor).coerceIn(.03f, 1f)
    val cx = e.x + e.width / 2
    val cy = e.y + e.height / 2
    val ax = anchor(cx)
    val ay = anchor(cy)
    e.copy(x = (ax + (cx - ax) * factor - w / 2).coerceIn(0f, 1f - w), y = (ay + (cy - ay) * factor - h / 2).coerceIn(0f, 1f - h),
        width = w, height = h).bounded()
}


internal val DPAD = setOf(InputControl.UP, InputControl.RIGHT, InputControl.DOWN, InputControl.LEFT)
internal val InputSurfaceElement.dpadPiece get() = id == "legacy:${control.id}" && control in DPAD

internal fun List<InputSurfaceElement>.groupOf(e: InputSurfaceElement) = if (e.dpadPiece) filter { it.dpadPiece } else listOf(e)

internal fun List<InputSurfaceElement>.frame(): InputSurfaceElement {
    val left = minOf { it.x }; val top = minOf { it.y }
    return first().copy(x = left, y = top, width = maxOf { it.x + it.width } - left, height = maxOf { it.y + it.height } - top)
}

internal fun List<InputSurfaceElement>.resizedAroundCentre(factor: Float): List<InputSurfaceElement> {
    if (isEmpty()) return this
    val f = frame()
    val k = factor.coerceIn(.03f / minOf { min(it.width, it.height) }, 1f / max(f.width, f.height))
    val w = f.width * k; val h = f.height * k
    val left = (f.x + f.width / 2 - w / 2).coerceIn(0f, 1f - w)
    val top = (f.y + f.height / 2 - h / 2).coerceIn(0f, 1f - h)
    return map { it.copy(x = left + (it.x - f.x) * k, y = top + (it.y - f.y) * k, width = it.width * k, height = it.height * k).bounded() }
}

internal fun List<InputSurfaceElement>.withPositionsOf(defaults: List<InputSurfaceElement>): List<InputSurfaceElement> {
    val byId = defaults.associateBy { it.id }
    return map { e -> byId[e.id]?.let { d -> e.copy(x = d.x, y = d.y, width = d.width, height = d.height).bounded() } ?: e }
}

object InputSurfaceLayout {
    private fun prefs(context: Context) = context.getSharedPreferences("input-surfaces", Context.MODE_PRIVATE)

    fun resetAll(context: Context) { prefs(context).edit().clear().apply() }

    fun defaults() = listOf(
        InputSurfaceElement(InputControl.LEFT_PAD, 0.02f, 0.02f, 0.46f, 0.65f),
        InputSurfaceElement(InputControl.RIGHT_PAD, 0.52f, 0.02f, 0.46f, 0.65f),
        InputSurfaceElement(InputControl.A, 0.02f, 0.72f, 0.20f, 0.25f),
        InputSurfaceElement(InputControl.B, 0.26f, 0.72f, 0.20f, 0.25f),
        InputSurfaceElement(InputControl.SELECT, 0.52f, 0.72f, 0.20f, 0.25f),
        InputSurfaceElement(InputControl.START, 0.76f, 0.72f, 0.22f, 0.25f),
    )

    fun read(context: Context, profile: String, role: InputRole = InputRole.SECONDARY): List<InputSurfaceElement> =
        InputLibraries.read(context).layout(profile, role)?.elements.orEmpty()

    internal fun hasLegacy(context: Context, profile: String) = prefs(context).contains(profile)

    internal fun readLegacy(context: Context, profile: String): List<InputSurfaceElement> {
        val text = prefs(context).getString(profile, null) ?: return defaults()
        return runCatching {
            val doc = JSONObject(text)
            require(doc.getInt("version") == 1)
            val elements = doc.getJSONArray("elements")
            (0 until minOf(elements.length(), 28)).mapNotNull { i ->
                val item = elements.optJSONObject(i) ?: return@mapNotNull null
                val control = InputControl.fromId(item.optString("control")) ?: return@mapNotNull null
                val values = listOf("x", "y", "w", "h").map { item.optDouble(it, Double.NaN).toFloat() }
                if (values.any { !it.isFinite() }) return@mapNotNull null
                InputSurfaceElement(control, values[0], values[1], values[2], values[3]).bounded()
            }.distinctBy { it.control }
        }.getOrElse { defaults() }
    }

    fun save(context: Context, profile: String, layout: List<InputSurfaceElement>) {
        InputLibraries.update(context) { library ->
            val saved = library.layout(profile, InputRole.SECONDARY) ?: return@update library
            library.withLayout(saved.copy(elements = layout.map { it.bounded() }))
        }
    }

    internal fun saveLegacy(context: Context, profile: String, layout: List<InputSurfaceElement>) {
        val array = JSONArray()
        for (element in layout.distinctBy { it.control }.take(28)) {
            val e = element.bounded()
            array.put(JSONObject().put("control", e.control.id).put("x", e.x.toDouble()).put("y", e.y.toDouble())
                .put("w", e.width.toDouble()).put("h", e.height.toDouble()))
        }
        prefs(context).edit().putString(profile, JSONObject().put("version", 1).put("elements", array).toString()).apply()
    }
}
