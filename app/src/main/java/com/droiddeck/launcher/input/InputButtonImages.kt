package com.droiddeck.launcher.input

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.util.UUID

internal object InputButtonImages {
    const val DIR = "screenkeys"
    private const val MAX_SIZE_PX = 512
    private val filename = Regex("[A-Za-z0-9_.-]{1,128}")
    private val cache by lazy {
        object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }

    fun validName(name: String) = name.matches(filename) && name != "." && name != ".."

    fun file(context: Context, name: String): File? =
        name.takeIf(::validName)?.let { File(File(context.filesDir, DIR), it) }

    fun load(context: Context, name: String): Bitmap? {
        if (name.isEmpty()) return null
        val path = file(context, name)?.path ?: return null
        cache.get(path)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val size = maxOf(bounds.outWidth, bounds.outHeight)
        if (size <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (size / inSampleSize > MAX_SIZE_PX) inSampleSize *= 2
        }
        return BitmapFactory.decodeFile(path, options)?.also { cache.put(path, it) }
    }

    fun discardImport(context: Context, name: String) {
        val file = file(context, name) ?: return
        cache.remove(file.path)
        file.delete()
    }

    fun import(context: Context, uri: Uri): String? {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val name = "key_" + UUID.randomUUID() + ".png"
        val longest = MAX_SIZE_PX
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val source = maxOf(bounds.outWidth, bounds.outHeight)
            if (source <= 0) return@runCatching null
            var sample = 1
            while (source / (sample * 2) >= longest) sample *= 2
            val bitmap = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return@runCatching null
            val scale = longest.toFloat() / maxOf(bitmap.width, bitmap.height)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1), true) else bitmap
            try {
                val saved = File(dir, name).outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (saved) {
                    cache.put(File(dir, name).path, scaled)
                    name
                } else null
            } finally {
                if (scaled !== bitmap) bitmap.recycle()
            }
        }.getOrNull().also { if (it == null) File(dir, name).delete() }
    }
}
