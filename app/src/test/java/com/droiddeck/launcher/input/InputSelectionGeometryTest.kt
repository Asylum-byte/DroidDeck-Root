package com.droiddeck.launcher.input

import org.junit.Assert.*
import org.junit.Test

class InputSelectionGeometryTest {
    private val a = InputSurfaceElement(InputControl.A, .1f, .2f, .2f, .16f, "a")
    private val b = InputSurfaceElement(InputControl.B, .44f, .46f, .1f, .2f, "b")
    private val c = InputSurfaceElement(InputControl.X, .75f, .72f, .13f, .1f, "c")
    private val items = listOf(a, b, c)

    @Test fun circleKeepsItsCentreAndPixelDiameterOnWideDisplays() {
        for (aspect in listOf(16f / 9, 20f / 9, 21f / 9, 4f / 3)) {
            val placed = a.copy(buttonShape = InputButtonShape.CIRCLE).fitAspect(aspect)
            assertEquals(placed.width * aspect, placed.height, .00001f)
            assertEquals(.2f, placed.x + placed.width / 2, .00001f)
            assertEquals(.28f, placed.y + placed.height / 2, .00001f)
        }
    }

    @Test fun groupGrowsAsOneUpToTheFirstSafeEdgeFromEveryCorner() {
        val area = EditorArea(.08f, .12f, .94f, .91f)
        for (corner in listOf(5, 6, 9, 10)) {
            val box = items.fitScale(3f, area, corner)
            val result = items.inFrame(box)
            val scale = result[0].width / a.width
            assertTrue(scale > 1f)
            assertEquals((b.x - a.x) * scale, result[1].x - result[0].x, .00001f)
            assertEquals((c.y - a.y) * scale, result[2].y - result[0].y, .00001f)
            assertEquals(c.height * scale, result[2].height, .00001f)
            assertTrue(box.x >= .07999f && box.x + box.width <= .94001f)
            assertTrue(box.y >= .11999f && box.y + box.height <= .91001f)
            if (corner and 1 != 0) assertEquals(.88f, box.x + box.width, .00001f)
            else assertEquals(.1f, box.x, .00001f)
            if (corner and 4 != 0) assertEquals(.82f, box.y + box.height, .00001f)
            else assertEquals(.2f, box.y, .00001f)
        }
    }

    @Test fun alignmentAndEvenGapsUseEdgesOfUnequalControlsWithoutReordering() {
        val list = listOf(c, a, b)
        for (mode in Arrange.entries) {
            val placed = list.arranged(mode)
            assertEquals(list.map { it.id }, placed.map { it.id })
            assertEquals(list.map { it.width }, placed.map { it.width })
            val middle = placed.last()
            when (mode) {
                Arrange.LEFT -> assertEquals(.1f, middle.x, .00001f)
                Arrange.CENTER_X -> assertEquals(.49f, middle.x + middle.width / 2, .00001f)
                Arrange.RIGHT -> assertEquals(.88f, middle.x + middle.width, .00001f)
                Arrange.TOP -> assertEquals(.2f, middle.y, .00001f)
                Arrange.CENTER_Y -> assertEquals(.51f, middle.y + middle.height / 2, .00001f)
                Arrange.BOTTOM -> assertEquals(.82f, middle.y + middle.height, .00001f)
                Arrange.SPACE_X -> assertEquals(.475f, middle.x, .00001f)
                Arrange.SPACE_Y -> assertEquals(.44f, middle.y, .00001f)
            }
        }
    }

    @Test fun applyingAStyleNeverTransfersIdentityOrBehaviour() {
        val ink = InputLabelStyle(150, bold = false, italic = true, color = 0xffbb77ff.toInt())
        val decoration = InputDecoration("paper.png", 0xff55aa77.toInt(), 3)
        val style = ControlAppearance(a.copy(buttonShape = InputButtonShape.PILL, buttonStyle = InputButtonStyle.OUTLINE,
            labelStyle = ink, opacity = 0f, backgroundColor = 0xff4422aa.toInt(), toggle = true, turbo = true,
            name = "Other", hapticAmplitude = 160, decoration = decoration, turboSettings = TurboSettings(20, 3)))
        val button = b.copy(name = "Run", hapticAmplitude = 50, lockedAspect = 1.5f)
        assertEquals(button.copy(buttonShape = InputButtonShape.PILL, buttonStyle = InputButtonStyle.OUTLINE,
            backgroundColor = 0xff4422aa.toInt(), labelStyle = ink, opacity = 0f, decoration = decoration), style.applyTo(button, 2f, EditorArea()))
        val stick = c.copy(kind = InputElementKind.STICK, control = InputControl.RS)
        assertEquals(stick.copy(backgroundColor = 0xff4422aa.toInt(), opacity = 0f, decoration = decoration), style.applyTo(stick, 2f, EditorArea()))
        val pad = c.copy(kind = InputElementKind.TRACKPAD, control = InputControl.LEFT_PAD)
        assertEquals(pad.copy(opacity = 0f), style.applyTo(pad, 2f, EditorArea()))
    }
}
