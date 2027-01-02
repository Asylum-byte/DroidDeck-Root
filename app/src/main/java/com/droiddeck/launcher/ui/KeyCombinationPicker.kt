package com.droiddeck.launcher.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.ui.GlideDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.PC_KEY_ROWS
import com.droiddeck.launcher.input.PC_MODIFIERS
import com.droiddeck.launcher.input.PcKey
import com.droiddeck.launcher.input.pcKeyLabel

@Composable
fun KeyCombinationPicker(
    onDismiss: () -> Unit,
    onAdd: (List<Int>) -> Unit,
    initial: List<Int> = emptyList(),
    sequence: Boolean = false,
    sequenceLimit: Int = 4,
    allowEmpty: Boolean = false,
    slots: List<String> = emptyList(),
    title: String = stringResource(R.string.input_keys),
    confirm: String = stringResource(R.string.gesture_save_changes),
) {
    var picked by remember { mutableStateOf(initial) }
    val switchable = sequence && sequenceLimit > 1 && slots.isEmpty()
    var combo by remember { mutableStateOf(initial.size > 1) }
    val p = LocalPalette.current
    val toggle: (Int) -> Unit = { code ->
        picked = if (switchable && !combo || sequence && sequenceLimit == 1) {
            if (code in picked) emptyList() else listOf(code)
        } else if (sequence) {
            if (code in picked) picked - code else (picked + code).take(sequenceLimit)
        } else if (code in PC_MODIFIERS) {
            if (code in picked) picked - code else picked + code
        } else {
            picked.filter { it in PC_MODIFIERS } + code
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().padding(8.dp), contentAlignment = Alignment.Center) {
            val narrow = maxWidth < 530.dp
            val rows = remember {
                val functionKeys = PC_KEY_ROWS.first()
                listOf(functionKeys.take(13), functionKeys.drop(13)) + PC_KEY_ROWS.drop(1)
            }
            val short = maxHeight < 342.dp
            val toolbar = if (short) 40.dp else 48.dp
            val gap = if (short) 3.dp else 4.dp
            val padding = if (short) 2.dp else 4.dp
            val cellHeight = ((maxHeight - toolbar * 2 - padding * 4) / rows.size - gap).coerceIn(28.dp, 46.dp)
            val inset = if (narrow) 8.dp else 14.dp
            Surface(
                Modifier.widthIn(max = 820.dp).fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                color = p.background, contentColor = p.onBackground, border = BorderStroke(1.dp, p.line2),
            ) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f).padding(end = 10.dp), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (switchable) {
                            val label = stringResource(R.string.input_key_combo)
                            Text(label, Modifier.widthIn(max = if (narrow) 88.dp else 180.dp),
                                style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            ToggleSwitch(combo, label = label, modifier = Modifier.height(toolbar).testTag("input-key-combo")) { enabled ->
                                combo = enabled
                                if (!enabled) picked = picked.takeLast(1)
                            }
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.size(toolbar).focusGlide(CircleShape)) {
                            Icon(Icons.Default.Close, stringResource(R.string.common_close))
                        }
                    }
                    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), contentPadding = PaddingValues(vertical = padding),
                        verticalArrangement = Arrangement.spacedBy(gap)) {
                        items(rows.size) { index ->
                            val row = rows[index]
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = inset),
                                horizontalArrangement = Arrangement.spacedBy(if (narrow) 3.dp else 4.dp),
                            ) {
                                row.forEach { key ->
                                    KeyCell(key, key.code in picked, Modifier.weight(key.weight).height(cellHeight)) { toggle(key.code) }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = padding),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val showSlots = sequence && slots.size >= sequenceLimit
                        val hasPreview = picked.isNotEmpty() || showSlots
                        if (hasPreview) {
                            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                repeat(if (showSlots) sequenceLimit else picked.size) { i ->
                                    val code = picked.getOrNull(i)
                                    val key = code?.let { pcKeyLabel(LocalContext.current, it) }.orEmpty()
                                    val label = if (showSlots) (slots[i] + " " + key).trim() else key
                                    if (i > 0 && !showSlots) Text("+", style = MaterialTheme.typography.labelMedium)
                                    Surface(shape = RoundedCornerShape(8.dp), color = p.primary.copy(alpha = .16f),
                                        modifier = if (code == null) Modifier else Modifier.clickable { picked = picked - code }) {
                                        Text(label, Modifier.padding(horizontal = 9.dp, vertical = 7.dp), style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                        Button(
                            onClick = { onAdd(picked) },
                            enabled = allowEmpty || picked.isNotEmpty(),
                            modifier = (if (hasPreview) Modifier.widthIn(max = if (narrow) 140.dp else 240.dp) else Modifier.weight(1f))
                                .height(toolbar).testTag("input-key-save").focusGlide(CircleShape),
                        ) {
                            Text(confirm)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyCell(key: PcKey, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val label = pcKeyLabel(LocalContext.current, key.code)
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) p.primary.copy(alpha = 0.2f) else p.surface,
        border = BorderStroke(1.dp, if (selected) p.primary else p.line),
        modifier = modifier.testTag("input-key-${key.code}").semantics { this.selected = selected }
            .focusGlide(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxSize().padding(horizontal = 2.dp), contentAlignment = Alignment.Center) {
            Text(
                label, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = if (label.length > 4) 10.sp else 12.sp,
            )
        }
    }
}
