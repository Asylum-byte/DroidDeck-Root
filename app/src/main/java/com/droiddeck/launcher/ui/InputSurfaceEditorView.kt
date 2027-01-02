package com.droiddeck.launcher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.RectF
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.widget.FrameLayout
import com.droiddeck.launcher.input.OnScreenLayout
import com.droiddeck.launcher.input.PadKit
import com.droiddeck.launcher.input.SavedInputLayout
import com.droiddeck.launcher.input.InputSurfaceElement
import com.droiddeck.launcher.input.InputControl
import com.droiddeck.launcher.input.InputSurfaceStyle
import com.droiddeck.launcher.input.dpadPiece
import com.droiddeck.launcher.input.frame
import com.droiddeck.launcher.input.groupOf
import com.droiddeck.launcher.input.snapSurfaceElement
import com.droiddeck.launcher.input.EditorArea
import com.droiddeck.launcher.input.circular
import com.droiddeck.launcher.input.fixedAspect
import com.droiddeck.launcher.input.fitScale
import com.droiddeck.launcher.input.inFrame
import com.droiddeck.launcher.input.logicalControls
import com.droiddeck.launcher.R
import kotlin.math.abs

internal class InputSurfaceEditorView(context: Context) : FrameLayout(context) {
    private var updating = false
    var elements: List<InputSurfaceElement> = emptyList()
        set(value) { if (field != value) { field = value; refreshElements() } }
    var aspect = 1f
        set(value) { if (field != value) { field = value; refreshElements() } }
    var sourceLayout: SavedInputLayout? = null
        set(value) {
            if (field == value) return
            field = value
            updatePreviewStyle()
            refreshElements()
        }
    var style = InputSurfaceStyle()
        set(value) { if (field != value) { field = value; updatePreviewStyle(); invalidate() } }

    fun display(layout: SavedInputLayout, ratio: Float, items: List<InputSurfaceElement>) {
        if (sourceLayout == layout && aspect == ratio && elements == items) return
        updating = true
        try {
            sourceLayout = layout
            aspect = ratio
            elements = items
        } finally { updating = false }
        refreshElements()
    }
    var snap = true
        set(value) { if (field != value) { field = value; if (!value) clearGuides() } }
    /** Grid spacing as a fraction of the width; 0 for no grid. */
    var grid = 0f
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Taps select a control; nothing moves. */
    var selectOnly = false
    var showSafeArea = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private val safePaint = Paint().apply { color = Color.argb(42, 26, 159, 255) }
    private val gridPaint = Paint().apply { color = Color.argb(40, 255, 255, 255); strokeWidth = 1f }
    private var guideX: Float? = null
    private var guideY: Float? = null
    var selected: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    var onSelect: (String?) -> Unit = {}
    var multiple: Set<String>? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    var findTransparent = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private var lastColor: Int? = null
    var colorPreview: EditorPalette? = null
        set(value) {
            val color = value?.current
            if (field === value && color == lastColor) return
            field = value
            lastColor = color
            refreshPreview()
            invalidate()
        }
    var onCutout: (Rect) -> Unit = {}
    var onMultiple: ((Set<String>) -> Unit)? = null
    var onArea: (EditorArea) -> Unit = {}
    private var touchedIds = emptySet<String>()
    private var held = false
    private val longPress = Runnable {
        if (dragging || touchedIds.isEmpty() || multiple != null || !isEnabled) return@Runnable
        held = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onMultiple?.invoke(touchedIds)
    }
    var onBeginEdit: (List<InputSurfaceElement>, Int, Int) -> Unit = { _, _, _ -> }
    var onDraggingChanged: (Boolean) -> Unit = {}
    var onChange: (List<InputSurfaceElement>) -> Unit = {}
    var onResize: (Int, Int) -> Unit = { _, _ -> }
    var onDisplayed: (List<InputSurfaceElement>) -> Unit = {}
    private val preview = InputSurfaceView(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(26, 159, 255); strokeWidth = 2 * resources.displayMetrics.density }
    private val radius = 14 * resources.displayMetrics.density
    private val ghost = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; strokeWidth = radius / 9 }
    private val dashed = DashPathEffect(floatArrayOf(radius * .4f, radius * .25f), 0f)
    private val contour = Path()
    private val contourBounds = RectF()
    private var original: List<InputSurfaceElement> = emptyList()
    private var downX = 0f
    private var downY = 0f
    private var corner = 0
    private var dragging = false
        set(value) {
            if (field == value) return
            field = value
            onDraggingChanged(value)
        }

    private var visibleElements: List<InputSurfaceElement> = emptyList()

    init {
        setBackgroundColor(Color.rgb(10, 11, 13))
        addView(preview, LayoutParams(-1, -1))
    }

    private fun updatePreviewStyle() {
        preview.updateStyle(style, PadKit.forOverlay(context, sourceLayout))
    }

    private var safe = Rect()
    internal var sessionInsets: Rect? = null
        set(value) {
            if (field == value) return
            field = value
            applyCutout(value ?: OnScreenLayout.safeInsets(rootWindowInsets, false))
        }
    private val limits get() = OnScreenLayout.safeBounds(context, sourceLayout?.safeArea, width, height, safe)
    private var frameWidth = 0
    private var frameHeight = 0

    private fun refreshElements() {
        if (updating) return
        invalidate()
        visibleElements = if (selectOnly) elements else sourceLayout?.let { layout ->
            OnScreenLayout.editorElements(context, layout.copy(elements = elements, aspect = aspect), frameWidth, frameHeight, safe = safe)
        } ?: elements
        refreshPreview()
        if (frameWidth > 0 && frameHeight > 0) {
            val bounds = OnScreenLayout.safeBounds(context, sourceLayout?.safeArea, frameWidth, frameHeight, safe)
            onArea(EditorArea(bounds.left.toFloat() / frameWidth, bounds.top.toFloat() / frameHeight,
                1f - bounds.right.toFloat() / frameWidth, 1f - bounds.bottom.toFloat() / frameHeight))
        }
        onDisplayed(visibleElements)
    }

    private fun refreshPreview() {
        val colors = colorPreview
        preview.updateCustomLayout(if (colors == null) visibleElements else visibleElements.map(colors::preview))
    }

    fun imageWindow(id: String, background: Boolean): Path? {
        val item = visibleElements.firstOrNull { it.id == id } ?: return null
        val items = if (background) visibleElements.groupOf(item) else listOf(item)
        return preview.imageWindow(items, background).takeUnless { it.isEmpty }
    }

    private fun applyCutout(fresh: Rect) {
        if (fresh != safe) { safe = fresh; onCutout(fresh); refreshElements() }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        applyCutout(sessionInsets ?: OnScreenLayout.safeInsets(insets, false))
        return super.onApplyWindowInsets(insets)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (measuredWidth == frameWidth && measuredHeight == frameHeight) return
        frameWidth = measuredWidth; frameHeight = measuredHeight
        refreshElements()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        onResize(w, h)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (showSafeArea || dragging) {
            val bounds = limits
            val w = width.toFloat()
            val h = height.toFloat()
            val top = bounds.top.toFloat()
            val bottom = h - bounds.bottom
            canvas.drawRect(0f, 0f, w, top, safePaint)
            canvas.drawRect(0f, bottom, w, h, safePaint)
            canvas.drawRect(0f, top, bounds.left.toFloat(), bottom, safePaint)
            canvas.drawRect(w - bounds.right, top, w, bottom, safePaint)
        }
        if (grid > 0f && !selectOnly && width > 0) {
            val step = grid * width
            var x = step
            while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint); x += step }
            var y = step
            while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, gridPaint); y += step }
        }
        super.dispatchDraw(canvas)
        if (!selectOnly) for (group in visibleElements.logicalControls()) {
            val faint = group.filter { it.opacity * style.opacity < 20f && colorPreview?.targets(it) != true }
            if (faint.isNotEmpty()) drawGhost(canvas, faint)
        }
        paint.style = Paint.Style.STROKE
        guideX?.let { canvas.drawLine(width * it, 0f, width * it, height.toFloat(), paint) }
        guideY?.let { canvas.drawLine(0f, height * it, width.toFloat(), height * it, paint) }
        val selection = selection()
        if (selection.isEmpty()) return
        if (multiple != null) {
            paint.alpha = 155
            for (group in selection.logicalControls()) {
                val item = group.frame()
                val r = if (item.circular) minOf(item.width * width, item.height * height) / 2 else radius * .35f
                canvas.drawRoundRect(item.x * width, item.y * height, (item.x + item.width) * width,
                    (item.y + item.height) * height, r, r, paint)
            }
            paint.alpha = 255
        }
        val e = selection.frame()
        val l = width * e.x; val t = height * e.y; val r = l + width * e.width; val b = t + height * e.height
        paint.style = Paint.Style.STROKE; canvas.drawRect(l, t, r, b, paint)
        paint.style = Paint.Style.FILL
        if (!selectOnly) for (x in listOf(l, r)) for (y in listOf(t, b)) canvas.drawCircle(x, y, radius / 3, paint)
    }

    private fun selection() = multiple?.let { ids -> visibleElements.filter { it.id in ids } }
        ?: visibleElements.firstOrNull { it.id == selected }?.let { visibleElements.groupOf(it) }.orEmpty()

    private fun drawGhost(canvas: Canvas, group: List<InputSurfaceElement>) {
        val e = group.first()
        preview.controlContour(group, contour)
        if (contour.isEmpty) return
        val box = contourBounds
        contour.computeBounds(box, false)
        val marked = findTransparent && e.opacity == 0f
        val ink = if (marked) Color.rgb(68, 200, 255) else Color.argb(170, 218, 230, 242)
        ghost.style = Paint.Style.FILL
        ghost.color = if (marked) Color.argb(96, 14, 140, 243) else Color.argb(100, 14, 26, 40)
        canvas.drawPath(contour, ghost)
        ghost.style = Paint.Style.STROKE
        ghost.color = ink
        ghost.pathEffect = dashed
        canvas.drawPath(contour, ghost)
        ghost.pathEffect = null
        ghost.style = Paint.Style.FILL
        ghost.textSize = minOf(radius, box.height() * .37f, box.width() * .4f)
        val title = when {
            e.dpadPiece -> context.getString(R.string.input_element_dpad)
            e.name != e.control.label -> e.name
            e.control == InputControl.LS -> context.getString(R.string.touch_left_stick)
            e.control == InputControl.RS -> context.getString(R.string.touch_right_stick)
            else -> e.name
        }
        val text = android.text.TextUtils.ellipsize(title, android.text.TextPaint(ghost), .88f * box.width(), android.text.TextUtils.TruncateAt.END)
        canvas.drawText(text.toString(), box.centerX(), box.centerY() - (ghost.ascent() + ghost.descent()) / 2, ghost)
        ghost.textSize *= .7f
        canvas.drawText("${(e.opacity * 100).toInt()}%", box.centerX(), box.centerY() + ghost.textSize * 1.5f, ghost)
    }

    private fun contains(e: InputSurfaceElement, x: Float, y: Float) = x / width in e.x..(e.x + e.width) && y / height in e.y..(e.y + e.height)

    private fun clearGuides() { guideX = null; guideY = null; invalidate() }

    private fun onGrid(e: InputSurfaceElement, corner: Int): InputSurfaceElement {
        val sx = grid
        val sy = grid * width / height.coerceAtLeast(1)
        fun round(value: Float, step: Float) = (Math.round(value / step) * step)
        if (corner == 0) return EditorArea().place(e, round(e.x, sx), round(e.y, sy))
        fun Float.within(low: Float, high: Float) = coerceIn(minOf(low, high), maxOf(low, high))
        val right = if (corner and 2 != 0) round(e.x + e.width, sx).within(e.x + .03f, 1f) else e.x + e.width
        val bottom = if (corner and 8 != 0) round(e.y + e.height, sy).within(e.y + .03f, 1f) else e.y + e.height
        val left = if (corner and 1 != 0) round(e.x, sx).within(0f, right - .03f) else e.x
        val top = if (corner and 4 != 0) round(e.y, sy).within(0f, bottom - .03f) else e.y
        return e.copy(x = left, y = top, width = right - left, height = bottom - top).bounded()
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = true

    override fun onDetachedFromWindow() {
        removeCallbacks(longPress)
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width == 0 || height == 0) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clearGuides()
                downX = event.x; downY = event.y; dragging = false; corner = 0
                removeCallbacks(longPress)
                held = false
                val picked = selection()
                val current = picked.takeIf { it.isNotEmpty() }?.frame()
                if (current != null && !selectOnly) {
                    val left = width * current.x; val top = height * current.y
                    val right = left + width * current.width; val bottom = top + height * current.height
                    val horizontal = if (abs(downX - left) < radius) 1 else if (abs(downX - right) < radius) 2 else 0
                    val vertical = if (abs(downY - top) < radius) 4 else if (abs(downY - bottom) < radius) 8 else 0
                    if (horizontal != 0 && vertical != 0) corner = horizontal or vertical
                }
                val touched = if (corner != 0 && multiple == null) picked.firstOrNull()
                    else visibleElements.asReversed().firstOrNull { contains(it, downX, downY) }
                    ?: visibleElements.filter { it.dpadPiece }.takeIf { it.isNotEmpty() && contains(it.frame(), downX, downY) }
                        ?.let { pad -> pad.firstOrNull { it.id == selected } ?: pad.first() }
                val unit = touched?.let { visibleElements.groupOf(it) }.orEmpty()
                touchedIds = unit.map { it.id }.toSet()
                if (multiple == null) {
                    original = unit
                    selected = touched?.id; onSelect(selected)
                    if (!selectOnly && onMultiple != null && corner == 0 && touched != null)
                        postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                } else original = if (corner != 0 || touched?.id in multiple.orEmpty() ||
                    touched == null && current != null && contains(current, downX, downY)) picked else emptyList()
            }
            MotionEvent.ACTION_MOVE -> {
                if (original.isEmpty() || selectOnly) return true
                val e = original.frame()
                if (!dragging && abs(event.x - downX) + abs(event.y - downY) > ViewConfiguration.get(context).scaledTouchSlop) {
                    removeCallbacks(longPress)
                    dragging = true; onBeginEdit(visibleElements, width, height)
                }
                if (!dragging) return true
                val dx = (event.x - downX) / width; val dy = (event.y - downY) / height
                val next = if (corner == 0) EditorArea().place(e, e.x + dx, e.y + dy)
                    else {
                        val minW = (.03f * e.width / original.minOf { it.width }).coerceIn(.03f, e.width.coerceAtLeast(.03f))
                        val minH = (.03f * e.height / original.minOf { it.height }).coerceIn(.03f, e.height.coerceAtLeast(.03f))
                        val left = if (corner and 1 != 0) (e.x + dx).coerceIn(0f, (e.x + e.width - minW).coerceAtLeast(0f)) else e.x
                        val top = if (corner and 4 != 0) (e.y + dy).coerceIn(0f, (e.y + e.height - minH).coerceAtLeast(0f)) else e.y
                        val right = if (corner and 2 != 0) (e.x + e.width + dx).coerceIn((left + minW).coerceAtMost(1f), 1f) else e.x + e.width
                        val bottom = if (corner and 8 != 0) (e.y + e.height + dy).coerceIn((top + minH).coerceAtMost(1f), 1f) else e.y + e.height
                        e.copy(x = left, y = top, width = right - left, height = bottom - top).bounded()
                    }
                val limit = limits
                val area = EditorArea(limit.left.toFloat() / width, limit.top.toFloat() / height,
                    1f - limit.right.toFloat() / width, 1f - limit.bottom.toFloat() / height)
                val uniform = corner != 0 && (multiple != null || original.all { it.fixedAspect != null })
                val projection = if (uniform) {
                    val w = e.width * width
                    val h = e.height * height
                    val moveX = (event.x - downX) * (if (corner and 1 != 0) -1 else 1)
                    val moveY = (event.y - downY) * (if (corner and 4 != 0) -1 else 1)
                    original.fitScale(1f + (w * moveX + h * moveY) / (w * w + h * h), area, corner)
                } else next
                val aligned = if (snap) snapSurfaceElement(projection, visibleElements.filter { v -> original.none { it.id == v.id } }, 9 * resources.displayMetrics.density / width,
                    9 * resources.displayMetrics.density / height, corner) else null
                if (aligned != null && (aligned.x != null && aligned.x != guideX || aligned.y != null && aligned.y != guideY)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                guideX = aligned?.x; guideY = aligned?.y
                val target = if (grid > 0f && aligned?.x == null && aligned?.y == null) onGrid(projection, corner)
                    else aligned?.element ?: projection
                val l = limit.left.toFloat() / width
                val t = limit.top.toFloat() / height
                val r = 1f - limit.right.toFloat() / width
                val b = 1f - limit.bottom.toFloat() / height
                val f = if (uniform) {
                    val scale = when {
                        aligned?.x == null && aligned?.y != null -> target.height / e.height
                        aligned?.y == null && aligned?.x != null -> target.width / e.width
                        abs(target.width - projection.width) * width < abs(target.height - projection.height) * height -> target.width / e.width
                        else -> target.height / e.height
                    }
                    original.fitScale(scale, area, corner).also {
                        if (abs(it.width - target.width) * width > .5f) guideX = null
                        if (abs(it.height - target.height) * height > .5f) guideY = null
                    }
                } else if (corner == 0) area.place(target, target.x, target.y).also {
                    if (it.x != target.x) guideX = null
                    if (it.y != target.y) guideY = null
                }
                else {
                    val left = maxOf(l, target.x)
                    val top = maxOf(t, target.y)
                    target.copy(x = left, y = top, width = (minOf(r, target.x + target.width) - left).coerceAtLeast(.03f),
                        height = (minOf(b, target.y + target.height) - top).coerceAtLeast(.03f))
                }
                onChange(original.inFrame(f))
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (event.actionMasked == MotionEvent.ACTION_UP && !dragging && !held && touchedIds.isNotEmpty())
                    multiple?.let { onMultiple?.invoke(if (it.containsAll(touchedIds)) it - touchedIds else it + touchedIds) }
                original = emptyList(); dragging = false; clearGuides()
            }
        }
        return true
    }
}
