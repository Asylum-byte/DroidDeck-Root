package com.droiddeck.launcher.input

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class EditorArea(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top

    fun place(e: InputSurfaceElement, x: Float, y: Float) = e.copy(
        x = x.coerceIn(left, max(left, right - e.width)), y = y.coerceIn(top, max(top, bottom - e.height)))
}

internal val InputSurfaceElement.circular get() = isButton && !dpadPiece && buttonShape == InputButtonShape.CIRCLE
internal val InputSurfaceElement.fixedAspect get() = if (circular && (lockedAspect != null || !id.startsWith("legacy:"))) 1f else lockedAspect

internal fun InputSurfaceElement.fitAspect(screenAspect: Float, area: EditorArea = EditorArea()): InputSurfaceElement {
    val ratio = (fixedAspect ?: return this) / screenAspect
    if (!ratio.isFinite() || ratio <= 0f || abs(width / height - ratio) < .00001f) return this
    val minHeight = max(.03f, .03f / ratio)
    val maxHeight = min(area.height, area.width / ratio).coerceAtLeast(0f)
    val h = min(height, width / ratio).coerceIn(min(minHeight, maxHeight), maxHeight)
    val w = h * ratio
    return area.place(copy(width = w, height = h), x + (width - w) / 2, y + (height - h) / 2)
}

internal fun List<InputSurfaceElement>.logicalControls(): List<List<InputSurfaceElement>> {
    val pad = filter { it.dpadPiece }
    return mapNotNull { if (!it.dpadPiece) listOf(it) else if (it == pad.first()) pad else null }
}

internal fun List<InputSurfaceElement>.inFrame(target: InputSurfaceElement): List<InputSurfaceElement> {
    val old = frame()
    val sx = target.width / old.width
    val sy = target.height / old.height
    return map { it.copy(x = target.x + (it.x - old.x) * sx, y = target.y + (it.y - old.y) * sy,
        width = it.width * sx, height = it.height * sy).bounded() }
}

internal fun List<InputSurfaceElement>.fitScale(factor: Float, area: EditorArea, corner: Int = 0): InputSurfaceElement {
    val box = frame()
    val left = corner and 1 != 0
    val top = corner and 4 != 0
    val maxW = if (corner == 0) area.width else if (left) box.x + box.width - area.left else area.right - box.x
    val maxH = if (corner == 0) area.height else if (top) box.y + box.height - area.top else area.bottom - box.y
    val maxScale = min(maxW / box.width, maxH / box.height).coerceAtLeast(0f)
    val minScale = .03f / minOf { min(it.width, it.height) }
    val scale = factor.coerceIn(min(minScale, maxScale), maxScale)
    val w = box.width * scale
    val h = box.height * scale
    val x = box.x + (box.width - w) * when { corner == 0 -> .5f; left -> 1f; else -> 0f }
    val y = box.y + (box.height - h) * when { corner == 0 -> .5f; top -> 1f; else -> 0f }
    return area.place(box.copy(width = w, height = h), x, y)
}

internal enum class Arrange { LEFT, CENTER_X, RIGHT, TOP, CENTER_Y, BOTTOM, SPACE_X, SPACE_Y }

internal fun List<InputSurfaceElement>.arranged(mode: Arrange): List<InputSurfaceElement> {
    val groups = logicalControls()
    if (groups.size < 2) return this
    val box = frame()
    val horizontal = mode == Arrange.SPACE_X
    val space = horizontal || mode == Arrange.SPACE_Y
    val sorted = if (space) groups.sortedBy { if (horizontal) it.frame().x else it.frame().y } else groups
    val gap = if (space) {
        val used = sorted.sumOf { (if (horizontal) it.frame().width else it.frame().height).toDouble() }.toFloat()
        ((if (horizontal) box.width else box.height) - used) / (groups.size - 1)
    } else 0f
    var offset = 0f
    val moved = sorted.flatMap { group ->
        val e = group.frame()
        val x = when (mode) {
            Arrange.LEFT -> box.x
            Arrange.CENTER_X -> box.x + (box.width - e.width) / 2
            Arrange.RIGHT -> box.x + box.width - e.width
            Arrange.SPACE_X -> box.x + offset
            else -> e.x
        }
        val y = when (mode) {
            Arrange.TOP -> box.y
            Arrange.CENTER_Y -> box.y + (box.height - e.height) / 2
            Arrange.BOTTOM -> box.y + box.height - e.height
            Arrange.SPACE_Y -> box.y + offset
            else -> e.y
        }
        offset += gap + if (horizontal) e.width else e.height
        if (x < box.x - .00001f || x + e.width > box.x + box.width + .00001f ||
            y < box.y - .00001f || y + e.height > box.y + box.height + .00001f) return this
        group.map { it.copy(x = it.x + (x - e.x), y = it.y + (y - e.y)).bounded() }
    }.associateBy { it.id }
    return map { moved.getValue(it.id) }
}

internal class ControlAppearance(source: InputSurfaceElement, nativeArt: Boolean = false) {
    private val opacity = source.opacity
    private val color = source.backgroundColor
    private val decoration = source.decoration
    private val style = when {
        source.buttonStyle != InputButtonStyle.AUTO -> source.buttonStyle
        nativeArt && (source.id.startsWith("legacy:") || source.id == "builtin:keyboard") -> InputButtonStyle.GLASS
        else -> InputButtonStyle.SOLID
    }
    private val button = source.isButton && !source.dpadPiece
    private val shape = source.buttonShape.takeIf { button }
    private val label = source.labelStyle.takeIf { button }
    private val show = source.showLabel.takeIf { button && source.icon == 0 && source.image.isEmpty() }
    private val pad = source.dpadStyle.takeIf { source.kind == InputElementKind.DPAD || source.stickShape == InputStickShape.DPAD }
    private val trackpad = source.kind == InputElementKind.TRACKPAD

    fun applyTo(target: InputSurfaceElement, aspect: Float, area: EditorArea): InputSurfaceElement {
        if (trackpad || target.kind == InputElementKind.TRACKPAD) return target.copy(opacity = opacity)
        val otherButton = target.isButton && !target.dpadPiece
        val nextStyle = if (style == InputButtonStyle.OUTLINE && !otherButton) target.buttonStyle else style
        val next = target.copy(opacity = opacity, backgroundColor = color, buttonStyle = nextStyle, decoration = decoration)
        if (otherButton && shape != null) {
            val changed = shape != target.buttonShape
            val result = next.copy(buttonShape = shape, labelStyle = label ?: target.labelStyle,
                showLabel = if (target.icon == 0 && target.image.isEmpty()) show ?: target.showLabel else target.showLabel,
                lockedAspect = when { shape == InputButtonShape.CIRCLE -> 1f; target.circular -> null; else -> target.lockedAspect })
            return if (changed && result.circular) result.fitAspect(aspect, area) else result
        }
        return if (pad != null && (target.kind == InputElementKind.DPAD || target.stickShape == InputStickShape.DPAD))
            next.copy(dpadStyle = pad) else next
    }
}
