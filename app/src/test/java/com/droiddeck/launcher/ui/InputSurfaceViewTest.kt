package com.droiddeck.launcher.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import android.view.View
import android.widget.FrameLayout
import com.droiddeck.launcher.input.*
import com.droiddeck.launcher.input.JoyConPadTest
import com.droiddeck.launcher.input.PadBridge
import com.droiddeck.launcher.session.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, instrumentedPackages = ["com.droiddeck.launcher.input.FakeInputWriter"],
    shadows = [JoyConPadTest.RecordingWriter::class, SessionInputPointerTest.CompositorShadow::class])
class InputSurfaceViewTest {
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun nativeAndCustomDPadsFadeAsOneIncludingTheirArrows() {
        val context = RuntimeEnvironment.getApplication()
        val stock = InputLibraries.read(context).layouts.first { it.id == InputLibraries.OVERLAY }
        val arms = OnScreenLayout.editorElements(context, stock, 1600, 720).filter { it.dpadPiece }
        assertEquals(4, arms.size)
        val custom = InputSurfaceElement(InputControl.LS, .15f, .2f, .23f, .5f, id = "directions",
            kind = InputElementKind.DPAD, buttonStyle = InputButtonStyle.GLASS)
        for (elements in listOf(arms, listOf(custom))) {
            val panel = InputSurfaceView(context)
            panel.updateStyle(InputSurfaceStyle(), PadKit.forOverlay(context, stock))
            val bitmap = Bitmap.createBitmap(1600, 720, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(1600 * 720)
            fun alpha(opacity: Float): Int {
                panel.updateCustomLayout(elements.map { it.copy(opacity = opacity) })
                panel.measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
                panel.layout(0, 0, 1600, 720)
                bitmap.eraseColor(Color.TRANSPARENT)
                panel.draw(Canvas(bitmap))
                bitmap.getPixels(pixels, 0, 1600, 0, 0, 1600, 720)
                return pixels.maxOf { Color.alpha(it) }
            }
            assertTrue(alpha(1f) > 200)
            assertTrue(alpha(.4f) in 80..104)
            assertEquals(0, alpha(0f))
            bitmap.recycle()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun replacingOneArrowWithAPictureKeepsTheCrossAndItsOtherArrows() {
        val context = RuntimeEnvironment.getApplication()
        val stock = InputLibraries.read(context).layouts.first { it.id == InputLibraries.OVERLAY }
        val arms = OnScreenLayout.editorElements(context, stock, 1600, 720).filter { it.dpadPiece }
        val file = InputButtonImages.file(context, "arrow.png")!!
        file.parentFile!!.mkdirs()
        val image = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.RED)
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        val view = InputSurfaceView(context)
        view.updateStyle(InputSurfaceStyle(), PadKit.forOverlay(context, stock))
        val result = Bitmap.createBitmap(1600, 720, Bitmap.Config.ARGB_8888)
        fun render(keys: List<InputSurfaceElement>) {
            view.updateCustomLayout(keys)
            view.measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1600, 720)
            result.eraseColor(Color.TRANSPARENT)
            view.draw(Canvas(result))
        }
        render(arms)
        val original = result.copy(Bitmap.Config.ARGB_8888, false)
        for (arm in arms) {
            val edited = arms.map { if (it == arm) it.copy(image = file.name, imageCrop = InputImageCrop(1.5f), toggle = true) else it }
            render(edited)
            val shape = view.imageWindow(edited, true)
            val frame = android.graphics.RectF().apply { shape.computeBounds(this, false) }
            val x = frame.centerX().toInt()
            val y = frame.centerY().toInt()
            assertTrue(Color.alpha(result.getPixel(x, y)) > 0)
            assertEquals(original.getPixel(x, y), result.getPixel(x, y))
            assertEquals(0, result.getPixel(frame.left.toInt() + 4, frame.top.toInt() + 4))
            for (button in arms) {
                val px = ((button.x + button.width / 2) * 1600).toInt()
                val py = ((button.y + button.height / 2) * 720).toInt()
                val expected = if (button == arm) Color.RED else original.getPixel(px, py)
                assertEquals(expected, result.getPixel(px, py))
            }
        }
        render(arms)
        assertTrue(original.sameAs(result))
        original.recycle()
        result.recycle()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun invisibleNativeControlsFollowTheCrossStickAndShoulderContours() {
        val context = RuntimeEnvironment.getApplication()
        val stock = InputLibraries.read(context).layouts.first { it.id == InputLibraries.OVERLAY }
        val keys = OnScreenLayout.editorElements(context, stock, 1600, 720).map { it.copy(opacity = 0f) }
        val panel = InputSurfaceView(context)
        panel.updateStyle(InputSurfaceStyle(), PadKit.forOverlay(context, stock))
        panel.updateCustomLayout(keys)
        panel.measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 1600, 720)
        fun shape(items: List<InputSurfaceElement>): (Float, Float) -> Boolean {
            val path = android.graphics.Path()
            panel.controlContour(items, path)
            val region = android.graphics.Region()
            assertTrue(region.setPath(path, android.graphics.Region(0, 0, 1600, 720)))
            val box = region.bounds
            return { x, y -> region.contains(box.left + (box.width() * x).toInt(), box.top + (box.height() * y).toInt()) }
        }
        val cross = shape(keys.filter { it.dpadPiece })
        assertTrue(cross(.5f, .1f) && cross(.1f, .5f) && !cross(.22f, .22f))
        val stick = shape(keys.filter { it.id == "legacy:ls" })
        assertTrue(stick(.5f, .5f) && !stick(.1f, .1f))
        val shoulder = shape(keys.filter { it.id == "legacy:lt" })
        assertTrue(!shoulder(.05f, .12f) && shoulder(.9f, .12f))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun glassFollowsTheSelectedShapeAndKeepsTheLabelColor() {
        val button = InputSurfaceElement(InputControl.A, .2f, .2f, .3f, .1f, id = "jump", name = "Jump",
            buttonStyle = InputButtonStyle.GLASS, labelStyle = InputLabelStyle(color = Color.RED))
        fun render(shape: InputButtonShape): Bitmap {
            val element = button.copy(buttonShape = shape)
            val panel = InputSurfaceView(RuntimeEnvironment.getApplication(), customLayout = listOf(element))
            val view = requireNotNull(panel.findViewWithTag<View>(element))
            view.layout(0, 0, 240, 96)
            return Bitmap.createBitmap(240, 96, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val wide = render(InputButtonShape.RECTANGLE)
        val round = render(InputButtonShape.CIRCLE)
        assertTrue(Color.alpha(wide.getPixel(24, 48)) > 0)
        assertEquals(0, Color.alpha(round.getPixel(24, 48)))
        assertTrue(Color.red(wide.getPixel(24, 16)) > Color.red(wide.getPixel(24, 80)))
        for (bitmap in listOf(wide, round)) {
            assertTrue((20 until 76).any { y -> (84 until 156).any { x -> bitmap.getPixel(x, y) == Color.RED } })
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun imageBackgroundFollowsTheShapeBehindTheTextAndTheIndependentBorder() {
        val context = RuntimeEnvironment.getApplication()
        val file = requireNotNull(InputButtonImages.file(context, "crop.png"))
        file.parentFile?.mkdirs()
        val source = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        Canvas(source).drawRect(0f, 0f, 28f, 60f, android.graphics.Paint().apply { color = Color.YELLOW })
        file.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }
        source.recycle()
        fun render(width: Int): Bitmap {
            val button = InputSurfaceElement(InputControl.A, .1f, .1f, .2f, .2f, id = "photo", name = "A",
                buttonShape = InputButtonShape.CIRCLE, buttonStyle = InputButtonStyle.GLASS,
                decoration = InputDecoration(file.name, Color.GREEN, width), labelStyle = InputLabelStyle(color = Color.BLUE))
            val panel = InputSurfaceView(context, customLayout = listOf(button))
            val view = requireNotNull(panel.findViewWithTag<View>(button))
            view.layout(0, 0, 200, 200)
            return Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val bordered = render(4)
        val plain = render(0)
        for (image in listOf(bordered, plain)) {
            assertEquals(0, Color.alpha(image.getPixel(12, 12)))
            assertEquals(Color.RED, image.getPixel(30, 100))
            assertTrue((55..145).any { y -> (60..140).any { x -> image.getPixel(x, y) == Color.BLUE } })
        }
        assertTrue((0..20).any { bordered.getPixel(it, 100) == Color.GREEN })
        assertTrue((0..20).none { plain.getPixel(it, 100) == Color.GREEN })
        bordered.recycle()
        plain.recycle()
    }

    @Test fun accessibilityNamesFollowTheArtworkAndKeepCustomLabels() {
        val buttons = listOf(InputControl.A, InputControl.B, InputControl.X, InputControl.Y).map {
            InputSurfaceElement(it, .2f, .2f, .2f, .2f)
        }
        val custom = InputSurfaceElement(InputControl.LB, .5f, .5f, .2f, .2f, name = "Jump")
        val panel = InputSurfaceView(RuntimeEnvironment.getApplication(), customLayout = buttons + custom)
        val views = (buttons + custom).map { requireNotNull(panel.findViewWithTag<View>(it)) }
        fun labels() = views.map { it.contentDescription.toString() }

        assertEquals(listOf("A", "B", "X", "Y", "Jump"), labels())
        panel.updateStyle(InputSurfaceStyle(), PadKit.SWITCH_PRO)
        assertEquals(listOf("B", "A", "Y", "X", "Jump"), labels())
        panel.updateStyle(InputSurfaceStyle(), PadKit.DUALSENSE)
        assertEquals(listOf("Cross", "Circle", "Square", "Triangle", "Jump"), labels())
        panel.updateStyle(InputSurfaceStyle())
        assertEquals(listOf("A", "B", "X", "Y", "Jump"), labels())
    }

    @Test fun customControlsReleaseOnDetachAndWorkWhenTheSameViewReturns() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val events = mutableListOf<Boolean>()
        val bridge = PadBridge(activity.cacheDir)
        val router = InputRouter(object : InputOutput {
            override fun key(code: Int, down: Boolean) { events += down }
            override fun button(code: Int, down: Boolean) {}
            override fun pointer(dx: Float, dy: Float) {}
            override fun scroll(steps: Int) {}
            override fun command(command: InputCommand) {}
            override fun requestMotion() {}
        })
        bridge.setInputRouter(router)
        bridge.setInputProfile(InputProfile("test", elements = mapOf(InputRole.SECONDARY to mapOf("one" to InputAction.Keys(listOf(57))))))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val panel = InputSurfaceView(activity, bridge,
            listOf(InputSurfaceElement(InputControl.A, .2f, .2f, .2f, .2f, "one")))
        try {
            repeat(2) {
                root.addView(panel)
                panel.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
                panel.layout(0, 0, 600, 600)
                val down = MotionEvent.obtain(0, 1, MotionEvent.ACTION_DOWN, 150f, 150f, 0)
                try { assertTrue(panel.dispatchTouchEvent(down)) } finally { down.recycle() }
                assertEquals(true, events.last())
                root.removeView(panel)
                assertEquals(false, events.last())
            }
            assertEquals(listOf(true, false, true, false), events)
        } finally { root.removeAllViews(); bridge.stop(); controller.pause().stop().destroy() }
    }

    @Test fun keyedDirectionsAreLabelledWithTheirKeysAndOtherActionsAreNot() {
        val context = RuntimeEnvironment.getApplication()
        val wasd = InputAction.Directions(17, 32, 31, 30, listOf(18, 0, 0, 16))
        assertEquals(listOf((0f to -1f) to "W", (1f to 0f) to "D", (0f to 1f) to "S", (-1f to 0f) to "A"),
            InputSurfaceView.directionLabels(context, wasd, cardinalOnly = true))
        assertEquals(listOf("W", "D", "S", "A", "E", "Q"), InputSurfaceView.directionLabels(context, wasd, cardinalOnly = false).map { it.second })
        assertEquals(listOf("W", "A"), InputSurfaceView.directionLabels(context, InputAction.Directions(17, 0, 0, 30), cardinalOnly = false).map { it.second })
        assertTrue(InputSurfaceView.directionLabels(context, null, cardinalOnly = false).isEmpty())
    }

    @Test fun takesTouchAtMatchesWhatATouchDoes() {
        val directory = Files.createTempDirectory("deck-panel").toFile()
        try {
            SessionState.deckPad = false
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            for (pad in listOf(null, PadBridge(directory))) for (portraitDock in listOf(false, true)) for (layout in InputStockLayouts.layouts()) {
                val name = "pad=${pad != null} portraitDock=$portraitDock"
                val panel = InputSurfaceView(activity, pad, layout.elements)
                activity.setContentView(panel)
                val (w, h) = if (portraitDock) 720 to 1000 else 1200 to 480
                panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                panel.layout(0, 0, w, h)
                var taken = 0
                var missed = 0
                for (x in 0 until w step w / 40) for (y in 0 until h step h / 24) {
                    val expected = panel.takesTouchAt(x.toFloat(), y.toFloat())
                    val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
                    assertEquals("$name ($x, $y)", expected, panel.dispatchTouchEvent(down))
                    down.recycle()
                    MotionEvent.obtain(0L, 1L, MotionEvent.ACTION_CANCEL, x.toFloat(), y.toFloat(), 0).also { panel.dispatchTouchEvent(it); it.recycle() }
                    if (expected) taken++ else missed++
                }
                assertTrue("$name: some points land on controls", taken > 0)
                assertTrue("$name: some points land between them", missed > 0)
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
