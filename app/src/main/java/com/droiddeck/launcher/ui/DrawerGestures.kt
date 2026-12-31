package com.droiddeck.launcher.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** A Quest has no system Back gesture, so a laser drag in from the right edge stands in for it. */
@Composable
internal fun DrawerEdgeSwipe(onBack: () -> Unit) {
    val strip = with(LocalDensity.current) { 12.toDp() }
    Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.CenterRight) {
        Box(Modifier.fillMaxHeight().width(strip).testTag("drawer-edge").inwardSwipe(fromLeft = false, onLift = true, onSwipe = onBack))
    }
}

/** The part of each side that opens Steam's menus. Back keeps the rest: with nothing else set up, it is the only way to DroidDeck's menu. */
internal const val STEAM_MENU_EDGE = 2f / 3f

/**
 * Android gives the sides to its Back gesture unless the window excludes them, over this much height only in immersive mode.
 * Where Android has no such gesture, a swipe in the part that Back keeps goes back too.
 */
@Composable
internal fun SteamMenuEdgeSwipes(onSteamMenu: () -> Unit, onQuickAccess: () -> Unit, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        for (left in listOf(true, false)) {
            Box(Modifier.align(if (left) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight)
                .fillMaxHeight(1f - STEAM_MENU_EDGE).width(12.dp).testTag(if (left) "back-edge-left" else "back-edge-right")
                .inwardSwipe(fromLeft = left, onLift = true, onSwipe = onBack))
            Box(Modifier.align(if (left) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.BottomRight)
                .fillMaxHeight(STEAM_MENU_EDGE).width(12.dp).testTag(if (left) "steam-menu-edge" else "quick-access-edge")
                .systemGestureExclusion().inwardSwipe(fromLeft = left, onSwipe = if (left) onSteamMenu else onQuickAccess))
        }
    }
}

@Composable
private fun Modifier.inwardSwipe(fromLeft: Boolean, onLift: Boolean = false, onSwipe: () -> Unit): Modifier {
    val swiped by rememberUpdatedState(onSwipe)
    return pointerInput(fromLeft, onLift) {
        val threshold = 48.dp.toPx()
        var travelled = 0f
        var fired = false
        detectHorizontalDragGestures(
            onDragStart = { travelled = 0f; fired = false },
            onDragEnd = { if (onLift && travelled >= threshold) swiped() },
        ) { change, amount ->
            change.consume()
            travelled += if (fromLeft) amount else -amount
            if (!onLift && !fired && travelled >= threshold) {
                fired = true
                swiped()
            }
        }
    }
}

@Composable
internal fun DrawerCornerTap(onOpen: () -> Unit) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout), contentAlignment = Alignment.TopEnd) {
        Box(
            Modifier.size(64.dp).testTag("drawer-corner")
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onOpen() }) },
        )
    }
}
