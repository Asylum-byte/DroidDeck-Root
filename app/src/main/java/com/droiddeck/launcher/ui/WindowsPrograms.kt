package com.droiddeck.launcher.ui

import android.os.Environment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.frontend.InstalledPrograms
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.frontend.WindowsInstaller
import com.droiddeck.launcher.session.GameEnvironmentStore
import com.droiddeck.launcher.session.NoSteamLaunch
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What an installer put into [prefix], offered for the Library. */
class InstalledOffer(val prefix: File, val programs: List<InstalledPrograms.Program>)

@Composable
internal fun RunProgramPicker(onPick: (File) -> Unit, onDismiss: () -> Unit) = ExePickerDialog(
    stringResource(R.string.games_run_program), kind = PickKind.PROGRAM,
    start = remember { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory } },
    onPick = onPick, onDismiss = onDismiss,
)

@Composable
internal fun InstallerDialog(file: File, onRun: () -> Unit, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val shown = rememberShown(onDismiss)
    val close = { shown.targetState = false }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusWithinFrames({ false }) { first } }
    AppDialog(shown, close, "installer", wide = false, maxWidth = 440.dp) {
        DialogTitleRow(stringResource(R.string.installer_title), onClose = close)
        Text(file.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.installer_text), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            PickerRow(null, stringResource(R.string.installer_run), null, accent = true, focus = first) { onRun(); close() }
            if (file.extension.equals("exe", ignoreCase = true)) PickerRow(null, stringResource(R.string.fx_add_game), null) { onAdd(); close() }
        }
    }
}

@Composable
internal fun InstalledProgramsDialog(offer: InstalledOffer, onAdd: (List<InstalledPrograms.Program>) -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shown = rememberShown(onDismiss)
    val close = { shown.targetState = false }
    var left by remember(offer) { mutableStateOf(emptySet<String>()) }
    val picked = offer.programs.filter { it.exe.path !in left }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusWithinFrames({ false }) { first } }
    AppDialog(shown, close, "installedPrograms", wide = false, maxWidth = 440.dp) {
        DialogTitleRow(stringResource(R.string.installed_title), onClose = close)
        Text(stringResource(R.string.installed_text), fontSize = 13.sp, color = colors.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            offer.programs.forEachIndexed { i, program ->
                val on = program.exe.path !in left
                ListRow(focus = if (i == 0) first else null, onClick = { left = if (on) left + program.exe.path else left - program.exe.path }) {
                    Icon(
                        if (on) Icons.Filled.CheckCircle else Icons.Outlined.Circle, null,
                        tint = if (on) LocalPalette.current.signal else colors.onSurfaceVariant, modifier = Modifier.size(20.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(program.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(program.exe.name, fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        PrimaryButton(
            if (picked.isEmpty()) stringResource(R.string.installed_add_none)
            else pluralStringResource(R.plurals.installed_add, picked.size, picked.size),
            enabled = picked.isNotEmpty(), modifier = Modifier.fillMaxWidth(),
        ) { onAdd(picked); close() }
    }
}

/** Lets the player start another program of a Steam game's folder, such as a mod loader, in place of the game's own. */
@Composable
internal fun GameProgramPanel(game: Library.SteamGame, folder: File) {
    val scopeId = NoSteamLaunch.scope(game) ?: return
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var open by remember(game.gameId) { mutableStateOf(false) }
    var picking by remember(game.gameId) { mutableStateOf(false) }
    var outside by remember(game.gameId) { mutableStateOf(false) }
    var version by remember(game.gameId) { mutableStateOf(0) }
    val chosen by produceState<String?>(null, scopeId, version) {
        value = withContext(Dispatchers.IO) { runCatching { GameEnvironment.gameProgram(GameEnvironmentStore.read(app), scopeId) }.getOrNull() }
    }
    val programs by produceState(emptyList<String>(), folder.path, open) {
        if (open) value = withContext(Dispatchers.IO) { AddedGames.candidates(folder).take(MAX_PROGRAMS).map { it.relativeTo(folder).invariantSeparatorsPath } }
    }
    fun choose(program: String?) {
        open = false
        outside = false
        scope.launch {
            withContext(Dispatchers.IO) { GameEnvironmentStore.setGameProgram(app, scopeId, program) }
            version++
        }
    }
    val own = stringResource(R.string.program_own)
    Column(Modifier.fillMaxWidth().tabPanel().testTag("game-program"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box {
            MenuItem(stringResource(R.string.trainer_program), checked = false, detail = chosen ?: own) { open = true }
            AnchoredMenu(open, onDismiss = { open = false }, title = stringResource(R.string.trainer_program)) { first ->
                MenuItem(own, checked = chosen == null, focusRequester = first) { choose(null) }
                for (program in (listOfNotNull(chosen) + programs).distinct()) MenuItem(program, checked = program == chosen) { choose(program) }
                MenuItem(stringResource(R.string.edit_other_exe), checked = false) { open = false; picking = true }
            }
        }
        Text(
            stringResource(if (outside) R.string.program_outside else R.string.program_hint), fontSize = 12.sp,
            color = if (outside) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
    if (picking) ExePickerDialog(stringResource(R.string.games_pick_exe_title), start = folder, onDismiss = { picking = false }, onPick = { exe ->
        picking = false
        scope.launch {
            val relative = withContext(Dispatchers.IO) { insideFolder(folder, exe) }
            if (relative == null) outside = true else choose(relative)
        }
    })
}

private const val MAX_PROGRAMS = 8

internal fun insideFolder(folder: File, exe: File): String? = runCatching {
    exe.canonicalFile.relativeToOrNull(folder.canonicalFile)?.invariantSeparatorsPath?.takeIf { it.isNotEmpty() && !it.startsWith("..") }
}.getOrNull()
