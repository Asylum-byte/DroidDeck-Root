package com.droiddeck.launcher.input

import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Looper
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import androidx.compose.runtime.MutableState
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.ui.BottomDesktopPanel
import com.droiddeck.launcher.ui.BottomGameScreen
import com.droiddeck.launcher.wayland.CompositorHost
import com.droiddeck.launcher.wayland.WaylandCompositor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.InputDeviceBuilder
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, instrumentedPackages = ["com.droiddeck.launcher.wayland.WaylandCompositor"],
    shadows = [SessionHardwareKeyboardTest.CompositorShadow::class])
class SessionHardwareKeyboardTest {
    private lateinit var activity: SessionActivity
    private lateinit var keyboard: KeyboardHost
    private var previousStarted = false

    @Before fun setUp() {
        previousStarted = ReflectionHelpers.getStaticField<Boolean>(CompositorHost::class.java, "started")
        ReflectionHelpers.setStaticField(CompositorHost::class.java, "started", true)
        CompositorShadow.keys.clear()
        CompositorShadow.orderedKeys.clear()
        CompositorShadow.texts.clear()
        activity = Robolectric.buildActivity(SessionActivity::class.java).get()
        val device = InputDeviceBuilder.newBuilder().setId(42).setName("Test keyboard")
            .setDescriptor("test-keyboard").setExternal(true).setSources(InputDevice.SOURCE_KEYBOARD)
            .setKeyboardType(InputDevice.KEYBOARD_TYPE_ALPHABETIC).build()
        shadowOf(activity.getSystemService(InputManager::class.java)).addInputDevice(device)
        keyboard = KeyboardHost(activity, { true }, WaylandCompositor::textInputCommit)
        ReflectionHelpers.setField(activity, "keyboard", keyboard)
    }

    @After fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        ReflectionHelpers.setStaticField(CompositorHost::class.java, "started", previousStarted)
    }

    @Test fun physicalTypingGoesThroughTheAndroidKeyboardWhileItIsShown() {
        showAndroidKeyboard()

        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)))

        assertEquals(listOf("a"), CompositorShadow.texts)
        assertTrue("physical typing must not reach the guest as key events", CompositorShadow.keys.isEmpty())
        assertTrue("physical typing must not take the IME key route", CompositorShadow.orderedKeys.isEmpty())
    }

    @Test fun physicalKeyHiddenDownThenShownRepeatKeepsTheGuestRoute() {
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        showAndroidKeyboard()
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, repeat = 1)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)))

        assertTrue("a press owned by the guest must not start typing after the keyboard appears",
            CompositorShadow.texts.isEmpty())
        assertEquals(listOf(30 to 1, 30 to 0), CompositorShadow.keys)
    }

    @Test fun physicalKeyUsesGuestKeyEventsWhenTheAndroidKeyboardIsHidden() {
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)))

        assertTrue(CompositorShadow.texts.isEmpty())
        assertEquals(listOf(30 to 1, 30 to 0), CompositorShadow.keys)
    }

    @Test fun physicalEditingKeysWhileShownTypeThroughTheAndroidKeyboard() {
        showAndroidKeyboard()

        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))

        assertEquals(listOf("\b", "\r"), CompositorShadow.texts)
        assertTrue(CompositorShadow.keys.isEmpty())
    }

    @Test fun physicalShortcutAndNavigationKeysKeepTheirGuestRoute() {
        showAndroidKeyboard()

        assertTrue(activity.dispatchKeyEvent(
            physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)))
        assertTrue(activity.dispatchKeyEvent(
            physical(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))

        assertTrue(CompositorShadow.texts.isEmpty())
        assertTrue(CompositorShadow.keys.isNotEmpty())
    }

    @Test fun imeTypedCharacterStillTakesTheOrderedGuestKeyRoute() {
        showAndroidKeyboard()

        val down = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 0,
            -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, 0,
            -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
        assertTrue(activity.dispatchImeKeyEvent(down))
        assertTrue(activity.dispatchImeKeyEvent(up))

        assertTrue(CompositorShadow.texts.isEmpty())
        assertEquals(listOf("30:1", "30:0"), CompositorShadow.orderedKeys)
    }

    @Test fun physicalTypingReachesTheMonitorWhileThePhoneDesktopHasFocus() {
        val typedOnPhone = focusPhoneDesktop(monitor = true)

        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)))
        assertEquals(listOf(30 to 1, 30 to 0), CompositorShadow.keys)
        assertTrue(typedOnPhone.isEmpty())

        val onScreen = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_B, 0)
        assertTrue(activity.dispatchKeyEvent(onScreen))
        assertEquals(listOf(KeyEvent.KEYCODE_B), typedOnPhone)
    }

    @Test fun physicalTypingStaysOnTheDesktopOfADualScreenHandheld() {
        val typedOnPhone = focusPhoneDesktop(monitor = false)

        assertTrue(activity.dispatchKeyEvent(physical(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))

        assertEquals(listOf(KeyEvent.KEYCODE_A), typedOnPhone)
        assertTrue(CompositorShadow.keys.isEmpty())
    }

    private fun focusPhoneDesktop(monitor: Boolean): List<Int> {
        val typed = mutableListOf<Int>()
        val panel = BottomDesktopPanel(activity, onClose = null, onMenu = null, steamButtons = null)
        val field = View(activity).apply {
            isFocusableInTouchMode = true
            setOnKeyListener { _, _, event -> typed += event.keyCode; true }
        }
        panel.removeAllViews()
        panel.addView(field)
        activity.setContentView(panel)
        activity.window.decorView.apply {
            measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
            layout(0, 0, 1080, 1920)
        }
        assertTrue(field.requestFocus())
        shadowOf(activity).setCurrentFocus(field)
        val type = ReflectionHelpers.getStaticField<Int>(Display::class.java, if (monitor) "TYPE_EXTERNAL" else "TYPE_INTERNAL")
        val displayId = ShadowDisplayManager.addDisplay("w1920dp-h1080dp", type)
        val display = activity.getSystemService(DisplayManager::class.java).getDisplay(displayId)
        ReflectionHelpers.setField(activity, "bottomGame",
            BottomGameScreen(activity, display, activity, { false }, { false }, { false }))
        ReflectionHelpers.getField<MutableState<Boolean>>(activity, "bottomOutputActive\$delegate").value = true
        return typed
    }

    private fun showAndroidKeyboard() {
        keyboard.show()
        shadowOf(Looper.getMainLooper()).idle()
        ReflectionHelpers.setField(keyboard, "imeShowing", true)
    }

    private fun physical(action: Int, keyCode: Int, metaState: Int = 0, repeat: Int = 0) =
        KeyEvent(0L, 0L, action, keyCode, repeat, metaState, 42, 0, 0, InputDevice.SOURCE_KEYBOARD)

    @Implements(value = WaylandCompositor::class, isInAndroidSdk = false)
    class CompositorShadow {
        companion object {
            val keys = mutableListOf<Pair<Int, Int>>()
            val orderedKeys = mutableListOf<String>()
            val texts = mutableListOf<String>()
            @JvmStatic @Implementation fun __staticInitializer__() {}
            @JvmStatic @Implementation fun nativeSendKey(code: Int, value: Int) { keys += code to value }
            @JvmStatic @Implementation fun nativeSendKeyOrdered(code: Int, value: Int) { orderedKeys += "$code:$value" }
            @JvmStatic @Implementation fun textInputCommit(text: String) { texts += text }
        }
    }
}
