package com.droiddeck.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.droiddeck.launcher.input.InputButtonImages
import com.droiddeck.launcher.input.InputDecoration
import com.droiddeck.launcher.input.InputImageCrop
import kotlin.math.max

internal fun RectF.cover(image: android.graphics.Bitmap, crop: InputImageCrop) {
    val scale = max(width() / image.width, height() / image.height) * crop.zoom
    val dx = (image.width * scale - width()) / 2
    val dy = (image.height * scale - height()) / 2
    inset(-dx, -dy)
    offset(dx * crop.x, dy * crop.y)
}

internal class ControlFinish(context: Context, private val style: InputDecoration) {
    private val bitmap = InputButtonImages.load(context, style.backgroundImage)
    private val density = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val dst = RectF()
    val hasImage get() = bitmap != null

    fun draw(canvas: Canvas, path: Path, lit: Boolean, fallback: Paint) {
        bitmap?.let { image ->
            path.computeBounds(dst, false)
            dst.cover(image, style.crop)
            val saved = canvas.save()
            canvas.clipPath(path)
            canvas.drawBitmap(image, null, dst, paint)
            if (lit) canvas.drawColor(0x663398ff)
            canvas.restoreToCount(saved)
        }
        val width = style.strokeDp
        if (width == 0) return
        border.color = style.strokeColor ?: fallback.color
        border.strokeWidth = if (width == null) fallback.strokeWidth else 2 * width * density
        drawBorder(canvas, path)
    }

    fun drawBorder(canvas: Canvas, path: Path) {
        if (style.strokeDp == 0) return
        if (style.strokeDp == null) return canvas.drawPath(path, border)
        val saved = canvas.save()
        canvas.clipPath(path)
        canvas.drawPath(path, border)
        canvas.restoreToCount(saved)
    }
}
