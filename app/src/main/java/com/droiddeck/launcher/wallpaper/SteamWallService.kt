package com.droiddeck.launcher.wallpaper

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.Choreographer
import android.view.SurfaceHolder
import androidx.compose.ui.graphics.toArgb
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.ui.Themes
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

class SteamWallService : WallpaperService() {
    override fun onCreateEngine(): Engine = WallEngine()

    private inner class WallEngine : Engine() {
        private val thread = HandlerThread("steam-wall").also { it.start() }
        private val handler = Handler(thread.looper)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val rect = RectF()
        private val clip = Path()
        private val art = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        @Volatile private var covers: List<Bitmap> = emptyList()
        private val lock = Any()
        private val redraw = Runnable { draw() }
        private var visible = false
        private var surfaceLive = false
        private var destroyed = false
        private var lastFrame = 0L
        private var phase = 0f
        private var choreographer: Choreographer? = null
        private var nextFrameUptimeMs = 0L
        private val cappedTick = Runnable { onCappedTick() }

        private fun onCappedTick() {
            if (!visible || !synchronized(lock) { surfaceLive && !destroyed }) return
            val fps = framesPerSecond()
            if (fps == WallPrefs.MATCH_SCREEN) {
                nextFrameUptimeMs = 0L
                startTicking()
                return
            }
            val startMs = SystemClock.uptimeMillis()
            val intervalMs = (1_000L / fps.coerceAtLeast(1)).coerceAtLeast(1L)
            nextFrameUptimeMs = if (nextFrameUptimeMs == 0L || startMs - nextFrameUptimeMs >= intervalMs) {
                startMs + intervalMs
            } else {
                nextFrameUptimeMs + intervalMs
            }
            runCatching { draw() }
            val nowMs = SystemClock.uptimeMillis()
            if (nextFrameUptimeMs <= nowMs) {
                val skipped = (nowMs - nextFrameUptimeMs) / intervalMs + 1
                nextFrameUptimeMs += skipped * intervalMs
            }
            if (visible && synchronized(lock) { surfaceLive && !destroyed }) {
                handler.removeCallbacks(cappedTick)
                handler.postAtTime(cappedTick, nextFrameUptimeMs)
            }
        }
        private val tick = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!visible || !synchronized(lock) { surfaceLive && !destroyed }) return
                val fps = framesPerSecond()
                if (fps != WallPrefs.MATCH_SCREEN) {
                    scheduleNext(fps)
                    return
                }
                runCatching { draw() }
                if (synchronized(lock) { surfaceLive && !destroyed }) {
                    choreographer?.postFrameCallback(this)
                }
            }
        }

        private fun scheduleNext(fps: Int) {
            if (!visible || !synchronized(lock) { surfaceLive && !destroyed }) return
            if (fps == WallPrefs.MATCH_SCREEN) {
                nextFrameUptimeMs = 0L
                val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
                c.removeFrameCallback(tick)
                c.postFrameCallback(tick)
            } else {
                val intervalMs = (1_000L / fps.coerceAtLeast(1)).coerceAtLeast(1L)
                nextFrameUptimeMs = SystemClock.uptimeMillis() + intervalMs
                handler.removeCallbacks(cappedTick)
                handler.postAtTime(cappedTick, nextFrameUptimeMs)
            }
        }

        private fun startTicking() {
            stopTicking()
            val fps = framesPerSecond()
            if (fps == WallPrefs.MATCH_SCREEN) {
                scheduleNext(fps)
            } else {
                handler.post(cappedTick)
            }
        }

        private fun stopTicking() {
            nextFrameUptimeMs = 0L
            choreographer?.removeFrameCallback(tick)
            handler.removeCallbacks(cappedTick)
        }

        private fun recycleCovers() {
            val old = synchronized(lock) {
                covers.also { covers = emptyList() }
            }
            old.forEach { if (!it.isRecycled) it.recycle() }
        }

        private fun framesPerSecond(): Int = WallPrefs.fps(applicationContext)

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            handler.post {
                val loaded = loadCovers()
                val keep = synchronized(lock) {
                    if (destroyed) false else {
                        covers = loaded
                        true
                    }
                }
                if (!keep) loaded.forEach { if (!it.isRecycled) it.recycle() }
            }
        }

        private fun loadCovers(): List<Bitmap> {
            if (synchronized(lock) { destroyed }) return emptyList()
            val d = resources.displayMetrics.density
            val targetW = (112f * d).toInt()
            val files = runCatching { Library.steamLibraryArt(applicationContext).distinctBy { it.first }.shuffled().take(MAX_COVERS) }
                .getOrDefault(emptyList())
            val loaded = ArrayList<Bitmap>(files.size)
            for ((_, file) in files) {
                if (synchronized(lock) { destroyed }) {
                    loaded.forEach { if (!it.isRecycled) it.recycle() }
                    return emptyList()
                }
                val bmp = runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= targetW) sample *= 2
                    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    })
                }.getOrNull()
                if (bmp != null) loaded.add(bmp)
            }
            return loaded
        }

        override fun onVisibilityChanged(visible: Boolean) {
            handler.post {
                this.visible = visible
                stopTicking()
                if (visible) {
                    lastFrame = SystemClock.uptimeMillis()
                    startTicking()
                }
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            synchronized(lock) { surfaceLive = true }
            handler.post {
                stopTicking()
                if (visible) startTicking()
            }
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            redrawNow()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            handler.removeCallbacks(redraw)
            handler.post(redraw)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            synchronized(lock) { surfaceLive = false }
            handler.removeCallbacks(redraw)
            handler.removeCallbacks(cappedTick)
            handler.post { stopTicking() }
        }

        override fun onDestroy() {
            synchronized(lock) {
                surfaceLive = false
                destroyed = true
            }
            handler.removeCallbacks(redraw)
            handler.removeCallbacks(cappedTick)
            handler.post {
                visible = false
                stopTicking()
                recycleCovers()
            }
            thread.quitSafely()
        }

        private fun redrawNow() {
            val done = CountDownLatch(1)
            handler.removeCallbacks(redraw)
            handler.post(redraw)
            handler.post { done.countDown() }
            done.await(REDRAW_WAIT_MS, TimeUnit.MILLISECONDS)
        }

        private fun draw() {
            synchronized(lock) {
                if (!surfaceLive || !surfaceHolder.surface.isValid) return
                val canvas = surfaceHolder.surface.lockHardwareCanvas() ?: return
                try {
                    render(canvas, canvas.width.toFloat(), canvas.height.toFloat())
                } finally {
                    surfaceHolder.surface.unlockCanvasAndPost(canvas)
                }
            }
        }

        private fun render(canvas: Canvas, w: Float, h: Float) {
            val pal = Themes.current(applicationContext)
            val bg = pal.background.toArgb()
            val d = resources.displayMetrics.density
            val capW = 112f * d
            val capH = 168f * d
            val gap = 14f * d
            val radius = 10f * d
            val tilt = Math.toRadians(TILT.toDouble())
            val cs = cos(tilt).toFloat()
            val sn = sin(tilt).toFloat()
            val wallW = (w * cs + h * sn) * 1.1f
            val wallH = maxOf(h * 2.4f, (w * sn + h * cs) * 1.1f)
            val columns = ((wallW + gap) / (capW + gap)).toInt() + 1
            val perRun = ((wallH + gap) / (capH + gap)).toInt() + 1
            val run = (capH + gap) * perRun
            val now = SystemClock.uptimeMillis()
            if (lastFrame != 0L) phase = (phase + (now - lastFrame) * WallPrefs.speed(applicationContext) / DRIFT_MS) % 1f
            lastFrame = now
            val shift = run * phase
            val px = w / 2f
            val py = h / 2f
            val left = px - wallW / 2f
            val top = py - wallH / 2f

            val deck = covers
            canvas.drawColor(bg)
            fill.color = pal.surface.toArgb()
            stroke.color = pal.line.toArgb()
            stroke.strokeWidth = d
            canvas.save()
            canvas.rotate(-TILT, px, py)
            for (c in 0 until columns) {
                val x = left + c * (capW + gap)
                val dy = if (c % 2 == 0) -shift else shift - run
                for (i in 0 until perRun * 2) {
                    val y = top + i * (capH + gap) + dy
                    val lx = x + capW / 2 - px
                    val ly = y + capH / 2 - py
                    val sx = px + lx * cs + ly * sn
                    val sy = py - lx * sn + ly * cs
                    if (sx < -capH || sx > w + capH || sy < -capH || sy > h + capH) continue
                    rect.set(x, y, x + capW, y + capH)
                    canvas.drawRoundRect(rect, radius, radius, fill)
                    if (deck.isNotEmpty()) {
                        val cover = deck[(c * 5 + (i % perRun) * 3) % deck.size]
                        clip.rewind()
                        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
                        canvas.save()
                        canvas.clipPath(clip)
                        canvas.drawBitmap(cover, null, rect, art)
                        canvas.restore()
                    }
                    canvas.drawRoundRect(rect, radius, radius, stroke)
                }
            }
            canvas.restore()
        }
    }

    private companion object {
        const val MAX_COVERS = 48
        const val TILT = 13f
        const val DRIFT_MS = 50_000L
        const val REDRAW_WAIT_MS = 200L
    }
}
