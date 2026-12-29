package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.stores.formatBytes
import kotlinx.coroutines.flow.first

@Composable
internal fun SteamImportDialog(games: List<String>, onAnswer: (Boolean) -> Unit) {
    val names = if (games.size <= 3) games.joinToString(", ")
        else stringResource(R.string.steam_import_names_more, games.take(3).joinToString(", "), games.size - 3)
    QuestionDialog(
        stringResource(R.string.steam_import_title), stringResource(R.string.steam_import_body, names),
        stringResource(R.string.steam_import_later), stringResource(R.string.steam_import_now),
        "steamImport", Icons.Filled.RestartAlt, onAnswer,
    )
}

@Composable
internal fun MeteredDriverDialog(name: String, bytes: Long, onAnswer: (Boolean) -> Unit) = QuestionDialog(
    stringResource(R.string.drivers_metered_title), stringResource(R.string.drivers_metered_body, name, formatBytes(bytes)),
    stringResource(R.string.upd_not_now), stringResource(R.string.common_download),
    "meteredDriver", Icons.Filled.Download, onAnswer,
)

@Composable
private fun QuestionDialog(title: String, body: String, no: String, yes: String, tag: String, icon: ImageVector, onAnswer: (Boolean) -> Unit) {
    val answer = remember { booleanArrayOf(false) }
    val shown = rememberShown { onAnswer(answer[0]) }
    val close = { shown.targetState = false }
    val focus = remember { FocusRequester() }
    AppDialog(shown, close, tag, wide = false, maxWidth = 520.dp) {
        val window = LocalWindowInfo.current
        LaunchedEffect(window) {
            snapshotFlow { window.isWindowFocused }.first { it }
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
        DialogTitleRow(title, close) {
            Icon(icon, null, tint = LocalPalette.current.signal, modifier = Modifier.size(20.dp))
        }
        Text(body, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp, androidx.compose.ui.Alignment.End), modifier = Modifier.fillMaxWidth()) {
            SecondaryButton(no) { answer[0] = false; close() }
            PrimaryButton(yes, modifier = Modifier.focusRequester(focus), onClick = { answer[0] = true; close() })
        }
    }
}
