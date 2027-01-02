package com.droiddeck.launcher.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal fun InputSurfaceEditorView.applyLeftCutout() {
    val cutout = android.view.DisplayCutout(android.graphics.Insets.of(60, 0, 0, 0),
        android.graphics.Rect(0, 120, 60, 185), null, null, null)
    val insets = android.view.WindowInsets.Builder().setDisplayCutout(cutout).build()
    assertEquals(60, OnScreenLayout.safeInsets(insets, false).left)
    setOnApplyWindowInsetsListener { _, _ -> onApplyWindowInsets(insets) }
    dispatchApplyWindowInsets(insets)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w900dp-h450dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InputEditorToolsTest {
    @get:Rule val ui = createRobolectricComposeRule()
    private val context get() = RuntimeEnvironment.getApplication()
    private val a = InputSurfaceElement(InputControl.A, .05f, .24f, .15f, .2f, "jump", name = "Jump",
        buttonStyle = InputButtonStyle.GLASS, backgroundColor = 0xff225599.toInt(), labelStyle = InputLabelStyle(130, italic = true))
    private val b = InputSurfaceElement(InputControl.A, .78f, .48f, .1f, .2f, "run", name = "Run", toggle = true)
    private val c = InputSurfaceElement(InputControl.A, .06f, .68f, .1f, .2f, "aim", name = "Aim")
    private val items = listOf(a, b, c)
    private val bindings = SavedInputBindings("tools-bindings", "Tools", false, "tools",
        elements = mapOf(a.id to InputAction.Native(InputControl.A), b.id to InputAction.Keys(listOf(42, 17)), c.id to InputAction.MouseButton(272)))

    @Before fun reset() {
        for (name in listOf("input-profiles", "input-surfaces", "controller"))
            context.getSharedPreferences(name, 0).edit().clear().commit()
    }

    private fun open(controls: List<InputSurfaceElement> = items, initial: String? = null) {
        val layout = SavedInputLayout("tools", "Tools", controls, aspect = 2f)
        InputLibraries.update(context) { it.withLayout(layout).withPreset(bindings) }
        ui.setContent { DroidDeckTheme {
            InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY, layoutId = layout.id,
                bindingsId = bindings.id, initialSelection = initial)
        } }
    }

    private fun editor() = generateSequence(android.view.inspector.WindowInspector.getGlobalWindowViews().toList()) { views ->
        views.filterIsInstance<ViewGroup>().flatMap { g -> (0 until g.childCount).map(g::getChildAt) }.ifEmpty { null }
    }.flatten().filterIsInstance<InputSurfaceEditorView>().first()

    private fun shown() = ui.runOnIdle { editor().rendered() }
    private fun saved() = InputLibraries.read(context).layouts.single { it.id == "tools" }.elements
    private fun tag(name: String) = ui.onNodeWithTag("input-$name")
    private fun click(name: String) = tag(name).performClick()
    private fun text(id: Int) = ui.onNodeWithText(context.getString(id))
    private fun progress(name: String, value: Float) = ui.onNodeWithTag(name).performScrollTo()
        .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }

    @Test fun borderPreviewRevealsOnlyTheDraftTargetAndCancelAndUndoRestoreIt() {
        val original = a.copy(opacity = 0f, decoration = InputDecoration(strokeDp = 3))
        open(listOf(original, b, c), initial = a.id)
        click("editor-appearance")
        fun preview() = ui.runOnIdle { (editor().getChildAt(0) as InputSurfaceView).shownElements }
        fun pick() {
            ui.onNodeWithContentDescription(context.getString(R.string.editor_stroke)).performScrollTo().performClick()
            tag("palette").assertIsDisplayed()
            fun adjust(label: Int, value: Float) = ui.onNodeWithContentDescription(context.getString(label))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
            adjust(R.string.theme_color_hue, 120f)
            adjust(R.string.theme_color_saturation, 100f)
            adjust(R.string.theme_color_brightness, 100f)
            assertEquals(android.graphics.Color.GREEN, preview().first().decoration.strokeColor)
            assertTrue(preview().first().opacity > 0f)
            assertEquals(shown().drop(1), preview().drop(1))
            assertNull(shown().first().decoration.strokeColor)
        }
        val before = shown()
        pick()
        text(R.string.common_cancel).performClick()
        assertEquals(before, preview())
        tag("editor-undo").assertIsNotEnabled()
        pick()
        text(R.string.common_ok).performClick()
        assertEquals(android.graphics.Color.GREEN, shown().first().decoration.strokeColor)
        assertEquals(0f, shown().first().opacity, 0f)
        click("editor-undo")
        assertEquals(before, shown())
    }

    @Test fun strokeWidthAndTurboSettingsSurviveSavingTogether() {
        open(initial = a.id)
        click("editor-appearance")
        progress("input-stroke-width", 4f)
        click("editor-more")
        ui.onNodeWithTag("setting-element-turbo").performScrollTo().performClick()
        progress("input-turbo-rate", 17f)
        progress("input-turbo-count", 3f)
        click("editor-done")
        ui.runOnIdle {
            val key = saved().first()
            assertEquals(4, key.decoration.strokeDp)
            assertTrue(key.turbo)
            assertEquals(TurboSettings(17, 3), key.turboSettings)
        }
    }

    @Test fun doubleTapEditsTurboInPlaceAndEachConfirmationCanBeUndone() {
        open(listOf(a.copy(turbo = true), b, c), initial = a.id)
        click("editor-more")
        fun edit(key: String) {
            tag("turbo-$key-value").performScrollTo().performTouchInput { doubleClick() }
            tag("turbo-$key-input").assertIsFocused()
        }
        tag("turbo-rate-value").performScrollTo().performTouchInput { click() }
        tag("turbo-rate-input").assertDoesNotExist()
        edit("rate")
        tag("turbo-rate-input").performTextReplacement("18")
        assertEquals(TurboSettings.DEFAULT, shown().first().turboSettings)
        tag("turbo-rate-input").performImeAction()
        tag("turbo-rate-value").assertTextEquals("18")
        edit("rate")
        tag("turbo-rate-input").performTextReplacement("30")
        click("turbo-rate-apply")
        assertEquals(30, shown().first().turboSettings.rate)
        click("editor-undo")
        assertEquals(18, shown().first().turboSettings.rate)
        tag("turbo-count-value").assertTextEquals("∞")
        edit("count")
        tag("turbo-count-input").assertTextEquals("0").performTextReplacement("60")
        click("turbo-count-apply")
        assertEquals(TurboSettings(18, 60), shown().first().turboSettings)
        edit("count")
        tag("turbo-count-input").performTextReplacement("0")
        tag("turbo-count-input").performImeAction()
        tag("turbo-count-value").assertTextEquals("∞")
        click("editor-undo")
        click("editor-done")
        ui.runOnIdle { assertEquals(TurboSettings(18, 60), saved().first().turboSettings) }
    }

    @Test fun invalidOrCancelledTurboInputDoesNotChangeTheDraftAndDoneCommitsFocusedDigits() {
        open(listOf(a.copy(turbo = true), b, c), initial = a.id)
        click("editor-more")
        tag("turbo-rate-value").performScrollTo().performSemanticsAction(SemanticsActions.OnClick) { it() }
        tag("turbo-rate-input").assertIsFocused()
        for (invalid in listOf("", "0", "31")) {
            tag("turbo-rate-input").performTextReplacement(invalid)
            tag("turbo-rate-apply").assertIsNotEnabled()
        }
        tag("turbo-rate-input").performTextReplacement("22")
        tag("turbo-rate-cancel").performSemanticsAction(SemanticsActions.RequestFocus)
        tag("editor-undo").assertIsNotEnabled()
        click("turbo-rate-cancel")
        tag("editor-undo").assertIsNotEnabled()
        tag("turbo-rate-value").assertTextEquals("10")
        progress("input-turbo-rate", 16f)
        tag("turbo-count-value").performScrollTo().performTouchInput { doubleClick() }
        tag("turbo-count-input").performTextReplacement("61")
        tag("turbo-count-apply").assertIsNotEnabled()
        tag("turbo-count-input").performTextReplacement("7")
        click("editor-done")
        ui.runOnIdle { assertEquals(TurboSettings(16, 7), saved().first().turboSettings) }
    }

    @Test fun styleResetIsOneUndoAndDoesNotChangeTheMappingOrPositions() {
        open(listOf(a.copy(opacity = .1f, decoration = InputDecoration("paper.png", -1, 4)), b, c))
        val before = shown()
        click("editor-tools")
        click("reset")
        text(R.string.editor_reset_style).performClick()
        val reset = shown().first()
        assertEquals(before.first().copy(opacity = 1f, backgroundColor = null, decoration = InputDecoration.DEFAULT,
            labelStyle = InputLabelStyle.DEFAULT, buttonShape = InputButtonShape.ROUNDED), reset)
        assertTrue(shown()[1].toggle)
        text(R.string.input_editor_undo).performClick()
        assertEquals(before, shown())
        text(R.string.input_editor_done).performClick()
        ui.runOnIdle { assertEquals(bindings.elements, InputLibraries.read(context).preset(bindings.id).elements) }
    }

    @Test fun resetBothRestoresStockGeometryAndStyleWithoutDroppingCustomControlsOrTurbo() {
        val moved = a.copy(x = .32f, opacity = 0f, turbo = true, turboSettings = TurboSettings(15, 4),
            decoration = InputDecoration("stars.png", -1, 3))
        val layout = SavedInputLayout("tools", "Tools", listOf(moved, b), aspect = 2f)
        val draft = SurfaceDraft(layout, bindings, listOf(a))
        draft.resetControls(context, positions = true, styles = true)
        assertEquals(a.copy(turbo = true, turboSettings = moved.turboSettings), draft.elements.first())
        assertEquals(b.id, draft.elements.last().id)
        assertTrue(draft.elements.last().toggle)
        assertEquals(bindings.elements, draft.actions)
        draft.undo()
        assertEquals(layout.elements, draft.elements)
        assertTrue(draft.history.isEmpty())
        draft.resetControls(context, positions = true, styles = false)
        assertEquals(moved.copy(x = a.x), draft.elements.first())
    }

    @Test fun toolsStoreSeparateNotchAndMarginOverrides() {
        open()
        click("editor-tools")
        ui.onNodeWithTag("setting-editor-cutout").assertDoesNotExist()
        ui.runOnIdle { editor().applyLeftCutout() }
        ui.onNodeWithTag("setting-editor-cutout").assertExists()
        tag("edge-left").performScrollTo().performClick()
        progress("input-safe-margin", 12f)
        ui.onNodeWithTag("setting-editor-cutout").performScrollTo().performClick()
        tag("edge-bottom").performScrollTo().performClick()
        ui.onNodeWithTag("setting-editor-cutout").assertDoesNotExist()
        progress("input-safe-margin", 5f)
        text(R.string.input_editor_done).performScrollTo().performClick()
        ui.runOnIdle {
            val area = InputLibraries.read(context).layouts.single { it.id == "tools" }.safeArea
            assertEquals(InputSafeArea().withMargin(SafeEdge.LEFT, 12).withMargin(SafeEdge.BOTTOM, 5)
                .withCutout(SafeEdge.LEFT, false), area)
        }
    }

    @Test fun compactToolsReverseMidFlightAndFitTheVisibleActions() {
        open()
        fun panel() = tag("tools-panel").fetchSemanticsNode().boundsInRoot
        val start = panel()
        assertTrue(start.width in 180f..245f)
        ui.onNodeWithTag("input-tools-title", useUnmergedTree = true).assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        click("editor-tools")
        ui.mainClock.advanceTimeBy(96)
        val midway = panel()
        assertTrue(midway.width > start.width && midway.height > start.height)
        assertEquals(start.center.x, midway.center.x, 1f)
        click("editor-tools")
        ui.mainClock.advanceTimeBy(700)
        ui.mainClock.autoAdvance = true
        assertEquals(start, panel())
        click("editor-tools")
        tag("safe-margin").performScrollTo().assertIsDisplayed()
        assertTrue(panel().width > midway.width)
        click("editor-tools")
        assertEquals(start, panel())
    }

    @Test fun croppingIsReversibleAndClearingRestoresTheUnderlyingIcon() {
        val file = InputButtonImages.file(context, "editor-crop.png")!!
        file.parentFile!!.mkdirs()
        val bitmap = android.graphics.Bitmap.createBitmap(180, 90, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val start = a.copy(image = file.name, icon = InputButtonIcons.MENU, decoration = InputDecoration(file.name))
        open(listOf(start, b, c), initial = a.id)
        tag("editor-image").assertDoesNotExist()
        click("editor-text")
        tag("background-image").assertDoesNotExist()
        tag("foreground-crop").performScrollTo().performClick()
        progress("input-crop-zoom", 210f)
        tag("crop-preview").performTouchInput { swipe(center, percentOffset(.64f, .58f)) }
        click("crop-apply")
        val first = shown().first().imageCrop!!
        assertEquals(2.1f, first.zoom, .001f)
        assertTrue(first.toString(), first.x > 0f && first.y > 0f)
        click("foreground-crop")
        click("crop-reset")
        click("crop-cancel")
        assertEquals(first, shown().first().imageCrop)
        click("editor-appearance")
        tag("foreground-image").assertDoesNotExist()
        tag("background-crop").performScrollTo().performClick()
        progress("input-crop-zoom", 175f)
        click("crop-apply")
        assertEquals(1.75f, shown().first().decoration.crop.zoom, .001f)
        click("editor-undo")
        assertEquals(start.decoration, shown().first().decoration)
        assertEquals(first, shown().first().imageCrop)
        click("editor-text")
        tag("foreground-reset").performScrollTo().performClick()
        val cleared = shown().first()
        assertEquals("", cleared.image)
        assertNull(cleared.imageCrop)
        assertEquals(InputButtonIcons.MENU, cleared.icon)
        click("editor-undo")
        click("editor-done")
        ui.runOnIdle { assertEquals(start.copy(imageCrop = first), saved().first()) }
    }

    @Test fun circleLocksInPixelsAndManualLockTracksANonSquareRatio() {
        open(initial = a.id)
        click("editor-appearance")
        click("lock")
        progress("input-editor-scale", 130f)
        val wide = shown().first()
        assertEquals(1.5f, wide.width * 2 / wide.height, .001f)
        tag("lock").performScrollTo().performClick()
        ui.onNodeWithTag("setting-element-shape").performScrollTo().performClick()
        text(R.string.input_shape_circle).performClick()
        val round = shown().first()
        assertEquals(round.height, round.width * 2, .001f)
        assertEquals(wide.x + wide.width / 2, round.x + round.width / 2, .001f)
        assertEquals(wide.y + wide.height / 2, round.y + round.height / 2, .001f)
        tag("lock").assertIsNotEnabled()
        click("editor-done")
        ui.runOnIdle { assertEquals(1f, saved().first().lockedAspect) }
    }

    @Test fun aCopiedStyleCanBePastedTwiceAndEachPasteIsOneUndo() {
        open(initial = a.id)
        click("editor-appearance")
        tag("style-paste").assertIsNotEnabled()
        click("style-copy")
        for (target in listOf(b, c)) {
            ui.runOnIdle { editor().onSelect(target.id) }
            click("editor-appearance")
            click("style-paste")
            val styled = shown().single { it.id == target.id }
            assertEquals(a.labelStyle, styled.labelStyle)
            assertEquals(a.backgroundColor, styled.backgroundColor)
            assertEquals(target.name, styled.name)
            assertEquals(target.width, styled.width, .001f)
            assertEquals(target.toggle, styled.toggle)
        }
        click("editor-undo")
        assertEquals(c.labelStyle, shown().last().labelStyle)
        click("editor-done")
        ui.runOnIdle {
            assertEquals(a.labelStyle, saved()[1].labelStyle)
            assertEquals(bindings.elements, InputLibraries.read(context).preset(bindings.id).elements)
        }
    }

    @Test fun longPressTogglesSelectionAndBatchesCanBeUndoneOrDiscarded() {
        open()
        val canvas = tag("layout-canvas")
        canvas.performTouchInput { down(percentOffset(.125f, .34f)) }
        ui.runOnIdle {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout() + 20L))
        }
        canvas.performTouchInput { up() }
        tag("multi-close").assertIsDisplayed()
        canvas.performTouchInput { click(percentOffset(.83f, .58f)) }
        ui.runOnIdle { assertEquals(setOf(a.id, b.id), editor().multiple) }
        canvas.performTouchInput { click(percentOffset(.83f, .58f)) }
        ui.runOnIdle { assertEquals(setOf(a.id), editor().multiple) }
        click("select-all")
        val before = shown()
        click("arrange-left")
        assertTrue(shown().all { kotlin.math.abs(it.x - .05f) < .001f })
        click("batch-undo")
        assertEquals(before, shown())
        click("batch-duplicate")
        assertEquals(6, shown().size)
        click("batch-delete")
        assertEquals(3, shown().size)
        click("batch-undo")
        assertEquals(6, shown().size)
        click("select-none")
        tag("batch-delete").assertDoesNotExist()
        click("multi-close")
        text(R.string.common_cancel).performScrollTo().performClick()
        text(R.string.common_ok).performClick()
        ui.runOnIdle { assertEquals(items, saved()) }
    }

    @Test @Config(qualifiers = "ja-w640dp-h320dp-land-xhdpi")
    fun compactToolbarLeavesAllFourFaceButtonsReachable() {
        ui.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY) } }
        click("multi")
        val ids = setOf("legacy:a", "legacy:b", "legacy:x", "legacy:y")
        for (id in ids) {
            val button = shown().single { it.id == id }
            tag("layout-canvas").performTouchInput {
                click(percentOffset(button.x + button.width / 2, button.y + button.height / 2))
            }
        }
        ui.runOnIdle { assertEquals(ids, editor().multiple) }
    }

    @Test fun mixedSelectionOnlyChangesThePropertyEditedAndSupportsBulkPaste() {
        open(listOf(a, b.copy(opacity = .5f), c), initial = a.id)
        click("editor-appearance")
        click("style-copy")
        text(R.string.common_close).performClick()
        click("multi")
        click("select-all")
        tag("batch-opacity").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            context.getString(R.string.editor_mixed)))
        val before = shown()
        progress("input-batch-opacity", 30f)
        progress("input-batch-opacity", 0f)
        assertEquals(before.map { it.copy(opacity = 0f) }, shown())
        click("batch-undo")
        assertEquals(before, shown())
        click("style-paste")
        assertTrue(shown().all { it.labelStyle == a.labelStyle })
        click("batch-undo")
        assertEquals(before, shown())
        progress("input-batch-size", 80f)
        val scaled = shown()
        assertEquals((before[1].x - before[0].x) * .8f, scaled[1].x - scaled[0].x, .002f)
        click("batch-undo")
        assertEquals(before, shown())
    }

    @Test fun overlappingInvisibleButtonsAreIndividuallyReachableAndRestorable() {
        open(listOf(a.copy(opacity = 0f), b.copy(x = a.x, y = a.y, opacity = 0f), c))
        click("find")
        click("restore-jump")
        assertEquals(listOf(1f, 0f, 1f), shown().map { it.opacity })
        click("locate-run")
        ui.runOnIdle { assertEquals(b.id, editor().selected) }
        click("editor-appearance")
        progress("setting-element-opacity", 80f)
        text(R.string.common_close).performClick()
        tag("find").assertDoesNotExist()
        click("editor-tools")
        text(R.string.input_editor_done).performClick()
        ui.runOnIdle { assertEquals(listOf(1f, .8f, 1f), saved().map { it.opacity }) }
    }

    @Test fun testModePreservesUnsavedChangesAndRestoresThePropertyPage() {
        open(initial = b.id)
        click("editor-appearance")
        progress("setting-element-opacity", 0f)
        click("test")
        val first = tag("test-surface")
        first.performTouchInput { down(percentOffset(.125f, .34f)) }
        ui.onNodeWithText("A  " + context.getString(R.string.editor_pressed)).assertIsDisplayed()
        first.performTouchInput { up(); click(percentOffset(.04f, .06f)) }
        tag("test-surface").performTouchInput { click(percentOffset(.83f, .58f)) }
        tag("test-events").assertIsDisplayed()
        click("test-feedback")
        tag("test-events").assertDoesNotExist()
        click("test-stop")
        tag("editor-appearance").assertIsSelected()
        assertEquals(0f, shown()[1].opacity, 0f)
        ui.runOnIdle { assertEquals(items, saved()); assertEquals(b.id, editor().selected) }
        click("test")
        tag("test-events").assertDoesNotExist()
        click("test-stop")
        click("editor-undo")
        assertEquals(1f, shown()[1].opacity, 0f)
    }
}
