package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R

@Composable
internal fun AndroidEntryDialog(title: String, favorite: Boolean, onFavorite: () -> Unit, onRename: () -> Unit, onArtwork: () -> Unit, onPerformance: (() -> Unit)?, onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                TextButton(onClick = onFavorite, modifier = Modifier.focusGlide(CircleShape)) {
                    Text(stringResource(if (favorite) R.string.fm_favorite_remove else R.string.fm_favorite_add))
                }
                TextButton(onClick = onRename, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.libraries_rename)) }
                TextButton(onClick = onArtwork, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.edit_artwork)) }
                if (onPerformance != null) TextButton(onClick = onPerformance, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.redmagic_perf_title)) }
                TextButton(onClick = onRemove, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.library_remove)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.common_cancel)) } },
    )
}
