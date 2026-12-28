package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp


val NarrowPaneWidth = 520.dp

val LocalNarrowPane = compositionLocalOf { false }

@Composable
internal fun isNarrowScreen(): Boolean = LocalConfiguration.current.screenWidthDp < 600

@Composable
internal fun LauncherLayout(
    bottomNavigation: Boolean, divider: Color, modifier: Modifier = Modifier,
    navigationInsets: WindowInsets = WindowInsets(0),
    navigation: @Composable () -> Unit, content: @Composable () -> Unit,
) {
    Layout(modifier = modifier, content = {
        Box { content() }
        Box(Modifier.background(divider))
        // Gaps between raised tabs must not pass taps through to the page.
        Box(Modifier.pointerInput(Unit) { detectTapGestures { } }) { navigation() }
    }) { children, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val left = navigationInsets.getLeft(this, layoutDirection)
        val right = navigationInsets.getRight(this, layoutDirection)
        val start = if (layoutDirection == LayoutDirection.Ltr) left else right
        val top = navigationInsets.getTop(this)
        val bottom = navigationInsets.getBottom(this)
        val safeWidth = (width - left - right).coerceAtLeast(0)
        val safeHeight = (height - top - bottom).coerceAtLeast(0)
        val nav = children[2].measure(Constraints(
            minWidth = if (bottomNavigation) safeWidth else 0, maxWidth = safeWidth,
            minHeight = if (bottomNavigation) 0 else safeHeight, maxHeight = safeHeight,
        ))
        // Swiped-in bars move the tabs clear of Android's buttons without reflowing the page.
        val line = if ((if (bottomNavigation) nav.height else nav.width) == 0) 0 else 1.dp.roundToPx()
        val contentWidth = if (bottomNavigation) width else (width - nav.width - line).coerceAtLeast(0)
        val contentHeight = if (bottomNavigation) (height - nav.height - line).coerceAtLeast(0) else height
        val pane = children[0].measure(Constraints.fixed(contentWidth, contentHeight))
        val edge = children[1].measure(Constraints.fixed(if (bottomNavigation) safeWidth else line, if (bottomNavigation) line else safeHeight))
        layout(width, height) {
            if (bottomNavigation) {
                pane.placeRelative(0, 0)
                edge.placeRelative(start, contentHeight - bottom)
                nav.placeRelative(start, contentHeight + line - bottom)
            } else {
                pane.placeRelative(nav.width + line, 0)
                edge.placeRelative(start + nav.width, top)
                nav.placeRelative(start, top)
            }
        }
    }
}

