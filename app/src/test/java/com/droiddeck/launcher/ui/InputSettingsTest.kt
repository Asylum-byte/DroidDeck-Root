package com.droiddeck.launcher.ui

import android.content.Context
import android.app.Presentation
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import com.droiddeck.launcher.input.*
import com.droiddeck.launcher.R
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.session.SessionService
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1000dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InputSettingsTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private val context get() = RuntimeEnvironment.getApplication()
    @Before fun reset() {
        context.getSharedPreferences("input-profiles", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("input-surfaces", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("controller", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun cornerTapSharesTheInGamePreferenceWhileSettingsAreOpen() {
        SessionPrefs.setDrawerCornerTap(context, false)
        var changes = 0
        compose.setContent { DroidDeckTheme {
            InputSettingsPage(onBack = {}, onChanged = { changes++ }, embedded = true)
        } }
        val toggle = compose.onNodeWithTag("setting-corner-tap")
        val off = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.widgets_off))
        val on = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.widgets_on))
        toggle.performScrollTo().assert(off).performClick()
        compose.runOnIdle {
            assertTrue(SessionPrefs.drawerCornerTap(context))
            assertEquals(1, changes)
        }
        toggle.assert(on)
        compose.runOnIdle { SessionPrefs.setDrawerCornerTap(context, false) }
        toggle.assert(off)
        compose.runOnIdle { assertEquals(1, changes) }
    }

    @Test fun steamMenuSwipesAreOffUntilTurnedOnInSettings() {
        SessionPrefs.sessionPrefs(context).edit().remove(SessionPrefs.STEAM_MENU_SWIPES).commit()
        var changes = 0
        compose.setContent { DroidDeckTheme {
            InputSettingsPage(onBack = {}, onChanged = { changes++ }, embedded = true)
        } }
        assertFalse(SessionPrefs.steamMenuSwipes(context))
        compose.onNodeWithTag("setting-steam-menu-swipes").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(SessionPrefs.steamMenuSwipes(context))
            assertEquals(1, changes)
        }
        assertEquals(SettingsSection.CONTROLLER,
            SettingsIndex.search(context, "qam").single { it.title == R.string.input_steam_menu_swipes }.section)
    }

    @Test fun aSwipeInFromEachSideOpensItsSteamMenuOnce() {
        var steam = 0
        var quick = 0
        compose.setContent { SteamMenuEdgeSwipes(true, { steam++ }, { quick++ }, {}) }
        val left = compose.onNodeWithTag("steam-menu-edge")
        val right = compose.onNodeWithTag("quick-access-edge")
        left.performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(30.dp.toPx(), 0f)); up() }
        left.performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, 200.dp.toPx())); up() }
        compose.runOnIdle { assertEquals(0 to 0, steam to quick) }
        left.performTouchInput { down(center); repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(20.dp.toPx(), 0f)) } }
        compose.runOnIdle { assertEquals(1 to 0, steam to quick) }
        left.performTouchInput { up() }
        right.performTouchInput { down(center); repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(-20.dp.toPx(), 0f)) }; up() }
        compose.runOnIdle { assertEquals(1 to 1, steam to quick) }
    }

    @Test fun theTopOfEachSideOpensTheDroidDeckMenu() {
        val opened = mutableListOf<String>()
        compose.setContent { SteamMenuEdgeSwipes(true, { opened += "steam" }, { opened += "quick" }, { opened += "drawer" }) }
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for ((drawer, steam) in listOf("drawer-edge-left" to "steam-menu-edge", "drawer-edge-right" to "quick-access-edge")) {
            val top = compose.onNodeWithTag(drawer).fetchSemanticsNode().boundsInRoot
            val rest = compose.onNodeWithTag(steam).fetchSemanticsNode().boundsInRoot
            assertEquals(screen.top, top.top, 1f)
            assertEquals(screen.height / 3, top.height, 1f)
            assertEquals(top.bottom, rest.top, 1f)
            assertEquals(screen.bottom, rest.bottom, 1f)
        }
        compose.onNodeWithTag("drawer-edge-left").performTouchInput { down(center); repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(20.dp.toPx(), 0f)) }; up() }
        compose.onNodeWithTag("drawer-edge-right").performTouchInput { down(center); repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(-20.dp.toPx(), 0f)) }; up() }
        compose.runOnIdle { assertEquals(listOf("drawer", "drawer"), opened) }
    }

    @Config(sdk = [34])
    @Test fun withTheSystemBarsShownBothMenusFitInWhatAndroidGrants() {
        lateinit var view: android.view.View
        compose.setContent {
            view = androidx.compose.ui.platform.LocalView.current
            SteamMenuEdgeSwipes(false, {}, {}, {})
        }
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for ((drawer, steam) in listOf("drawer-edge-left" to "steam-menu-edge", "drawer-edge-right" to "quick-access-edge")) {
            val top = compose.onNodeWithTag(drawer).fetchSemanticsNode().boundsInRoot
            val rest = compose.onNodeWithTag(steam).fetchSemanticsNode().boundsInRoot
            assertEquals(with(compose.density) { 200.dp.toPx() } * STEAM_MENU_EDGE, rest.height, 1f)
            assertEquals(screen.top, top.top, 1f)
            assertEquals(top.bottom, rest.top, 1f)
            assertEquals(screen.bottom, rest.bottom, 1f)
        }
        compose.waitForIdle()
        val sides = view.systemGestureExclusionRects.groupBy { it.left }.values
        assertEquals(2, sides.size)
        for (side in sides) {
            assertEquals(2, side.size)
            assertEquals(with(compose.density) { 200.dp.toPx() }, side.sumOf { it.height() }.toFloat(), 3f)
            assertEquals(screen.height / 6, side.minBy { it.top }.exactCenterY(), 2f)
        }
    }

    @Test fun cornerTapSearchOpensTheControllerRow() {
        val result = SettingsIndex.search(context, "corner tap").single { it.title == R.string.input_corner_tap }
        assertEquals(SettingsSection.CONTROLLER, result.section)
        val label = context.getString(result.title)
        SettingsJump.to(label)
        compose.setContent { DroidDeckTheme { InputSettingsPage(onBack = {}, embedded = true) } }
        compose.onNodeWithText(label).assertIsDisplayed()
        compose.runOnIdle { assertNull(SettingsJump.target) }
    }

    @Test fun controllerSearchResultsOpenTheirRows() {
        val queries = mapOf(
            "virtual buttons" to R.string.touch_edit_layout,
            "layouts export" to R.string.layouts_title,
            "rumble" to R.string.ctrl_rumble,
            "dead zone" to R.string.ctrl_dead_zone,
            "joycon" to R.string.ctrl_joycon_vr,
            "guide button" to R.string.drawer_steam_menu,
            "qam" to R.string.drawer_open_qam,
            "droiddeck menu" to R.string.shortcuts_dd_menu,
            "input lag" to R.string.input_measure,
        )
        compose.setContent { DroidDeckTheme { InputSettingsPage(onBack = {}, embedded = true) } }
        for ((query, title) in queries) {
            val result = SettingsIndex.search(context, query).single { it.title == title && it.place == SettingsPlace.SETTINGS }
            assertEquals(SettingsSection.CONTROLLER, result.section)
            val label = context.getString(result.title)
            compose.runOnIdle { SettingsJump.to(label) }
            compose.onNodeWithText(label).assertIsDisplayed()
            compose.runOnIdle { assertNull(SettingsJump.target) }
        }
    }

    @Test @Config(qualifiers = "nb-rNO-w1000dp-h900dp")
    fun cornerTapIsSearchableByNorwegianCorner() {
        val result = SettingsIndex.search(context, "hjørne").single { it.title == R.string.input_corner_tap }
        assertEquals(SettingsSection.CONTROLLER, result.section)
    }

    @Test fun commandSymbolsAreSelectableForAnyCustomButton() {
        val element = mutableStateOf(InputSurfaceElement(InputControl.A, .1f, .1f, .2f, .2f, name = "Custom button"))
        compose.setContent { DroidDeckTheme {
            androidx.compose.foundation.layout.Column { InputElementProperties(element.value) { element.value = it } }
        } }
        var current = context.getString(R.string.input_button_text)
        for (code in listOf(InputButtonIcons.MENU, InputButtonIcons.KEYBOARD, InputButtonIcons.STEAM, InputButtonIcons.QUICK_ACCESS)) {
            compose.onNodeWithText(current).performClick()
            current = InputButtonIcons.label(context, code)
            compose.onNodeWithText(current).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(code, element.value.icon) }
        }
    }

    @Test fun steamAndDesktopQuickSettingsOpenTheSameInputLibrary() {
        val mode = mutableStateOf(SessionService.MODE_STEAM)
        var opened = 0
        compose.setContent { DroidDeckTheme {
            ModeSheetRows(ModeSettings(mode = mode.value, resolution = "auto", hdr = false, hdrReason = null,
                touchMode = "auto", suspendPolicy = "auto", oscMode = "auto", directAudio = null, mic = null),
                ModeSettingsActions(onResolution = {}, onHdr = {}, onTouch = {}, onSuspendPolicy = {}, onOsc = {},
                    onInputSettings = { opened++ }, onDirectAudio = {}, onMic = {}, onDismiss = {}), SheetTab.CONTROLS)
        } }
        compose.onNodeWithText(context.getString(R.string.ctrl_edit)).performClick()
        compose.runOnIdle { assertEquals(1, opened); mode.value = SessionService.MODE_DESKTOP }
        compose.onNodeWithText(context.getString(R.string.ctrl_edit)).performClick()
        compose.runOnIdle { assertEquals(2, opened) }
    }

    @Test fun quickMenuOnlyPicksAProfileForTheMode() {
        val original = InputLibraries.read(context)
        compose.setContent { DroidDeckTheme {
            androidx.compose.foundation.layout.Column { InputQuickSettings(rememberMenuHost(), desktop = true) }
        } }
        compose.onNodeWithTag("setting-input-part-PHYSICAL").assertDoesNotExist()
        compose.onNodeWithTag("setting-input-profile").performClick()
        compose.onNodeWithText(context.getString(R.string.flow_profile_game), substring = false).performClick()
        compose.runOnIdle {
            val changed = InputLibraries.read(context)
            assertEquals(InputProfile.GAME, changed.activeId(true))
            assertEquals(original.profiles, changed.profiles)
            assertEquals(original.compileActive(false), changed.compileActive(false))
        }
        compose.onNodeWithTag("setting-input-profile").performClick()
        compose.onNodeWithText(context.getString(R.string.flow_default_profile, context.getString(R.string.flow_profile_desktop)), substring = false).performClick()
        compose.runOnIdle {
            val changed = InputLibraries.read(context)
            assertEquals(InputProfiles.AUTO, changed.selection(true).profile)
            assertEquals(InputProfile.DESKTOP, changed.activeId(true))
        }
    }

    @Test fun actionDraftSurvivesRouteAndTypeChanges() {
        var saved: InputAction? = null
        compose.setContent { DroidDeckTheme { InputActionEditor(InputControl.RS, InputAction.Scroll(27f, true), "Right stick", {}, { saved = it }) } }
        compose.onNodeWithText(context.getString(R.string.flow_route_pad), substring = false).performClick()
        compose.onNodeWithText(context.getString(R.string.flow_route_none), substring = false).performClick()
        compose.onNodeWithText(context.getString(R.string.flow_route_keys), substring = false).performClick()
        compose.onNodeWithText(context.getString(R.string.input_scroll_speed, 27)).assertExists()
        compose.onNodeWithTag("setting-action-type").performClick()
        compose.onNodeWithText(context.getString(R.string.input_mouse_click)).performClick()
        compose.onNodeWithTag("setting-action-type").performClick()
        compose.onNodeWithText(context.getString(R.string.input_scroll)).performClick()
        compose.onNodeWithTag("input-action-save").performClick()
        compose.runOnIdle { assertEquals(InputAction.Scroll(27f, true), saved) }
    }

    @Test fun bindingEditorPersistsDisabledWithoutChangingTouchControls() {
        var changed = false
        compose.setContent { DroidDeckTheme { InputSettingsPage({}, { changed = true }) } }
        compose.onNodeWithTag("input-profile-game").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-physical").performScrollTo().performClick()
        compose.onNodeWithTag("input-buttons-pad").assertExists()
        compose.onNodeWithText(context.getString(R.string.flow_route_none), substring = false).performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(changed)
            val profile = InputProfiles.read(context, InputProfile.GAME)
            assertEquals(InputAction.Disabled, profile.action(InputRole.PHYSICAL, InputControl.A))
            assertEquals(InputAction.Native(), profile.action(InputRole.SECONDARY, InputControl.A))
        }
    }

    @Test fun addingCreatesAnUnassignedElementAtTheCanvasCenterWithoutAnotherTouch() {
        var changed = false
        val library = InputLibraries.read(context)
        val layout = library.layout(InputProfile.GAME, InputRole.SECONDARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog(InputProfile.GAME, {}, { changed = true },
            role = InputRole.PRIMARY, layoutId = layout.id, bindingsId = library.profile(InputProfile.GAME).binding(InputRole.SECONDARY)) } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_add)).performClick()
        compose.onNodeWithText(context.getString(R.string.input_element_button), substring = false).performClick()
        compose.onNodeWithTag("input-editor-panel").assertExists()
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.runOnIdle {
            assertTrue(changed)
            val updated = InputLibraries.read(context)
            val added = updated.layout(InputProfile.GAME, InputRole.SECONDARY)!!.elements.single { e -> layout.elements.none { it.id == e.id } }
            assertEquals(InputAction.Disabled, updated.compile(InputProfile.GAME).elementAction(InputRole.SECONDARY, added.id, added.control))
            assertEquals(.5f, added.x + added.width / 2, .01f)
        }
    }

    @Test fun aNewProfileIsIndependentAndDoesNotBecomeActive() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithText(context.getString(R.string.input_new_profile)).performScrollTo().performClick()
        compose.onNodeWithTag("input-name").performTextInput("Minecraft")
        compose.onNodeWithText(context.getString(R.string.gesture_save_changes)).performClick()
        compose.runOnIdle {
            val library = InputLibraries.read(context)
            val created = library.profiles.single { it.name == "Minecraft" }
            for (role in InputRole.entries) assertNotEquals(library.profile(InputProfile.GAME).binding(role), created.binding(role))
            assertNotEquals(library.layout(InputProfile.GAME, InputRole.SECONDARY)!!.id, library.layout(created.id, InputRole.SECONDARY)!!.id)
            assertEquals(InputProfiles.AUTO, library.selected)
        }
    }

    @Test fun theProfileListSaysWhichProfileIsInUse() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-game").performScrollTo()
            .assert(hasText(context.getString(R.string.flow_in_use_game), substring = true))
        compose.onNodeWithTag("input-profile-desktop").performScrollTo()
            .assert(hasText(context.getString(R.string.flow_in_use_desktop), substring = true))
    }

    @Test fun openingAProfileDoesNotActivateItAndBackKeepsItsContext() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-desktop").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-physical").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.flow_route_none), substring = false).performScrollTo().performClick()
        compose.onNodeWithTag("input-buttons-pad").assertExists()
        compose.onNodeWithTag("input-buttons-done").performClick()
        compose.onNodeWithTag("input-part-secondary").assertExists()
        compose.runOnIdle { assertEquals(InputProfiles.AUTO, InputLibraries.read(context).selected) }
    }

    @Test fun profileCreationCanExplicitlyShareOnlyPhysicalControls() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithText(context.getString(R.string.input_new_profile)).performScrollTo().performClick()
        compose.onNodeWithTag("input-name").performTextInput("Shared controls")
        compose.onNodeWithTag("input-share-physical").performClick()
        compose.onNodeWithText(context.getString(R.string.gesture_save_changes)).performClick()
        compose.runOnIdle {
            val library = InputLibraries.read(context)
            val created = library.profiles.single { it.name == "Shared controls" }
            assertEquals(library.profile("game").binding(InputRole.PHYSICAL), created.binding(InputRole.PHYSICAL))
            assertNotEquals(library.profile("game").binding(InputRole.SECONDARY), created.binding(InputRole.SECONDARY))
        }
    }

    @Test fun hidingEditorToolsPreservesPlacedElements() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.SECONDARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.SECONDARY)) } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_add)).performClick()
        compose.onNodeWithText(context.getString(R.string.input_element_button)).performClick()
        compose.onNodeWithTag("input-layout-canvas").performTouchInput { click(center) }
        compose.onNodeWithText(context.getString(R.string.common_close)).performClick()
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_hide_tools)).performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_add)).assertDoesNotExist()
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performClick()
        compose.runOnIdle { assertEquals(layout.elements.size + 1, InputLibraries.read(context).layout("game", InputRole.SECONDARY)!!.elements.size) }
    }

    @Test fun localToolsCanMoveAndExpandWithoutMovingTheCanvas() {
        val library = InputLibraries.read(context)
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = library.layout("game", InputRole.SECONDARY)!!.id, bindingsId = library.profile("game").binding(InputRole.SECONDARY)) } }
        compose.runOnIdle {
            val window = ShadowDialog.getLatestDialog().window!!
            assertEquals(android.view.WindowManager.LayoutParams.MATCH_PARENT, window.attributes.width)
            assertEquals(android.view.WindowManager.LayoutParams.MATCH_PARENT, window.attributes.height)
        }
        val canvas = compose.onNodeWithTag("input-layout-canvas").fetchSemanticsNode().boundsInRoot
        val before = compose.onNodeWithTag("input-editor-tools").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("input-editor-tools").performTouchInput { swipe(center, center + androidx.compose.ui.geometry.Offset(250f, 150f), 500) }
        val after = compose.onNodeWithTag("input-editor-tools").fetchSemanticsNode().boundsInRoot
        assertTrue(after.left > before.left + 100f)
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_add)).assertIsDisplayed()
        assertEquals(canvas, compose.onNodeWithTag("input-layout-canvas").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_add)).assertDoesNotExist()
    }

    @Test fun deckPresetOffersItsRealElementsAndTheCommonEditor() {
        InputLibraries.update(context) { it.useLayout("game", InputRole.SECONDARY, InputLibraries.DECK, shared = true) }
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-game").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-secondary").performScrollTo().performClick()
        compose.onNodeWithTag("input-element-legacy:l4").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("input-binding-a").assertDoesNotExist()
    }

    @Test fun mouseTrackpadPresetIsEditableLikeAnyOtherLayout() {
        InputLibraries.update(context) { it.useLayout("game", InputRole.SECONDARY, InputLibraries.TRACKPAD, shared = true) }
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-game").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-secondary").performScrollTo().performClick()
        compose.onNodeWithTag("input-element-legacy:right-pad").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("input-surface-secondary").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("input-binding-a").assertDoesNotExist()
    }

    @Test fun primaryScreenOffersItsActualElementsAndTheCommonEditor() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-game").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-primary").performScrollTo().performClick()
        compose.onNodeWithTag("input-element-legacy:a").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("input-binding-a").assertDoesNotExist()
        compose.onNodeWithTag("input-surface-primary").performScrollTo().performClick()
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_add)).assertIsDisplayed()
        compose.onNodeWithTag("input-layout-canvas").assertExists()
    }

    @Test fun everyScreenOpensWithItsEditorFirst() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-game").performScrollTo().performClick()
        val tops = listOf("primary", "secondary").map { screen ->
            compose.onNodeWithTag("input-part-$screen").performScrollTo().performClick()
            val top = compose.onNodeWithTag("input-surface-$screen").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            compose.onNodeWithText(context.getString(R.string.mode_back)).performClick()
            top
        }
        assertEquals(tops[1], tops[0])
    }

    @Test fun deviceSettingsAreInlineBelowProfiles() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-more").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.ctrl_dead_zone)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("input-profile-game").performScrollTo().assertIsDisplayed()
    }

    @Test fun migratedPadClicksRemainEditableWithoutChangingMovement() {
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-desktop").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-secondary").performScrollTo().performClick()
        compose.onNodeWithTag("input-click-legacy:right-pad").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.flow_route_none), substring = false).performScrollTo().performClick()
        compose.onNodeWithTag("input-action-save").performClick()
        compose.runOnIdle {
            val library = InputLibraries.read(context)
            val pad = library.layout("desktop", InputRole.SECONDARY)!!.elements.first { it.control == InputControl.RIGHT_PAD }
            val profile = library.compile("desktop")
            assertEquals(InputAction.Disabled, profile.elementClickAction(InputRole.SECONDARY, pad))
            assertEquals(InputAction.Pointer(), profile.elementAction(InputRole.SECONDARY, pad.id, pad.control))
        }
    }

    @Test @Config(sdk = [34]) fun secondarySettingsCanOpenAnActivityDialogAndCloseCleanly() {
        val displayId = ShadowDisplayManager.addDisplay("w640dp-h480dp", ReflectionHelpers.getStaticField<Int>(Display::class.java, "TYPE_EXTERNAL"))
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        shadowOf(display).setFlags(Display.FLAG_PRESENTATION)
        val open = mutableStateOf(true)
        try {
            compose.setContent { DroidDeckTheme {
                val host = androidx.compose.ui.platform.LocalContext.current.findActivity() as androidx.activity.ComponentActivity
                if (open.value) InputDisplayContent(host, display, { open.value = false }) { InputSettingsPage({ open.value = false }) }
            } }
            compose.onNodeWithText(context.getString(R.string.input_new_profile)).performScrollTo().performClick()
            compose.onNodeWithTag("input-name").assertExists()
            compose.runOnIdle {
                assertTrue(ShadowDialog.getShownDialogs().filterIsInstance<Presentation>().any { it.isShowing && it.display.displayId == displayId })
                val dialog = ShadowDialog.getShownDialogs().last { it !is Presentation && it.isShowing }
                assertEquals(Display.DEFAULT_DISPLAY, dialog.window?.decorView?.display?.displayId)
                open.value = false
            }
            compose.runOnIdle { assertTrue(ShadowDialog.getShownDialogs().none { it.isShowing }) }
        } finally { ShadowDisplayManager.removeDisplay(displayId) }
    }

    @Test @Config(sdk = [34]) fun unavailableDisplayDismissesSettingsWithoutCrashing() {
        val displayId = ShadowDisplayManager.addDisplay("w640dp-h480dp", ReflectionHelpers.getStaticField<Int>(Display::class.java, "TYPE_EXTERNAL"))
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        shadowOf(display).setFlags(Display.FLAG_PRESENTATION)
        ShadowDisplayManager.removeDisplay(displayId)
        val open = mutableStateOf(true)
        compose.setContent { DroidDeckTheme {
            val host = androidx.compose.ui.platform.LocalContext.current.findActivity() as androidx.activity.ComponentActivity
            if (open.value) InputDisplayContent(host, display, { open.value = false }) { InputSettingsPage({}) }
        } }
        compose.runOnIdle {
            assertFalse(open.value)
            assertTrue(ShadowDialog.getShownDialogs().none { it.isShowing })
        }
    }

    @Test @Config(sdk = [34]) fun mainEditorOpenedFromSecondarySettingsUsesAnActivityWindow() {
        val displayId = ShadowDisplayManager.addDisplay("w640dp-h480dp", ReflectionHelpers.getStaticField<Int>(Display::class.java, "TYPE_EXTERNAL"))
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        shadowOf(display).setFlags(Display.FLAG_PRESENTATION)
        val open = mutableStateOf(true)
        try {
            compose.setContent { DroidDeckTheme {
                val host = androidx.compose.ui.platform.LocalContext.current.findActivity() as androidx.activity.ComponentActivity
                if (open.value) InputDisplayContent(host, display, { open.value = false }) {
                    InputSurfaceDialog("game", { open.value = false }, {}, role = InputRole.PRIMARY)
                }
            } }
            compose.onNodeWithTag("input-layout-canvas").assertExists()
            compose.runOnIdle {
                assertTrue(ShadowDialog.getShownDialogs().none { it is Presentation && it.display.displayId == Display.DEFAULT_DISPLAY })
                val editor = ShadowDialog.getShownDialogs().last { it !is Presentation && it.isShowing }
                assertEquals(Display.DEFAULT_DISPLAY, editor.window?.decorView?.display?.displayId)
                open.value = false
            }
            compose.runOnIdle { assertTrue(ShadowDialog.getShownDialogs().none { it.isShowing }) }
        } finally { ShadowDisplayManager.removeDisplay(displayId) }
    }

    @Test @Config(sdk = [34]) fun auxiliaryEditorUsesThatDisplayAndSurvivesItsRemoval() {
        val displayId = ShadowDisplayManager.addDisplay("w640dp-h480dp", ReflectionHelpers.getStaticField<Int>(Display::class.java, "TYPE_EXTERNAL"))
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        shadowOf(display).setFlags(Display.FLAG_PRESENTATION)
        assertTrue(SecondScreenDisplays.available(context.getSystemService(DisplayManager::class.java)).any { it.id == displayId })
        val previous = SessionState.secondScreenDisplay
        SessionState.secondScreenDisplay = displayId
        val open = mutableStateOf(true)
        try {
            compose.setContent { DroidDeckTheme { if (open.value) InputSurfaceDialog("game", { open.value = false }, {}) } }
            compose.onNodeWithText(context.getString(R.string.input_editor_remote)).assertExists()
            compose.onAllNodesWithText(context.getString(R.string.input_editor_add)).assertCountEquals(1)
            compose.onNodeWithText(context.getString(R.string.input_hide_tools)).assertDoesNotExist()
            assertEquals(0f, compose.onNodeWithTag("input-layout-canvas").fetchSemanticsNode().boundsInRoot.top, 1f)
            compose.runOnIdle {
                assertTrue(ShadowDialog.getShownDialogs().filterIsInstance<Presentation>().any { it.isShowing && it.display.displayId == displayId })
            }
            compose.onNodeWithTag("input-layout-canvas").performTouchInput { click(percentOffset(.25f, .25f)) }
            compose.onAllNodesWithText(context.getString(R.string.input_properties)).onFirst().performClick()
            compose.onNodeWithTag("input-action-save").assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.flow_route_none), substring = false).performScrollTo().performClick()
            compose.runOnIdle {
                assertTrue(ShadowDialog.getShownDialogs().any { it !is Presentation && it.isShowing && it.window?.decorView?.display?.displayId == Display.DEFAULT_DISPLAY })
                ShadowDisplayManager.removeDisplay(displayId)
            }
            compose.onNodeWithTag("input-action-save").assertIsDisplayed()
            compose.onNodeWithTag("input-action-save").performClick()
            compose.onNodeWithText(context.getString(R.string.input_display_unavailable)).assertExists()
            compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
            compose.runOnIdle {
                assertFalse(open.value)
                assertEquals(InputAction.Disabled, InputProfiles.read(context, "game").elementAction(InputRole.SECONDARY, "legacy:left-pad", InputControl.LEFT_PAD))
            }
        } finally {
            SessionState.secondScreenDisplay = previous
            if (display.isValid) ShadowDisplayManager.removeDisplay(displayId)
        }
    }

    @Test fun elementPropertiesEditOpacityLabelsAndOfferImages() {
        val element = mutableStateOf(InputSurfaceElement(InputControl.A, .1f, .1f, .2f, .2f, "custom", name = "Custom button"))
        val action = mutableStateOf<InputAction?>(null)
        compose.setContent { DroidDeckTheme {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                InputElementProperties(element.value, action.value) { element.value = it }
            }
        } }
        compose.onNodeWithTag("setting-element-opacity").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(60f) }
        compose.runOnIdle { assertEquals(.6f, element.value.opacity, .001f) }
        compose.onNodeWithTag("setting-element-label").performScrollTo().performClick()
        compose.runOnIdle { assertFalse(element.value.showLabel) }
        compose.onNodeWithTag("input-foreground-image").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("input-background-image").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.input_button_text)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.screen_key_image)).assertDoesNotExist()
        compose.runOnIdle { element.value = element.value.copy(icon = InputButtonIcons.MENU) }
        compose.onNodeWithTag("setting-element-label").assertDoesNotExist()
        compose.runOnIdle { element.value = InputSurfaceElement(InputControl.LEFT_PAD, .1f, .1f, .4f, .4f, "pad", InputElementKind.TRACKPAD, "Pad") }
        compose.onNodeWithTag("setting-element-label").assertDoesNotExist()
        compose.onNodeWithTag("setting-element-opacity").assertExists()
        for (kind in listOf(InputElementKind.DPAD, InputElementKind.STICK)) {
            compose.runOnIdle { element.value = InputSurfaceElement(kind.control, .1f, .1f, .4f, .4f, "imported:0", kind, "WASD"); action.value = InputAction.Directions(17, 32, 31, 30) }
            compose.onNodeWithTag("setting-element-label").performScrollTo().performClick()
            compose.runOnIdle { assertFalse(element.value.showLabel); action.value = InputAction.Native() }
            compose.onNodeWithTag("setting-element-label").assertDoesNotExist()
            compose.runOnIdle { action.value = InputAction.Directions(0, 0, 0, 0, listOf(16, 18, 44, 46)) }
            if (kind == InputElementKind.STICK) compose.onNodeWithTag("setting-element-label").assertExists()
            else compose.onNodeWithTag("setting-element-label").assertDoesNotExist()
        }
        compose.runOnIdle { element.value = InputSurfaceElement(InputControl.LS, .1f, .1f, .4f, .4f, "legacy:left-stick", InputElementKind.STICK, "Move") }
        compose.onNodeWithTag("setting-element-label").assertExists()
    }

    @Test fun editorScalesEveryControlAndRestoresStockPositions() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.SECONDARY)!!
        assertEquals(InputLibraries.DECK, layout.id)
        val round = mutableStateOf(0)
        compose.setContent { DroidDeckTheme { androidx.compose.runtime.key(round.value) { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.SECONDARY)) } } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_reset_positions)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("input-editor-scale").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(80f) }
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        val scaled = InputLibraries.read(context).layouts.first { it.id == layout.id }
        assertEquals(layout.elements.scaled(.8f), scaled.elements)
        compose.runOnIdle { round.value = 1 }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_reset_positions)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(layout.elements, InputLibraries.read(context).layouts.first { it.id == layout.id }.elements) }
    }

    @Test @Config(sdk = [34], qualifiers = "w960dp-h540dp-land")
    fun draggingLayoutSlidersRevealsTheCanvasUntilReleaseOrCancellation() {
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY) } }
        fun sample(points: List<androidx.compose.ui.geometry.Offset>) = compose.runOnIdle {
            val view = ShadowDialog.getLatestDialog().window!!.decorView
            val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(image))
            points.map { image.getPixel(it.x.toInt(), it.y.toInt()) }.also { image.recycle() }
        }
        val canvas = compose.onNodeWithTag("input-layout-canvas").fetchSemanticsNode().boundsInRoot
        val background = sample(listOf(canvas.center)).single()
        val tools = compose.onNodeWithTag("input-editor-tools")
        tools.performClick()
        val header = tools.fetchSemanticsNode().boundsInRoot.center
        for (tag in listOf("input-editor-scale", "input-safe-margin")) {
            val slider = compose.onNodeWithTag(tag).performScrollTo()
            val bounds = slider.fetchSemanticsNode().boundsInRoot
            val labelGap = bounds.center.copy(x = bounds.left + bounds.width * .29f)
            val points = listOf(header, labelGap)
            val before = sample(points)
            assertNotEquals(background, before.first())
            assertNotEquals(background, before.last())
            slider.performTouchInput { down(percentOffset(.4f, .5f)); moveTo(percentOffset(.55f, .5f)) }
            val during = sample(points)
            assertEquals(background, during.first())
            assertNotEquals(background, during.last())
            assertNotEquals(before.last(), during.last())
            slider.performTouchInput { if (tag == "input-editor-scale") up() else cancel() }
            assertEquals(before, sample(points))
            assertEquals(bounds, slider.fetchSemanticsNode().boundsInRoot)
        }
    }

    @Test @Config(sdk = [34]) fun safeAreaIsSavedAfterUndoingJustTheLastMarginAdjustment() {
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY) } }
        compose.runOnIdle {
            ShadowDialog.getLatestDialog().window!!.decorView.allViews.filterIsInstance<InputSurfaceEditorView>().first().applyLeftCutout()
        }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("setting-editor-cutout").performScrollTo().performClick()
        for (value in listOf(12f, 24f)) compose.onNodeWithTag("input-safe-margin").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(value) }
        compose.onNodeWithText(context.getString(R.string.input_editor_undo)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performClick()
        compose.runOnIdle {
            assertEquals(InputSafeArea(false, 0), InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!.safeArea)
        }
    }

    @Test fun changingStrengthPreviewsTheConfiguredVibration() {
        val vibrator = shadowOf(context.getSystemService(android.os.Vibrator::class.java))
        vibrator.setHasVibrator(true)
        vibrator.setHasAmplitudeControl(true)
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY, initialSelection = "legacy:a") } }
        compose.onNodeWithTag("input-editor-more").performClick()
        compose.onNodeWithTag("setting-element-haptic-amp").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(130f) }
        compose.mainClock.advanceTimeBy(120)
        compose.runOnIdle { assertEquals(8L, vibrator.milliseconds) }
        compose.onNodeWithTag("setting-element-haptic-ms").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(32f) }
        compose.mainClock.advanceTimeBy(120)
        compose.runOnIdle { assertEquals(32L, vibrator.milliseconds) }
    }

    @Test fun editorSnapChoiceIsRemembered() {
        com.droiddeck.launcher.input.ControllerPrefs.setSnap(context, true)
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.SECONDARY)!!
        val round = mutableStateOf(0)
        compose.setContent { DroidDeckTheme { androidx.compose.runtime.key(round.value) { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.SECONDARY)) } } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("setting-editor-snap").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.widgets_off), substring = false).performClick()
        compose.runOnIdle { assertFalse(com.droiddeck.launcher.input.ControllerPrefs.snap(context)) }
        compose.runOnIdle { round.value = 1 }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("setting-editor-snap").performScrollTo().assert(hasText(context.getString(R.string.widgets_off), substring = true))
        com.droiddeck.launcher.input.ControllerPrefs.setSnap(context, true)
    }

    @Test fun clearingAControlsNameStillSaves() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.PRIMARY)!!
        val target = layout.elements.first { !it.dpadPiece }
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY, layoutId = layout.id,
            bindingsId = library.profile("game").binding(InputRole.PRIMARY), initialSelection = target.id) } }
        compose.onNodeWithTag(if (target.isButton) "input-editor-text" else "input-editor-appearance").performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed().performTextClearance()
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.onNodeWithText(context.getString(R.string.input_save_failed)).assertDoesNotExist()
        compose.runOnIdle {
            val saved = InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!.elements.first { it.id == target.id }
            assertEquals(target.name, saved.name)
        }
    }

    @Test fun undoRestoresAHiddenQuickButton() {
        val library = InputLibraries.read(context)
        val before = library.layout("game", InputRole.PRIMARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = before.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("setting-editor-quick-keyboard").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_undo)).performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(before.style.hidden, InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!.style.hidden) }
    }

    @Test fun quickButtonTogglesInTheEditorHideBuiltInButtonsWithoutDeletingThem() {
        val library = InputLibraries.read(context)
        val before = library.layout("game", InputRole.PRIMARY)!!
        val round = mutableStateOf(0)
        compose.setContent { DroidDeckTheme { androidx.compose.runtime.key(round.value) { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = before.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("setting-editor-quick-keyboard").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle {
            val after = InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!
            assertEquals(before.elements.map { it.id }, after.elements.map { it.id })
            assertEquals(setOf(InputCommand.KEYBOARD), after.style.hidden)
            round.value = 1
        }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("setting-editor-quick-keyboard").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle { assertTrue(InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!.style.hidden.isEmpty()) }
    }

    @Test fun duplicatingACustomButtonCopiesWhatItDoes() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.SECONDARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.SECONDARY)) } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_add)).performClick()
        compose.onNodeWithText(context.getString(R.string.input_element_button), substring = false).performClick()
        compose.onNodeWithText(context.getString(R.string.flow_route_keys), substring = false).performScrollTo().performClick()
        compose.onNodeWithTag("input-editor-duplicate").performClick()
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.runOnIdle {
            val updated = InputLibraries.read(context)
            val added = updated.layout("game", InputRole.SECONDARY)!!.elements.filter { e -> layout.elements.none { it.id == e.id } }
            assertEquals(2, added.size)
            val profile = updated.compile("game")
            assertEquals(InputAction.Keys(listOf(28)), profile.elementAction(InputRole.SECONDARY, added[0].id, added[0].control))
            assertEquals(InputAction.Keys(listOf(28)), profile.elementAction(InputRole.SECONDARY, added[1].id, added[1].control))
            val (original, copy) = added
            assertEquals(original.width, copy.width, .001f)
            assertEquals(original.height, copy.height, .001f)
            assertTrue(kotlin.math.abs(original.x - copy.x) >= original.width || kotlin.math.abs(original.y - copy.y) >= original.height)
        }
    }

    @Test @Config(qualifiers = "w411dp-h960dp-port")
    fun compactToolsKeepTheSelectionAndLetMeRemapACopyAndAddAnotherControl() {
        val before = InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY) } }
        fun addButton() {
            compose.onNodeWithTag("input-editor-add").assertIsDisplayed().performClick()
            compose.onNodeWithText(context.getString(R.string.input_element_button)).performClick()
        }
        addButton()
        compose.onNodeWithTag("input-editor-bind-b").performClick().assertIsSelected()
        val panel = compose.onNodeWithTag("input-editor-panel")
        val height = panel.fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithTag("input-editor-collapse").performClick()
        assertTrue(panel.fetchSemanticsNode().boundsInRoot.height < height / 2)
        compose.onNodeWithTag("input-editor-duplicate").assertIsDisplayed().performClick()
        compose.onNodeWithTag("input-editor-expand").performClick()
        compose.onNodeWithTag("input-editor-bind-b").assertIsSelected()
        compose.onNodeWithTag("input-editor-bind-y").performClick().assertIsSelected()
        compose.onNodeWithTag("input-editor-bind-b").assertIsNotSelected()
        addButton()
        val canvas = compose.onNodeWithTag("input-layout-canvas").fetchSemanticsNode().size
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.runOnIdle {
            val after = InputLibraries.read(context)
            val layout = after.layout("game", InputRole.PRIMARY)!!
            val shown = OnScreenLayout.editorElements(context, layout, canvas.width, canvas.height)
            val added = shown.filter { e -> before.elements.none { it.id == e.id } }
            val profile = after.compile("game")
            assertEquals(listOf(InputAction.Native(InputControl.B), InputAction.Native(InputControl.Y), InputAction.Disabled),
                added.map { profile.elementAction(InputRole.PRIMARY, it.id, it.control) })
            for (a in added) for (b in shown) if (a.id != b.id) {
                assertTrue("${a.name} overlaps ${b.name}", a.x + a.width <= b.x || b.x + b.width <= a.x ||
                    a.y + a.height <= b.y || b.y + b.height <= a.y)
            }
        }
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun keyboardButtonsFollowTheirBindingUntilRenamed() {
        val before = InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY) } }
        fun key(code: Int) = compose.onNodeWithTag("input-key-$code")
        fun title() = compose.onNodeWithTag("input-editor-name")
        compose.onNodeWithTag("input-editor-add").performClick()
        compose.onNodeWithText(context.getString(R.string.input_keyboard_key)).performClick()
        compose.onNodeWithTag("input-key-save").assertIsNotEnabled()
        key(17).performClick()
        key(30).performClick()
        key(17).assertIsNotSelected()
        compose.onNodeWithTag("input-key-combo").performClick()
        key(29).performClick()
        compose.onNodeWithTag("input-key-save").performClick()
        val ctrl = pcKeyLabel(context, 29)
        title().assertTextEquals("$ctrl+A")
        compose.onNodeWithTag("input-edit-keys").performScrollTo().performClick()
        key(30).assertIsSelected()
        key(29).assertIsSelected()
        key(17).performClick()
        key(30).assertIsSelected()
        compose.onNodeWithTag("input-key-combo").performClick()
        key(30).assertIsNotSelected()
        key(29).assertIsNotSelected()
        key(17).assertIsSelected()
        compose.onNodeWithTag("input-key-save").performClick()
        title().assertTextEquals("W")
        compose.onNodeWithTag("input-editor-appearance").performClick()
        title().performTouchInput { doubleClick() }
        compose.onNodeWithTag("input-editor-text").assertIsSelected()
        compose.onNode(hasSetTextAction()).assertIsFocused().assertTextEquals("W").performTextReplacement("Move")
        compose.onNodeWithTag("input-editor-action").performClick()
        compose.onNodeWithTag("input-editor-bind-y").performClick()
        title().assertTextEquals("Move")
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.runOnIdle {
            val after = InputLibraries.read(context)
            val added = after.layout("game", InputRole.PRIMARY)!!.elements.single { e -> before.elements.none { it.id == e.id } }
            assertEquals("Move", added.name)
            assertFalse(added.followBinding)
            assertEquals(InputAction.Native(InputControl.Y), after.compile("game").elementAction(InputRole.PRIMARY, added.id, added.control))
        }
    }

    @Test @Config(qualifiers = "w640dp-h320dp-land")
    fun cancellingAKeyboardAdditionDoesNotCreateAnEmptyControl() {
        var changed = false
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, { changed = true }, role = InputRole.PRIMARY) } }
        compose.onNodeWithTag("input-editor-add").performClick()
        compose.onNodeWithText(context.getString(R.string.input_keyboard_key)).performClick()
        val first = compose.onNodeWithTag("input-key-1").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val last = compose.onNodeWithTag("input-key-57").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(first.height, last.height, 1f)
        compose.onNodeWithTag("input-key-30").performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performClick()
        compose.runOnIdle { assertFalse(changed) }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port")
    fun anEditorDropdownFollowsItsTranslatedOptionsAndFitsTheWindow() {
        val label = mutableStateOf("按键")
        compose.setContent { DroidDeckTheme {
            androidx.compose.runtime.CompositionLocalProvider(LocalInputEditor provides true) { ChoiceRow(rememberMenuHost(), "translated", "A", null, listOf(1 to label.value, 2 to "B"), 1) {} }
        } }
        fun measure(): Pair<Int, Int> {
            val chip = compose.onNodeWithTag("setting-translated")
            val width = chip.fetchSemanticsNode().size.width
            chip.performClick()
            val popup = compose.onNode(isPopup()).fetchSemanticsNode().size.width
            compose.onNodeWithText("B").assertIsDisplayed().performClick()
            compose.waitForIdle()
            return width to popup
        }
        val short = measure()
        compose.runOnIdle { label.value = "Tastenkombination" }
        val long = measure()
        assertTrue(short.first < long.first)
        assertTrue(short.second < long.second)
        compose.runOnIdle { label.value = "Tastenkombination ".repeat(5) }
        val capped = measure()
        assertTrue(capped.second <= context.resources.displayMetrics.widthPixels)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land")
    fun changingBackgroundKeepsTheCustomShapeTextAndMapping() {
        val before = InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY) } }
        compose.onNodeWithTag("input-editor-add").performClick()
        compose.onNodeWithText(context.getString(R.string.input_element_button)).performClick()
        compose.onNodeWithTag("input-editor-bind-b").performClick()
        compose.onNodeWithTag("input-editor-text").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Jump")
        compose.onNodeWithTag("input-label-bold").performScrollTo().performClick()
        compose.onNodeWithTag("input-label-italic").performClick()
        compose.onNodeWithTag("input-label-size").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(125f) }
        compose.onNodeWithTag("input-editor-appearance").performClick()
        compose.onNodeWithTag("setting-element-shape").performClick()
        compose.onNodeWithText(context.getString(R.string.input_shape_rectangle)).performClick()
        compose.onNodeWithTag("setting-element-button-style").performClick()
        compose.onNodeWithText(context.getString(R.string.input_button_style_outline)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.touch_button_color)).performScrollTo().performClick()
        fun setSlider(label: Int, value: Float) = compose.onNodeWithContentDescription(context.getString(label))
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(value) }
        setSlider(R.string.theme_color_hue, 240f)
        setSlider(R.string.theme_color_saturation, 100f)
        setSlider(R.string.theme_color_brightness, 100f)
        compose.onNodeWithText(context.getString(R.string.common_ok)).assertIsDisplayed().performClick()
        compose.onNodeWithTag("input-editor-duplicate").performClick()
        compose.onNodeWithTag("input-editor-appearance").performClick()
        compose.onNodeWithTag("input-color-reset").performScrollTo().performClick()
        compose.onNodeWithTag("setting-element-button-style").performClick()
        compose.onNodeWithText(context.getString(R.string.input_button_style_glass)).performClick()
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.runOnIdle {
            val after = InputLibraries.read(context)
            val added = after.layout("game", InputRole.PRIMARY)!!.elements.filter { e -> before.elements.none { it.id == e.id } }
            assertEquals(listOf(InputButtonStyle.OUTLINE, InputButtonStyle.GLASS), added.map { it.buttonStyle })
            assertEquals(listOf(android.graphics.Color.BLUE, null), added.map { it.backgroundColor })
            for (button in added) {
                assertEquals("Jump", button.name)
                assertEquals(InputLabelStyle(125, bold = false, italic = true), button.labelStyle)
                assertEquals(InputButtonShape.RECTANGLE, button.buttonShape)
                assertEquals(added.first().width, button.width, .0001f)
                assertEquals(added.first().height, button.height, .0001f)
                assertEquals(InputAction.Native(InputControl.B), after.compile("game").elementAction(InputRole.PRIMARY, button.id, button.control))
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land")
    fun stickShortcutAndClickBindingStayIndependentInTheCompactBar() {
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            initialSelection = "legacy:ls") } }
        compose.onNodeWithTag("input-editor-wasd").performClick().assertIsSelected()
        compose.onNodeWithTag("input-editor-click").performClick()
        compose.onNodeWithTag("input-editor-collapse").performClick()
        compose.onNodeWithTag("input-editor-keys").performClick()
        compose.onNodeWithText("F2").performClick()
        compose.onNodeWithText(context.getString(R.string.gesture_save_changes)).performClick()
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.runOnIdle {
            val after = InputLibraries.read(context)
            val stick = after.layout("game", InputRole.PRIMARY)!!.elements.single { it.id == "legacy:ls" }
            val profile = after.compile("game")
            assertEquals(InputAction.Directions(up = 17, right = 32, down = 31, left = 30),
                profile.elementAction(InputRole.PRIMARY, stick.id, stick.control))
            assertEquals(InputAction.Keys(listOf(60)), profile.elementClickAction(InputRole.PRIMARY, stick))
        }
    }

    @Test fun thePanelGetsOutOfTheWayUntilADragEndsOrIsCancelled() {
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY) } }
        compose.onNodeWithTag("input-editor-add").performClick()
        compose.onNodeWithText(context.getString(R.string.input_element_button)).performClick()
        val canvas = compose.onNodeWithTag("input-layout-canvas")
        val panel = compose.onNodeWithTag("input-editor-panel")
        val bounds = canvas.fetchSemanticsNode().boundsInRoot
        canvas.performTouchInput { down(center); moveTo(percentOffset(.65f, .5f)) }
        panel.assertDoesNotExist()
        canvas.performTouchInput { cancel() }
        panel.assertIsDisplayed()
        canvas.performTouchInput { down(percentOffset(.65f, .5f)); moveTo(percentOffset(.25f, .5f)) }
        panel.assertDoesNotExist()
        canvas.performTouchInput { up() }
        assertTrue(panel.fetchSemanticsNode().boundsInRoot.left >= bounds.center.x)
        assertEquals(bounds, canvas.fetchSemanticsNode().boundsInRoot)
    }

    @Test @Config(qualifiers = "w960dp-h400dp-land")
    fun aShortWideBinderKeepsItsDrawingAndEveryControlReachable() {
        InputLibraries.update(context) { l ->
            val id = l.profile(InputProfile.GAME).binding(InputRole.PHYSICAL)
            l.withPreset(l.preset(id).let { p -> p.copy(controls = p.controls + listOf(InputControl.A, InputControl.B, InputControl.X, InputControl.Y,
                InputControl.LB, InputControl.RB).associateWith { InputAction.Keys(listOf(57)) }) })
        }
        var root: android.view.View? = null
        compose.setContent { root = androidx.compose.ui.platform.LocalView.current; DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-game").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-physical").performScrollTo().performClick()
        compose.onNodeWithTag("input-buttons-changed").assertExists()
        val pad = compose.onNodeWithTag("input-buttons-pad").fetchSemanticsNode().boundsInRoot
        assertTrue("drawing height ${pad.height}", pad.height >= 180f * context.resources.displayMetrics.density - 1f)
        val drawing = compose.runOnIdle { generateSequence(listOf(root!!)) { views ->
            views.filterIsInstance<android.view.ViewGroup>().flatMap { g -> (0 until g.childCount).map(g::getChildAt) }.ifEmpty { null }
        }.flatten().filterIsInstance<InputSurfaceEditorView>().first() }
        val y = compose.runOnIdle { drawing.elements.first { it.id == "legacy:y" } }
        compose.onNodeWithTag("input-buttons-pad").performTouchInput {
            click(androidx.compose.ui.geometry.Offset((y.x + y.width / 2) * width, (y.y + y.height / 2) * height))
        }
        compose.runOnIdle { assertEquals("legacy:y", drawing.selected) }
        compose.onNodeWithTag("input-other-right-click").performScrollTo().performClick()
        compose.onAllNodesWithText(InputControl.RIGHT_CLICK.label, substring = false).assertCountEquals(2)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land")
    fun savingAnOnScreenKeyForOneGameKeepsTheOtherGamesOnTheirSharedLayout() {
        val role = InputRole.PRIMARY
        val library = InputLibraries.read(context)
        val edit = GameInputEdit(false, "game:one", "One", role)
        val part = edit.part(library)
        val shared = library.activeLayout(false, role)!!
        compose.setContent { DroidDeckTheme {
            InputSurfaceDialog(library.activeId(false, edit.game), {}, {}, role = role, layoutId = part.layout,
                bindingsId = part.bindings, scope = edit.name, gameEdit = edit)
        } }
        compose.onNodeWithTag("input-editor-add").performClick()
        compose.onNodeWithText(context.getString(R.string.input_keyboard_key)).performClick()
        compose.onNodeWithTag("input-key-17").performClick()
        compose.onNodeWithTag("input-key-save").performClick()
        compose.onNodeWithTag("input-editor-done").performClick()
        compose.runOnIdle {
            val after = InputLibraries.read(context)
            val added = after.activeLayout(false, role, edit.game)!!.elements.single { e -> shared.elements.none { it.id == e.id } }
            assertEquals("W", added.name)
            assertEquals(shared, after.activeLayout(false, role, "game:two"))
            assertEquals(library.activeBindings(false, role), after.activeBindings(false, role, "game:two"))
            val reopened = InputLibraries.read(context).compileActive(false, game = edit.game)
            assertEquals(InputAction.Keys(listOf(17)), reopened.elementAction(role, added.id, added.control))
        }
    }

    @Test fun theGameBinderGoesBackToTheSharedActionByDroppingTheOverride() {
        val library = InputLibraries.update(context) { it.withGameControl(false, "620", "Portal 2", InputControl.A, InputAction.Disabled) }
        val target = InputEditorTarget(InputRole.PHYSICAL, InputProfile.GAME, library.activePart(false, InputRole.PHYSICAL, "620").bindings, null,
            scope = "Portal 2", gameEdit = GameInputEdit(false, "620", "Portal 2", InputRole.PHYSICAL))
        compose.setContent { DroidDeckTheme { InputEditorWindow(target, {}, {}) } }
        compose.onNodeWithText(context.getString(R.string.flow_editing, "Portal 2")).assertExists()
        compose.onNodeWithTag("input-buttons-changed").assertExists()
        compose.onNodeWithTag("input-buttons-reset").performScrollTo().performClick()
        compose.runOnIdle {
            val updated = InputLibraries.read(context)
            assertTrue(updated.games.isEmpty())
            assertEquals(library.bindings, updated.bindings)
        }
        compose.onNodeWithTag("input-buttons-changed").assertDoesNotExist()
    }

    @Test fun theProfilePageSetsWhatItIsTheDefaultFor() {
        InputLibraries.update(context) { it.duplicateProfile(InputProfile.GAME, "Racing", "racing") }
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-profile-racing").performScrollTo().performClick()
        compose.onNodeWithTag("setting-profile-default").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.flow_both_modes)).performClick()
        compose.runOnIdle {
            val library = InputLibraries.read(context)
            assertEquals("racing", library.steam); assertEquals("racing", library.desktop)
        }
        compose.onNodeWithTag("setting-profile-default").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.flow_no_mode)).performClick()
        compose.runOnIdle {
            val library = InputLibraries.read(context)
            assertEquals(InputProfile.GAME, library.steam); assertEquals(InputProfile.DESKTOP, library.desktop)
        }
    }

    @Test fun gamesWithTheirOwnControlsAreListedAndCanBeReset() {
        InputLibraries.update(context) { it.withGameControl(false, "620", "Portal 2", InputControl.A, InputAction.Disabled) }
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-game-620").performScrollTo().assertExists()
        compose.onAllNodesWithText("Portal 2", substring = true).onFirst().assertExists()
        compose.onNodeWithText(context.getString(R.string.flow_clear)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.flow_clear_title, "Portal 2")).assertExists()
        compose.runOnIdle { assertTrue(InputLibraries.read(context).games.isNotEmpty()) }
        compose.onNodeWithText(context.getString(R.string.common_ok)).performClick()
        compose.runOnIdle { assertTrue(InputLibraries.read(context).games.isEmpty()) }
    }

    @Test fun layoutLibraryEditsAndRenamesAnInactiveLayoutWithoutSwitching() {
        val original = InputLibraries.update(context) { it.copyLayout(InputLibraries.OVERLAY, "Spare", "spare") }
        val active = original.activePart(false, InputRole.PRIMARY)
        compose.setContent { DroidDeckTheme { InputSettingsPage({}) } }
        compose.onNodeWithTag("input-open-layouts").performClick()
        compose.onNodeWithTag("layout-rename-spare").performScrollTo().performClick()
        compose.onNodeWithTag("input-name").performTextReplacement("Travel")
        compose.onNodeWithText(context.getString(R.string.gesture_save_changes)).performClick()
        compose.onNodeWithTag("layout-edit-spare").performScrollTo().performClick()
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("input-editor-scale").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(110f) }
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle {
            val saved = InputLibraries.read(context)
            assertEquals(active, saved.activePart(false, InputRole.PRIMARY))
            assertEquals(original.activeLayout(false, InputRole.PRIMARY), saved.activeLayout(false, InputRole.PRIMARY))
            val changed = saved.layouts.single { it.id == "spare" }
            assertEquals("Travel", changed.name)
            assertEquals(1.1f, changed.scale)
        }
    }

    @Test @Config(qualifiers = "w900dp-h410dp-land")
    fun sessionLayoutsStayInTheSideSheetAndReturnDirectly() {
        var closed = false
        compose.setContent { DroidDeckTheme {
            InputSettingsDialog({ closed = true }, {}, InputLayoutScope(false, "game:42" to "Adventure"))
        } }
        val bounds = compose.onNodeWithTag("input-side-sheet").fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.width <= context.resources.displayMetrics.widthPixels * .6f)
        compose.onNodeWithText("Adventure").assertIsDisplayed()
        compose.onNodeWithTag("input-layout-import").assertIsDisplayed()
        compose.onNodeWithTag("layout-edit-${InputLibraries.OVERLAY}").assertIsDisplayed()
        compose.onNodeWithTag("layout-export-${InputLibraries.OVERLAY}").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.mode_back)).performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun sessionSettingsOpenAtTheCurrentProfileWithNoDuplicateTouchShortcuts() {
        compose.setContent { DroidDeckTheme { InputSettingsDialog({}, {}) } }
        compose.onNodeWithTag("input-profile-game").assertIsDisplayed()
        compose.onNodeWithTag("input-open-layouts").assertDoesNotExist()
        compose.onNodeWithTag("input-edit-layout").assertDoesNotExist()
        compose.onNodeWithTag("setting-rumble-left-min").assertIsNotDisplayed()
    }

    @Test fun renamingAnInheritedLayoutOnlyAffectsTheCurrentGame() {
        val before = InputLibraries.read(context).activeLayout(false, InputRole.PRIMARY)!!
        compose.setContent { DroidDeckTheme {
            InputSettingsDialog({}, {}, InputLayoutScope(false, "game:42" to "Adventure"))
        } }
        compose.onNodeWithTag("layout-rename-${before.id}").performScrollTo().performClick()
        compose.onNodeWithTag("input-name").performTextReplacement("Game only")
        compose.onNodeWithText(context.getString(R.string.gesture_save_changes)).performClick()
        compose.runOnIdle {
            val updated = InputLibraries.read(context)
            val own = updated.activeLayout(false, InputRole.PRIMARY, "game:42")!!
            assertNotEquals(before.id, own.id)
            assertEquals("Game only", own.name)
            assertEquals(before.elements, own.elements)
            assertEquals(before, updated.activeLayout(false, InputRole.PRIMARY))
        }
    }

    @Test fun applyingASavedLayoutRespectsGameAndMixedScope() {
        val source = InputLibraries.read(context)
        val original = source.activeLayout(false, InputRole.PRIMARY)!!
        val layout = original.derived("alt", "Alternate").copy(scale = 1.2f)
        val actions = source.activeBindings(false, InputRole.PRIMARY).copy(id = "keys", layoutId = layout.id)
        val shared = source.withLayout(layout).withPreset(actions)
        val target = InputLayoutScope(false, "game:42" to "Adventure")
        val applied = target.apply(shared, layout, actions, false).validate()
        val own = applied.activeLayout(false, InputRole.PRIMARY, "game:42")!!
        assertEquals(1.2f, own.scale)
        assertNotEquals(layout.id, own.id)
        assertEquals(original, applied.activeLayout(false, InputRole.PRIMARY, "game:1"))
        assertEquals(shared.profiles, applied.profiles)
        val mixed = shared.selectPart(false, InputRole.PRIMARY, actions.id)
        val changed = InputLayoutScope(false).apply(mixed, original, source.activeBindings(false, InputRole.PRIMARY), true).validate()
        assertEquals(original, changed.activeLayout(false, InputRole.PRIMARY))
        assertEquals(mixed.profiles, changed.profiles)
    }

    @Test fun layoutsCanBeImportedAndExported() {
        val source = java.io.File(context.cacheDir, "jump.icp").apply {
            writeText("""{"name":"Jump keys","elements":[{"type":"BUTTON","shape":"CIRCLE","bindings":["KEY_SPACE"],"scale":1.0,"x":0.8,"y":0.7,"text":"Jump"}]}""")
        }
        val target = java.io.File(context.cacheDir, "out.icp").apply { delete() }
        val registry = object : androidx.activity.result.ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: androidx.activity.result.contract.ActivityResultContract<I, O>, input: I,
                options: androidx.core.app.ActivityOptionsCompat?) {
                dispatchResult(requestCode, android.net.Uri.fromFile(if (input is String) target else source))
            }
        }
        val owner = object : androidx.activity.result.ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        compose.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.activity.compose.LocalActivityResultRegistryOwner provides owner) {
            DroidDeckTheme { InputSettingsPage({}) }
        } }
        compose.onNodeWithTag("input-profile-game").performScrollTo().performClick()
        compose.onNodeWithTag("input-part-primary").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.layouts_title)).performScrollTo().performClick()
        compose.onNodeWithTag("layout-export-${InputLibraries.OVERLAY}").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            runCatching { java.util.zip.ZipFile(target).use { it.getEntry("layout.json") != null } }.getOrDefault(false)
        }
        target.delete()
        compose.onNodeWithTag("input-layout-import").performScrollTo().performClick()
        compose.waitUntil(5_000) { InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!.name == "Jump keys" }
        val imported = InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!
        assertEquals(InputLayoutScreen.MAIN, imported.screen)
        assertEquals(InputAction.Keys(listOf(57)), InputLibraries.read(context).compile("game").elementAction(InputRole.PRIMARY, imported.elements.single().id, InputControl.A))
        compose.onNodeWithText(context.getString(R.string.layouts_title)).performScrollTo().performClick()
        compose.onNodeWithTag("layout-export-${imported.id}").performScrollTo().performClick()
        compose.onNodeWithTag("layout-format-icp").performClick()
        compose.waitUntil(5_000) { target.isFile && target.length() > 0 }
        assertEquals(source.readText().let { org.json.JSONObject(it).getString("name") }, org.json.JSONObject(target.readText()).getString("name"))
        assertEquals("KEY_SPACE", org.json.JSONObject(target.readText()).getJSONArray("elements").getJSONObject(0).getJSONArray("bindings").getString(0))
    }

    @Test fun buttonSizeRegeneratesTheGamepadAndUndoesAsOneStep() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.PRIMARY)!!
        val (_, metrics) = InputLibraries.primaryDisplay(context)
        assertNotNull(OnScreenLayout.generatedSize(context, layout, metrics.widthPixels, metrics.heightPixels))
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        val slider = compose.onNodeWithTag("input-editor-scale").performScrollTo()
        slider.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "100%"))
        for (value in listOf(110f, 125f)) slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(value) }
        compose.onNodeWithText(context.getString(R.string.input_editor_undo)).performScrollTo().performClick()
        slider.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "100%"))
        slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(125f) }
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle {
            val saved = InputLibraries.read(context).layouts.first { it.id == layout.id }
            assertEquals(1.25f, saved.scale)
            assertNotNull(OnScreenLayout.generatedSize(context, saved, metrics.widthPixels, metrics.heightPixels))
            assertNotEquals(layout.elements.first { it.id == "legacy:a" }.y, saved.elements.first { it.id == "legacy:a" }.y)
        }
    }

    @Test fun buttonSizeResizesOnlyTheSelectedControlAndEverythingWithoutASelection() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.PRIMARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } }
        fun editor() = generateSequence(listOf<android.view.View>(ShadowDialog.getLatestDialog().window!!.decorView)) { views ->
            views.filterIsInstance<android.view.ViewGroup>().flatMap { g -> (0 until g.childCount).map(g::getChildAt) }.ifEmpty { null }
        }.flatten().filterIsInstance<InputSurfaceEditorView>().first()
        val stock = compose.runOnIdle { editor().rendered().associateBy { it.id } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.runOnIdle { editor().onSelect("legacy:a") }
        val slider = compose.onNodeWithTag("input-editor-scale").performScrollTo()
        slider.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "100%"))
        slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(150f) }
        val one = compose.runOnIdle { editor().rendered().associateBy { it.id } }
        assertEquals(stock.getValue("legacy:a").width * 1.5f, one.getValue("legacy:a").width, .002f)
        for (id in listOf("legacy:b", "legacy:x", "legacy:ls")) stock.getValue(id).let { e -> one.getValue(id).let { o ->
            assertEquals(id, e.x, o.x, .0001f); assertEquals(id, e.y, o.y, .0001f); assertEquals(id, e.width, o.width, .0001f) } }
        compose.runOnIdle { editor().onSelect("legacy:up") }
        slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(150f) }
        val pad = compose.runOnIdle { editor().rendered().associateBy { it.id } }
        for (id in listOf("legacy:up", "legacy:down", "legacy:left", "legacy:right")) assertEquals(id, stock.getValue(id).height * 1.5f, pad.getValue(id).height, .002f)
        compose.runOnIdle { assertEquals(4, editor().artworkDpad().size) }
        compose.runOnIdle { editor().onSelect(null) }
        slider.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "100%"))
        slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(110f) }
        val all = compose.runOnIdle { editor().rendered().associateBy { it.id } }
        assertEquals(stock.getValue("legacy:ls").width * 1.1f, all.getValue("legacy:ls").width, .003f)
        assertEquals(stock.getValue("legacy:a").width * 1.65f, all.getValue("legacy:a").width, .004f)
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1.1f, InputLibraries.read(context).layouts.first { it.id == layout.id }.scale) }
    }

    @Test fun undoAfterResizingAControlAgainKeepsAnotherControlsMove() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.PRIMARY)!!
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } }
        fun editor() = generateSequence(listOf<android.view.View>(ShadowDialog.getLatestDialog().window!!.decorView)) { views ->
            views.filterIsInstance<android.view.ViewGroup>().flatMap { g -> (0 until g.childCount).map(g::getChildAt) }.ifEmpty { null }
        }.flatten().filterIsInstance<InputSurfaceEditorView>().first()
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.runOnIdle { editor().onSelect("legacy:a") }
        fun slider() = compose.onNodeWithTag("input-editor-scale").performScrollTo()
        slider().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(150f) }
        val resized = compose.runOnIdle { editor().rendered().associateBy { it.id } }
        compose.runOnIdle {
            val view = editor()
            view.onBeginEdit(view.rendered(), view.width, view.height)
            view.onChange(listOf(view.rendered().first { it.id == "legacy:b" }.let { it.copy(x = it.x - .1f) }))
        }
        val moved = compose.runOnIdle { editor().rendered().associateBy { it.id } }
        assertEquals(resized.getValue("legacy:b").x - .1f, moved.getValue("legacy:b").x, .002f)
        compose.runOnIdle { editor().onSelect("legacy:a") }
        slider().assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "100%"))
        slider().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(120f) }
        compose.onNodeWithTag("input-editor-undo").assertIsEnabled().performClick()
        val undone = compose.runOnIdle { editor().rendered().associateBy { it.id } }
        assertEquals(moved.getValue("legacy:b").x, undone.getValue("legacy:b").x, .0001f)
        assertEquals(resized.getValue("legacy:a").width, undone.getValue("legacy:a").width, .0001f)
    }

    @Test fun buttonSizeShowsTheGamepadWhereItWillBeSaved() {
        val library = InputLibraries.read(context)
        val layout = library.layout("game", InputRole.PRIMARY)!!
        assertEquals(InputLibraries.OVERLAY, layout.id)
        val round = mutableStateOf(0)
        compose.setContent { DroidDeckTheme { androidx.compose.runtime.key(round.value) { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = layout.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } } }
        fun editor() = generateSequence(listOf<android.view.View>(ShadowDialog.getLatestDialog().window!!.decorView)) { views ->
            views.filterIsInstance<android.view.ViewGroup>().flatMap { g -> (0 until g.childCount).map(g::getChildAt) }.ifEmpty { null }
        }.flatten().filterIsInstance<InputSurfaceEditorView>().first()
        val stock = compose.runOnIdle { editor().rendered() }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("input-editor-scale").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(95f) }
        val scaled = compose.runOnIdle { editor().rendered() }
        assertNotEquals(stock, scaled)
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(.95f, InputLibraries.read(context).layouts.first { it.id == layout.id }.scale) }
        compose.runOnIdle { round.value = 1 }
        compose.runOnIdle { assertEquals(scaled, editor().rendered()) }
    }

    @Test @Config(qualifiers = "w468dp-h833dp-port-369dpi")
    fun buttonSizeInPortraitKeepsLandscapeEditsWithoutARotatedFrame() {
        val face = setOf("legacy:a", "legacy:b", "legacy:x", "legacy:y")
        val gamepad = InputLibraries.read(context).layout("game", InputRole.PRIMARY)!!
        val landscape = gamepad.copy(elements = gamepad.elements.map { if (it.id in face) it.copy(x = it.x + .012f, y = it.y + .017f) else it },
            aspect = 1600f / 900f, rotated = emptyList(), rotatedAspect = 0f)
        InputLibraries.update(context) { it.withLayout(landscape) }
        val library = InputLibraries.read(context)
        val round = mutableStateOf(0)
        compose.setContent { DroidDeckTheme { androidx.compose.runtime.key(round.value) { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = landscape.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("input-editor-scale").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(90f) }
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle {
            val saved = InputLibraries.read(context).layouts.first { it.id == landscape.id }
            assertEquals(landscape.aspect, saved.aspect)
            for (id in face) assertEquals(landscape.elements.first { it.id == id }.let { it.x to it.y }, saved.elements.first { it.id == id }.let { it.x to it.y })
            assertTrue(saved.rotated.isNotEmpty() && saved.rotatedAspect < 1f)
            assertEquals(landscape.scale, saved.scale)
            assertEquals(.9f, saved.rotatedScale)
            assertEquals(.9f, OnScreenLayout.oriented(saved, 900, 1600).scale)
            assertEquals(landscape.scale, OnScreenLayout.oriented(saved, 1600, 900).scale)
        }
        compose.runOnIdle { round.value = 1 }
        compose.onNodeWithTag("input-editor-tools").performClick()
        val slider = compose.onNodeWithTag("input-editor-scale").performScrollTo()
        assertEquals(90f, slider.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current, .5f)
        slider.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(80f) }
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle {
            val saved = InputLibraries.read(context).layouts.first { it.id == landscape.id }
            assertEquals(landscape.scale, saved.scale)
            assertEquals(.8f, saved.rotatedScale)
        }
    }

    @Test @Config(qualifiers = "w833dp-h468dp-land-369dpi")
    fun buttonSizeKeepsMovedGamepadGroupsInShape() {
        val face = setOf("legacy:a", "legacy:b", "legacy:x", "legacy:y")
        val original = InputLibraries.read(context)
        val gamepad = original.layout("game", InputRole.PRIMARY)!!
        val moved = gamepad.copy(elements = gamepad.elements.map { if (it.id in face) it.copy(x = it.x + .012f, y = it.y + .017f) else it })
        InputLibraries.update(context) { it.withLayout(moved) }
        val (_, metrics) = InputLibraries.primaryDisplay(context)
        assertNull(OnScreenLayout.generatedSize(context, moved, metrics.widthPixels, metrics.heightPixels))
        val library = InputLibraries.read(context)
        compose.setContent { DroidDeckTheme { InputSurfaceDialog("game", {}, {}, role = InputRole.PRIMARY,
            layoutId = moved.id, bindingsId = library.profile("game").binding(InputRole.PRIMARY)) } }
        compose.onNodeWithTag("input-editor-tools").performClick()
        compose.onNodeWithTag("input-editor-scale").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(125f) }
        compose.onNodeWithText(context.getString(R.string.input_editor_done)).performScrollTo().performClick()
        compose.runOnIdle {
            val saved = InputLibraries.read(context).layouts.first { it.id == moved.id }
            assertEquals(1.25f, saved.scale)
            val w = metrics.widthPixels; val h = metrics.heightPixels
            fun centre(id: String) = saved.elements.first { it.id == id }.let { (it.x + it.width / 2) * w to (it.y + it.height / 2) * h }
            assertEquals(centre("legacy:y").first, centre("legacy:a").first, 1f)
            assertEquals(centre("legacy:x").second, centre("legacy:b").second, 1f)
            assertTrue(centre("legacy:y").second < centre("legacy:x").second && centre("legacy:x").second < centre("legacy:a").second)
            assertEquals(centre("legacy:a").second - centre("legacy:y").second, centre("legacy:b").first - centre("legacy:x").first, 1f)
            assertEquals(centre("legacy:up").first, centre("legacy:down").first, 1f)
            assertEquals(centre("legacy:left").second, centre("legacy:right").second, 1f)
            val before = moved.elements.first { it.id == "legacy:a" }
            assertTrue(saved.elements.first { it.id == "legacy:a" }.width > before.width * 1.2f)
        }
    }
}
