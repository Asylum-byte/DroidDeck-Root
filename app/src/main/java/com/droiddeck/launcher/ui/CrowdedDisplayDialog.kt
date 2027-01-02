package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CrowdedDisplayDialog(onEnable: () -> Unit, onIgnore: () -> Unit, onDismiss: () -> Unit) {
    var picked by remember { mutableStateOf(onDismiss) }
    val shown = rememberShown { picked() }
    val close = { shown.targetState = false }
    val choose = { action: () -> Unit -> picked = action; close() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AppDialog(shown, close, "crowdedDisplay", wide = false, maxWidth = 520.dp) {
        DialogTitleRow(stringResource(R.string.perf_display_cores), close)
        Text(stringResource(R.string.perf_display_crowded), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            SecondaryButton(stringResource(R.string.perf_display_ignore), modifier = Modifier.testTag("crowded-display-ignore")) { choose(onIgnore) }
            PrimaryButton(stringResource(R.string.decky_enable),
                modifier = Modifier.focusRequester(focus).testTag("crowded-display-enable")) { choose(onEnable) }
        }
    }
}
