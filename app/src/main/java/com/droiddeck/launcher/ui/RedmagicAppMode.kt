package com.droiddeck.launcher.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.droiddeck.launcher.R
import com.droiddeck.launcher.core.RedmagicPerformance
import com.droiddeck.launcher.core.RedmagicPerformance.AppMode

private val mainThread = Handler(Looper.getMainLooper())

@Composable
internal fun RedmagicAppModeDialog(pkg: String, label: String, paired: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var held by remember(pkg) { mutableStateOf<AppMode?>(null) }
    var writing by remember(pkg) { mutableStateOf(false) }
    // The mode can change in REDMAGIC's overlay while DroidDeck is in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, pkg, paired) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && paired) RedmagicPerformance.readAppMode(ctx, pkg) { mode -> mainThread.post { held = mode } }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    RedmagicAppModeChoices(label, paired, held, writing, onPick = { mode ->
        writing = true
        RedmagicPerformance.writeAppMode(ctx, pkg, mode) { now -> mainThread.post { held = now; writing = false } }
    }, onDismiss)
}

@Composable
internal fun RedmagicAppModeChoices(label: String, paired: Boolean, held: AppMode?, writing: Boolean, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val value = (held as? AppMode.Held)?.takeIf { paired && !it.diablo }?.value
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.redmagic_perf_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                val colors = MaterialTheme.colorScheme
                if (value != null) Text(stringResource(R.string.redmagic_app_hint, label), color = colors.onSurfaceVariant)
                Text(redmagicReading(paired, held, label), color = colors.onSurfaceVariant)
                if (value != null) for (mode in RedmagicPerformance.CHOICES - RedmagicPerformance.LEAVE) {
                    val selected = value == mode.toString()
                    Row(
                        Modifier.fillMaxWidth().focusGlide(CircleShape)
                            .selectable(selected, enabled = !writing, role = Role.RadioButton, onClick = { if (!selected) onPick(mode) })
                            .testTag("redmagic-app-mode-$mode").padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RadioButton(selected, onClick = null, enabled = !writing)
                        Text(redmagicModeLabel(mode))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.common_ok)) } },
    )
}
