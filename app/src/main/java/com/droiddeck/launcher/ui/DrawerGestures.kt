package com.droiddeck.launcher.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.geometry.Rect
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

/** The part of each side that opens Steam's menus. The rest opens DroidDeck's: without Back, some have no other way to it. */
internal const val STEAM_MENU_EDGE = 2f / 3f

/** How much of a side Android takes from its Back gesture for a window that shows the system bars, counted from the bottom. */
private val EXCLUSION_LIMIT = 200.dp

/** Android gives the sides to its Back gesture unless the window excludes them, over the full height only with the [barsHidden]. */
@Composable
internal fun SteamMenuEdgeSwipes(barsHidden: Boolean, onSteamMenu: () -> Unit, onQuickAccess: () -> Unit, onDrawer: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val granted = if (barsHidden) maxHeight else maxHeight.coerceAtMost(EXCLUSION_LIMIT)
        val steam = granted * STEAM_MENU_EDGE
        val drawer = with(LocalDensity.current) { // the drawer's share, in the middle of its part of the side
            val middle = maxHeight.toPx() * (1 - STEAM_MENU_EDGE) / 2
            val half = (granted - steam).toPx() / 2
            Rect(0f, middle - half, 12.dp.toPx(), middle + half)
        }
        for (left in listOf(true, false)) {
            Box(Modifier.align(if (left) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight)
                .height(maxHeight - steam).width(12.dp).testTag(if (left) "drawer-edge-left" else "drawer-edge-right")
                .systemGestureExclusion { drawer }.inwardSwipe(fromLeft = left, onSwipe = onDrawer))
            Box(Modifier.align(if (left) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.BottomRight)
                .height(steam).width(12.dp).testTag(if (left) "steam-menu-edge" else "quick-access-edge")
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
