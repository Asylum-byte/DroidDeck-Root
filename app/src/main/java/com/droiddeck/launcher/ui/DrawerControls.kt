package com.droiddeck.launcher.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*
import com.droiddeck.launcher.session.SessionPrefs

/** The library as it is saved now, re-read whenever something else saves it. */
@Composable
internal fun rememberInputLibrary(): State<InputLibrary> {
    val context = LocalContext.current
    val library = remember { mutableStateOf(InputLibraries.read(context)) }
    DisposableEffect(context) {
        val preferences = context.getSharedPreferences("input-profiles", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "library") library.value = InputLibraries.read(context) }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return library
}

/** A profile's name as players see it: the two built-in profiles keep their stored names in data but read as the standard ones. */
internal fun profileLabel(context: Context, profile: SavedInputProfile): String = when {
    profile.id == InputProfile.GAME && profile.name == "Game" -> context.getString(R.string.flow_profile_game)
    profile.id == InputProfile.DESKTOP && profile.name == "Desktop" -> context.getString(R.string.flow_profile_desktop)
    else -> profile.name
}

@Composable
internal fun LayoutShortcuts(label: String, edit: (() -> Unit)?, layouts: () -> Unit, track: (String) -> Modifier = { Modifier }) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (edit != null) Surface(Modifier.weight(1.25f).fillMaxHeight(), shape = RoundedCornerShape(12.dp),
            color = colors.primary.copy(alpha = .15f)) {
            Row(track("input-layout").testTag("input-edit-layout").searchTarget(stringResource(R.string.touch_edit_layout)).focusRow(onClick = edit)
                .heightIn(min = 54.dp).padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Edit, null, Modifier.size(18.dp), tint = colors.primary)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.touch_edit_layout), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Surface(Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(12.dp), color = colors.surfaceVariant) {
            Row(track("input-layouts").testTag("input-open-layouts").searchTarget(stringResource(R.string.layouts_title)).focusRow(onClick = layouts)
                .heightIn(min = 54.dp).padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                Icon(Icons.Default.Dashboard, null, Modifier.size(18.dp), tint = colors.primary)
                Text(stringResource(R.string.layouts_title), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
            }
        }
    }
}

@Composable
internal fun DrawerControlsGroup(host: MenuHost, a: DrawerActions, track: (String) -> Modifier) {
    val context = LocalContext.current
    val library by rememberInputLibrary()
    var forAll by remember { mutableStateOf(com.droiddeck.launcher.session.SessionState.inputForAllGames) }
    var failure by remember { mutableStateOf<String?>(null) }
    val game = a.inputGame
    var clearing by remember(game?.first) { mutableStateOf(false) }
    val gameScope = game != null && !forAll
    fun update(role: InputRole? = null, change: (InputLibrary) -> InputLibrary) {
        runCatching { InputLibraries.update(context, change) }.onSuccess { a.onInputSelection(role) }
            .onFailure { failure = it.message ?: context.getString(R.string.input_save_failed) }
    }
    val gameKey = game?.first
    val scopeKey = gameKey.takeIf { gameScope }
    val active = library.profile(library.activeId(a.desktop, scopeKey))
    val changes = scopeKey?.let { library.gameChanges(a.desktop, it) } ?: 0
    val own = gameKey?.let { library.games[it] }
    val named = library.profiles.map { it.id to profileLabel(context, it) }
    val mixedId = quickMixedChoiceId(library)
    val sharedMixed = library.mixed(a.desktop)
    val activeLabel = profileLabel(context, active)
    val sharedLabel = profileLabel(context, library.profile(library.activeId(a.desktop)))
    val sharedSummary = if (sharedMixed) stringResource(R.string.input_quick_mixed, sharedLabel) else sharedLabel
    // The per-game choice follows or pins a whole profile; the live mix belongs to shared defaults.
    val profiles = if (gameScope) listOf(InputProfiles.AUTO to stringResource(R.string.flow_shared_defaults_of, sharedSummary)) + named
        else listOf(InputProfiles.AUTO to stringResource(R.string.flow_default_profile, profileLabel(context, library.profile(library.defaultId(a.desktop))))) +
            named + if (sharedMixed) listOf(mixedId to sharedSummary) else emptyList()
    val selected = if (gameScope) own?.profile ?: InputProfiles.AUTO else if (sharedMixed) mixedId else library.selection(a.desktop).profile
    val detail = listOfNotNull(if (gameScope && own?.profile != null) activeLabel else sharedSummary,
        if (changes > 0 && game != null) stringResource(R.string.flow_game_changes, changes) else null).joinToString(" · ")
    val steamTouch = a.oscMode == SessionPrefs.OSC_STEAM_TOUCH && a.steam
    val currentLayout = library.activeLayout(a.desktop, InputRole.PRIMARY, scopeKey)
    val layoutLabel = when {
        steamTouch -> stringResource(R.string.osc_steam_layout)
        a.oscMode == SessionPrefs.OSC_NEVER -> stringResource(R.string.flow_touch_controls) + " · " + stringResource(R.string.widgets_off)
        else -> currentLayout?.let { layoutLabel(it, InputRole.PRIMARY) } ?: stringResource(R.string.flow_layout)
    }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (gameScope) game.second else stringResource(R.string.flow_shared_defaults),
                Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(track("input-settings").testTag("input-profile-edit").focusRow(onClick = a.onInputSettings)
                .heightIn(min = 40.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Tune, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.input_hub), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface)
            }
        }
        LayoutShortcuts(layoutLabel, a.onEditLayout, a.onInputLayouts ?: a.onInputSettings, track)
    }
    SettingsGroup(stringResource(R.string.input_profiles), key = "controller-input", detail = detail) {
        if (game != null) ChoiceRow(host, "input-scope", stringResource(R.string.flow_apply_to), null,
            listOf(false to game.second, true to stringResource(R.string.flow_shared_defaults)), forAll, chipModifier = track("input-scope")) {
            forAll = it; com.droiddeck.launcher.session.SessionState.inputForAllGames = it
        }
        ChoiceRow(host, "input-profile", stringResource(R.string.input_profile), null, profiles, selected, chipModifier = track("input-profile")) { id ->
            if (gameScope) update { it.withGameProfile(game.first, game.second, id.takeUnless { it == InputProfiles.AUTO }) }
            else if (id != mixedId) update { it.selectProfile(a.desktop, id) }
        }
        if (!gameScope) SharedInputRoleMix(host, a.desktop, library, track, ::update, inWindow = true)
        if (game != null && own != null) {
            if (clearing) {
                DrawerInputPrompt(
                    title = stringResource(R.string.flow_clear_title, game.second),
                    button = stringResource(R.string.common_restore),
                    onConfirm = { clearing = false; update { it.resetGame(game.first) } },
                    onCancel = { clearing = false },
                    confirmModifier = track("input-game-reset-confirm").testTag("input-game-reset-confirm"),
                    cancelModifier = track("input-game-reset-cancel").testTag("input-game-reset-cancel"),
                ) { Text(stringResource(R.string.flow_clear_body, game.second)) }
            } else {
                ActionRow(stringResource(R.string.flow_clear_overrides), stringResource(R.string.flow_clear_overrides_hint, game.second),
                    stringResource(R.string.common_restore), { clearing = true }, modifier = track("input-game-reset").testTag("input-game-reset"))
            }
        }
        failure?.let { message ->
            DrawerInputPrompt(stringResource(R.string.input_save_failed), stringResource(R.string.common_ok),
                onConfirm = { failure = null }, confirmModifier = track("input-save-error-ok")) {
                Text(message)
            }
        }
    }
}

/** A docked drawer can live in a presentation window; it cannot host a platform dialog. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun DrawerInputPrompt(
    title: String,
    button: String,
    onConfirm: () -> Unit,
    onCancel: (() -> Unit)? = null,
    enabled: Boolean = true,
    confirmModifier: Modifier = Modifier,
    cancelModifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reveal = remember { BringIntoViewRequester() }
    var positioned by remember { mutableStateOf(false) }
    LaunchedEffect(positioned) { if (positioned) reveal.scrollIntoView() }
    Surface(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
        .bringIntoViewRequester(reveal).onGloballyPositioned { positioned = true },
        shape = MaterialTheme.shapes.medium, tonalElevation = 3.dp) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                onCancel?.let { cancel ->
                    PadTextButton(onClick = cancel, modifier = cancelModifier) { Text(stringResource(R.string.common_cancel)) }
                }
                PadTextButton(onClick = onConfirm, modifier = confirmModifier, enabled = enabled) { Text(button) }
            }
        }
    }
}
