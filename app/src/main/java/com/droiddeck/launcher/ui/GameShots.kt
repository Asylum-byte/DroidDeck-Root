package com.droiddeck.launcher.ui

import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import coil.compose.AsyncImage
import com.droiddeck.launcher.R
import com.droiddeck.launcher.files.ZoomImage
import com.droiddeck.launcher.files.sideKeys
import com.droiddeck.launcher.stores.GameInfo
import kotlinx.coroutines.launch

@Composable
internal fun GameShots(shots: List<GameInfo.Shot>, height: Dp, modifier: Modifier = Modifier) {
    // A picture that will not load, as every one does offline with no copy on the device, leaves the strip.
    var missing by remember(shots) { mutableStateOf(emptySet<String>()) }
    var open by remember(shots) { mutableStateOf<Pair<List<GameInfo.Shot>, Int>?>(null) }
    val shown = shots.filter { it.thumb !in missing }
    open?.let { (opened, at) -> ShotViewer(opened, at) { open = null } }
    if (shown.isEmpty()) return
    val scroll = rememberScrollState()
    Row(modifier.fillMaxWidth().edgeFade(scroll).horizontalScroll(scroll).testTag("game-shots"), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        shown.forEachIndexed { i, shot ->
            androidx.compose.runtime.key(shot.thumb) { Shot(shot, i, height, onMissing = { missing = missing + shot.thumb }) { open = shown to i } }
        }
    }
}

@Composable
private fun Shot(shot: GameInfo.Shot, index: Int, height: Dp, onMissing: () -> Unit, onOpen: () -> Unit) {
    val pal = LocalPalette.current
    val src = remember { MutableInteractionSource() }
    val hot = rememberHot(src)
    AsyncImage(
        model = shot.thumb, contentDescription = stringResource(R.string.store_screenshots) + " ${index + 1}", contentScale = ContentScale.Crop,
        onError = { onMissing() },
        modifier = Modifier.paneItem("shot:$index").height(height).aspectRatio(16f / 9f).clip(Shape12).background(pal.surfaceVariant.copy(alpha = 0.5f))
            .glideBorder(hot, Shape12, pal.signal, Color.White.copy(alpha = 0.1f))
            .hoverable(src).clickable(interactionSource = src, indication = null, role = Role.Button, onClick = onOpen).controllerConfirm(onClick = onOpen),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShotViewer(shots: List<GameInfo.Shot>, first: Int, onClose: () -> Unit) {
    // Compose 1.6 custom dialog sizing subtracts system bars even when they are hidden.
    GlideDialog(onClose, DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.prepareInputEditor()
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { }
        }
        val pager = rememberPagerState(first.coerceIn(shots.indices)) { shots.size }
        val scope = rememberCoroutineScope()
        val focus = remember { FocusRequester() }
        var zoomed by remember(pager.currentPage) { mutableStateOf(false) }
        val turn = { by: Int -> scope.launch { pager.animateScrollToPage((pager.targetPage + by).coerceIn(shots.indices)) }; Unit }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color.Black).controllerBack(onClose).sideKeys(turn)) {
            HorizontalPager(
                pager, userScrollEnabled = !zoomed, beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize().focusRequester(focus).onPreviewKeyEvent { event ->
                    val by = when (event.nativeKeyEvent.keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
                    if (by != 0 && event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) turn(by)
                    by != 0
                }.focusable().testTag("shot-viewer"),
            ) { page ->
                // The small picture is already there while the full one loads.
                Box(Modifier.fillMaxSize()) {
                    AsyncImage(shots[page].thumb, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    ZoomImage(shots[page].full, null, quiet = true) { if (page == pager.currentPage) zoomed = it }
                }
            }
            Text(
                "${pager.currentPage + 1} / ${shots.size}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 12.dp, vertical = 5.dp),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp).size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).clickable(role = Role.Button, onClick = onClose),
            ) { Icon(Icons.Outlined.Close, stringResource(R.string.common_close), tint = Color.White) }
        }
    }
}
