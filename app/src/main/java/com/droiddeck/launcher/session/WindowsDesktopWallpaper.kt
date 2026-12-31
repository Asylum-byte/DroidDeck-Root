package com.droiddeck.launcher.session

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.droiddeck.launcher.runtime.LinuxRuntime
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The picture behind a game's Windows desktop: the game's wide art, dimmed so the icons' names stay readable.
 *  Wine shows only bitmaps, and at their own size. */
object WindowsDesktopWallpaper {
    private const val PATH = "root/.cache/droiddeck/windows-desktop.bmp"
    internal const val HEIGHT = 600
    private const val MIN_WIDTH = 1067
    private const val MAX_WIDTH = 1920

    /** Writes the picture and returns its path for the guest. */
    fun write(context: Context, art: File?): String {
        save(File(LinuxRuntime.rootDir(context), PATH), draw(art?.let(::decode)))
        return "/$PATH"
    }

    /** Makes the written picture fill a desktop of this size, which is known only once the session starts. */
    fun fit(context: Context, width: Int, height: Int) {
        val file = File(LinuxRuntime.rootDir(context), PATH)
        val picture = BitmapFactory.decodeFile(file.path) ?: return
        if (picture.width != width || picture.height != height) save(file, filled(picture, width, height))
    }

    internal fun filled(picture: Bitmap, width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(picture, middle(picture, width, height), Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        }

    /** The largest part of [art] with the shape of [width] by [height]. */
    private fun middle(art: Bitmap, width: Int, height: Int): Rect {
        val scale = maxOf(width / art.width.toFloat(), height / art.height.toFloat())
        val wide = (width / scale).toInt().coerceIn(1, art.width)
        val tall = (height / scale).toInt().coerceIn(1, art.height)
        val left = (art.width - wide) / 2
        val top = (art.height - tall) / 2
        return Rect(left, top, left + wide, top + tall)
    }

    private fun save(out: File, picture: Bitmap) {
        out.parentFile?.mkdirs()
        val staged = File(out.path + ".tmp")
        staged.writeBytes(bmp(picture))
        picture.recycle()
        check(staged.renameTo(out))
    }

    private fun decode(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outHeight / (sample * 2) >= HEIGHT) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    internal fun draw(art: Bitmap?): Bitmap {
        val width = if (art == null) MIN_WIDTH else (art.width.toLong() * HEIGHT / art.height).toInt().coerceIn(MIN_WIDTH, MAX_WIDTH)
        val picture = Bitmap.createBitmap(width, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val all = RectF(0f, 0f, width.toFloat(), HEIGHT.toFloat())
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        if (art == null) {
            paint.shader = RadialGradient(width / 2f, HEIGHT / 2f, width * 0.6f, intArrayOf(0xFF1B2F55.toInt(), 0xFF0E1830.toInt(), 0xFF070B14.toInt()), null, Shader.TileMode.CLAMP)
            canvas.drawRect(all, paint)
            return picture
        }
        canvas.drawBitmap(art, middle(art, width, HEIGHT), all, paint)
        paint.shader = LinearGradient(0f, 0f, 0f, HEIGHT.toFloat(), intArrayOf(0xA0070B14.toInt(), 0x30070B14, 0x30070B14), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(all, paint)
        return picture
    }

    internal fun bmp(picture: Bitmap): ByteArray {
        val width = picture.width
        val height = picture.height
        val row = (width * 3 + 3) / 4 * 4
        val out = ByteBuffer.allocate(54 + row * height).order(ByteOrder.LITTLE_ENDIAN)
        out.put('B'.code.toByte()).put('M'.code.toByte()).putInt(out.capacity()).putInt(0).putInt(54)
        out.putInt(40).putInt(width).putInt(height).putShort(1).putShort(24).putInt(0).putInt(row * height)
            .putInt(2835).putInt(2835).putInt(0).putInt(0)
        val pixels = IntArray(width)
        for (y in height - 1 downTo 0) {
            picture.getPixels(pixels, 0, width, 0, y, width, 1)
            for (p in pixels) out.put(p.toByte()).put((p shr 8).toByte()).put((p shr 16).toByte())
            repeat(row - width * 3) { out.put(0) }
        }
        return out.array()
    }
}
