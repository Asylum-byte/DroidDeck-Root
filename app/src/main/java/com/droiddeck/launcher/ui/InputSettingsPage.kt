package com.droiddeck.launcher.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.DisplayMetrics
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*
import com.droiddeck.launcher.session.SessionPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class InputLayoutScope(val desktop: Boolean, val game: Pair<String, String>? = null) {
    fun current(library: InputLibrary) = library.activePart(desktop, InputRole.PRIMARY, game?.first)

    fun apply(library: InputLibrary, layout: SavedInputLayout, actions: SavedInputBindings, shared: Boolean): InputLibrary {
        require(layout.supports(InputRole.PRIMARY) && actions.compatible(layout))
        val role = InputRole.PRIMARY
        if (game != null) {
            val (key, name) = game
            val own = library.withGamePart(desktop, key, name, role)
            val part = current(own)
            val copy = layout.derived(requireNotNull(part.layout), layout.name)
            return own.withLayout(copy).withPreset(actions.copy(id = part.bindings, name = copy.name, layoutId = copy.id))
        }
        val profile = library.activeId(desktop)
        val mixed = role in library.selection(desktop).parts
        val selected = if (shared) layout else layout.derived(newInputId(), layout.name)
        val binding = actions.copy(id = newInputId(), layoutId = selected.id)
        val updated = library.withLayout(selected).withPreset(binding)
        return if (mixed) updated.selectPart(desktop, role, binding.id)
            else updated.chooseLayout(profile, role, selected.id).chooseBindings(profile, role, binding.id)
    }
}

@Composable
internal fun InputSettingsDialog(onBack: () -> Unit, onChanged: () -> Unit, layoutScope: InputLayoutScope? = null, desktop: Boolean = false) {
    val activity = LocalContext.current.findActivity() as? com.droiddeck.launcher.SessionActivity
    val target = activity?.inputEditorDisplay(InputRole.SECONDARY)
    val content: @Composable () -> Unit = {
        var editing by remember { mutableStateOf(false) }
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        DisposableEffect(window, editing) {
            window?.setDimAmount(if (editing) 0f else .32f)
            onDispose { }
        }
        InputSideSheet(onBack, transparent = editing) {
            InputSettingsPage(onBack, onChanged, onSurfaceEditing = { editing = it }, layoutScope = layoutScope,
                desktop = desktop, inSession = true)
        }
    }
    if (activity != null && target != null && target.displayId != activity.window.decorView.display?.displayId) {
        InputDisplayContent(activity, target, onBack, content)
    } else Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) { content() }
}

@Composable
internal fun InputSideSheet(onBack: () -> Unit, transparent: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferred = remember(context) { SessionPrefs.drawerWidthDp(context)?.dp ?: 420.dp }
    val entry = remember { androidx.compose.animation.core.Animatable(0f) }
    val direction = if (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    LaunchedEffect(Unit) { entry.animateTo(1f, Motion.tw(220)) }
    BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().displayCutoutPadding().imePadding(),
        contentAlignment = Alignment.CenterEnd) {
        val limit = if (maxWidth < 480.dp) maxWidth else (maxWidth * .60f).coerceIn(320.dp, 520.dp)
        val width = preferred.coerceIn(minOf(limit, 320.dp), limit)
        Box(Modifier.matchParentSize().pointerInput(onBack) { detectTapGestures { onBack() } })
        CompositionLocalProvider(LocalNarrowPane provides (width < NarrowPaneWidth), LocalCompactSettings provides true, LocalChipMinWidth provides 96.dp) {
            Surface(Modifier.width(width).fillMaxHeight().testTag("input-side-sheet").graphicsLayer {
                translationX = (1f - entry.value) * size.width * .25f * direction
                alpha = entry.value
            }.blockTouches(), shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp),
                color = if (transparent) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.background) {
                content()
            }
        }
    }
}

private enum class InputPage { HOME, PROFILE, BUTTONS, SOURCE, LAYOUTS, REUSE }
private data class InputBindingEdit(val preset: String, val control: InputControl, val element: InputSurfaceElement? = null, val key: PhysicalInputKey? = null, val click: Boolean = false)
private data class InputNameRequest(val title: Int, val initial: String, val sources: List<Pair<String, String>> = emptyList(),
    val source: String = "", val offerSharing: Boolean = false, val save: (String, String, Boolean) -> Unit)
private data class InputConfirmation(val title: String, val detail: String, val action: () -> Unit)
private data class InputReuseRequest(val name: String, val layoutOnly: Boolean, val apply: (Boolean) -> Unit)
private data class LayoutExport(val layout: SavedInputLayout, val bindings: SavedInputBindings, val icp: String? = null)

@Composable
internal fun InputSettingsPage(onBack: () -> Unit, onChanged: () -> Unit = {}, embedded: Boolean = false,
    onSurfaceEditing: (Boolean) -> Unit = {}, layoutScope: InputLayoutScope? = null, desktop: Boolean = false, inSession: Boolean = false) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, LocalCompactSettings provides true) {
        InputSettingsContent(onBack, onChanged, embedded, onSurfaceEditing, layoutScope, desktop, inSession)
    }
}

@Composable
private fun InputSettingsContent(onBack: () -> Unit, onChanged: () -> Unit, embedded: Boolean, onSurfaceEditing: (Boolean) -> Unit,
    layoutScope: InputLayoutScope?, desktop: Boolean, inSession: Boolean) {
    val context = LocalContext.current
    val host = rememberMenuHost()
    var cursorSizePercent by remember { mutableIntStateOf(SessionPrefs.cursorSizePercent(context)) }
    var library by remember { mutableStateOf(InputLibraries.read(context)) }
    var page by remember { mutableStateOf(if (layoutScope == null) InputPage.HOME else InputPage.LAYOUTS) }
    var layoutParent by remember { mutableStateOf(InputPage.SOURCE) }
    var bindingsTab by remember { mutableIntStateOf(0) }
    var profileId by remember { mutableStateOf(library.activeId(layoutScope?.desktop ?: desktop, layoutScope?.game?.first)) }
    var role by remember { mutableStateOf(InputRole.PRIMARY) }
    var edit by remember { mutableStateOf<InputBindingEdit?>(null) }
    var naming by remember { mutableStateOf<InputNameRequest?>(null) }
    var confirmation by remember { mutableStateOf<InputConfirmation?>(null) }
    var reuse by remember { mutableStateOf<InputReuseRequest?>(null) }
    var capture by remember { mutableStateOf(false) }
    var surface by remember { mutableStateOf(false) }
    LaunchedEffect(surface) { onSurfaceEditing(surface) }
    DisposableEffect(Unit) { onDispose { onSurfaceEditing(false) } }
    var editingLayout by remember { mutableStateOf<SavedInputLayout?>(null) }
    var addedLayout by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf<LayoutExport?>(null) }
    var format by remember { mutableStateOf<LayoutExport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val controller = rememberControllerSettings()
    fun update(change: (InputLibrary) -> InputLibrary): Boolean = runCatching { InputLibraries.update(context, change) }
        .onSuccess { library = it; onChanged() }.onFailure { error = it.message ?: context.getString(R.string.input_save_failed) }.isSuccess
    fun go(next: InputPage) { page = next; host.open = null }
    fun back() {
        when {
            edit != null -> edit = null
            page == InputPage.LAYOUTS && layoutScope != null -> onBack()
            page == InputPage.LAYOUTS -> go(layoutParent)
            page == InputPage.HOME -> onBack()
            page == InputPage.PROFILE -> go(InputPage.HOME)
            page == InputPage.SOURCE && role == InputRole.PHYSICAL -> go(InputPage.BUTTONS)
            page == InputPage.SOURCE || page == InputPage.BUTTONS -> go(InputPage.PROFILE)
            else -> go(InputPage.SOURCE)
        }
    }
    BackHandler(enabled = !embedded || page != InputPage.HOME || edit != null, onBack = ::back)
    val profile = library.profile(profileId)
    val activeScope = layoutScope ?: if (page == InputPage.HOME || page == InputPage.LAYOUTS && layoutParent == InputPage.HOME)
        InputLayoutScope(desktop) else null
    val scopePart = activeScope?.current(library)
    val preset = library.preset(scopePart?.bindings ?: profile.binding(role))
    val layout = if (scopePart == null) library.layout(profileId, role) else library.layouts.firstOrNull { it.id == scopePart.layout }
    fun mapping(saved: SavedInputLayout): SavedInputBindings =
        preset.takeIf { it.compatible(saved) }
            ?: library.bindings.firstOrNull { it.compatible(saved) && library.usersOfBindings(it.id).isNotEmpty() }
            ?: library.bindings.firstOrNull { it.compatible(saved) }
            ?: SavedInputBindings(newInputId(), saved.name, false, saved.id)
    fun useImported(imported: Pair<SavedInputLayout, SavedInputBindings>): Boolean {
        val (saved, bindings) = imported
        val applied = update {
            val added = it.withLayout(saved).withPreset(bindings)
            when {
                layoutScope?.game != null -> added
                activeScope != null && role in it.selection(activeScope.desktop).parts -> added.selectPart(activeScope.desktop, role, bindings.id)
                else -> added.chooseLayout(profileId, role, saved.id)
            }
        }
        if (applied && activeScope == null) go(InputPage.SOURCE)
        if (applied && layoutScope?.game != null) addedLayout = saved.id
        return applied
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val metrics = inputDisplayMetrics(context, role)
        val screen = if (role == InputRole.PRIMARY) InputLayoutScreen.MAIN else InputLayoutScreen.SECONDARY
        val style = layout?.style ?: InputSurfaceStyle()
        val fallback = context.getString(R.string.ctrl_layout)
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        InputLayoutArchive.read(context, input, screen) { raw ->
                            val name = layoutFileName(context, uri) ?: fallback
                            if (WinlatorLayouts.isIcp(raw) && WinlatorLayouts.needsConversion(raw))
                                WinlatorLayouts.import(raw, name, screen, metrics.widthPixels, metrics.heightPixels)
                            else InputLayoutFile.import(context, raw, name, screen, style,
                                metrics.widthPixels, metrics.heightPixels, metrics.density)
                        }
                    }
                }.getOrNull()
            }
            if (imported == null) error = context.getString(R.string.input_layout_import_failed)
            else if (!useImported(imported)) InputLayoutArchive.discard(context, imported.first)
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val request = exporting
        exporting = null
        if (uri != null && request != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                        if (request.icp != null) output.write(request.icp.toByteArray())
                        else InputLayoutArchive.write(context, output, request.layout, request.bindings)
                    }
                }.isSuccess
            }
            if (!saved) error = context.getString(R.string.input_save_failed)
        }
    }
    fun export(request: LayoutExport) {
        format = null
        exporting = request
        exporter.launch(if (request.icp == null) InputLayoutArchive.fileName(request.layout) else InputLayoutFile.fileName(request.layout))
    }
    fun exportLayout(saved: SavedInputLayout) {
        val actions = mapping(saved)
        val metrics = inputDisplayMetrics(context, role)
        val icp = InputLayoutFile.export(saved, actions, metrics.widthPixels, metrics.heightPixels)
        val request = LayoutExport(saved, actions, icp)
        if (icp == null) export(request) else format = request
    }
    fun importLayout() = importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
    fun rename(title: Int, name: String, save: (String) -> Unit) {
        naming = InputNameRequest(title, name) { value, _, _ -> save(value) }
    }
    fun newProfile(copy: Boolean) {
        naming = InputNameRequest(if (copy) R.string.input_copy_profile else R.string.input_new_profile,
            if (copy) profileLabel(context, profile) else "", library.profiles.map { it.id to profileLabel(context, it) }, profileId, offerSharing = true) { name, source, shared ->
            val id = newInputId()
            if (update { it.duplicateProfile(source, name, id, sharePhysical = shared) }) { profileId = id; go(InputPage.PROFILE) }
        }
    }
    fun editPart(nextRole: InputRole) { role = nextRole; bindingsTab = 0; go(InputPage.SOURCE) }
    val pageFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    val slider = Modifier.focusProperties { canFocus = inputMode.inputMode == androidx.compose.ui.input.InputMode.Keyboard }
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(page, role, profileId, edit != null, surface) {
        if (!settled) { settled = true; return@LaunchedEffect }
        if (surface || inputMode.inputMode != androidx.compose.ui.input.InputMode.Keyboard) return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        runCatching { pageFocus.requestFocus() }
    }
    val editing = edit
    Box(Modifier.focusRequester(pageFocus).focusGroup()) {
    if (editing != null) {
        val b = library.preset(editing.preset)
        var elementProperties by remember(editing) { mutableStateOf(editing.element) }
        val current = editing.element?.let { if (editing.click) b.clickAction(it) else b.action(it) }
            ?: editing.key?.let { k -> b.keys.firstOrNull { it.key == k }?.action ?: InputAction.Disabled }
            ?: b.controls[editing.control] ?: InputAction.Native()
        InputActionEditor(editing.control, current, if (editing.click) stringResource(R.string.input_click_name, editing.element!!.name)
            else editing.element?.name ?: editing.key?.label ?: editing.control.label,
            properties = { action -> if (!editing.click) elementProperties?.let { e -> InputElementProperties(e, action) { elementProperties = it } } },
            onBack = { edit = null }, element = editing.element, nativeTargets = editing.key == null, click = editing.click,
            detail = if (library.usersOfBindings(b.id).size > 1) stringResource(R.string.input_shared_detail, b.name, library.usersOfBindings(b.id).size)
                else "${profileLabel(context, profile)} · ${roleLabel(role)}", onSave = { action ->
                if (update { l ->
                    val currentPreset = l.preset(editing.preset)
                    val geometry = if (!editing.click && elementProperties != null && layout != null) l.withLayout(layout.copy(elements = layout.elements.map {
                        if (it.id == elementProperties!!.id) elementProperties!!.copy(name = elementProperties!!.name.trim().ifBlank { it.name })
                            .withBindingLabel(context, action, PadKit.forOverlay(context, layout)) else it
                    })) else l
                    geometry.withPreset(when {
                    editing.element != null && editing.click -> currentPreset.copy(clicks = currentPreset.clicks + (editing.element.id to action))
                    editing.element != null -> currentPreset.copy(elements = currentPreset.elements + (editing.element.id to action))
                    editing.key != null -> currentPreset.copy(keys = currentPreset.keys.filterNot { it.key == editing.key } + PhysicalInputBinding(editing.key, action))
                    else -> currentPreset.copy(controls = currentPreset.controls + (editing.control to action))
                }) }) edit = null
            })
    } else if (!surface && page == InputPage.BUTTONS) {
        InputButtonsPane(profile.binding(InputRole.PHYSICAL), profileLabel(context, profile), null, onBack = ::back, onChanged = { library = InputLibraries.read(context); onChanged() },
            onMore = { role = InputRole.PHYSICAL; bindingsTab = 2; go(InputPage.SOURCE) })
    } else if (!surface) key(page, profileId, role) {
        val title = when (page) {
            InputPage.HOME -> if (embedded) null else stringResource(R.string.input_hub)
            InputPage.PROFILE -> profileLabel(context, profile)
            InputPage.BUTTONS -> stringResource(R.string.flow_buttons)
            InputPage.SOURCE -> roleLabel(role)
            InputPage.LAYOUTS -> stringResource(R.string.layouts_title)
            InputPage.REUSE -> stringResource(R.string.input_use_settings_from)
        }
        val subtitle = when (page) {
            InputPage.HOME -> if (inSession) stringResource(R.string.flow_shared_defaults) else null
            InputPage.SOURCE -> profileLabel(context, profile)
            InputPage.LAYOUTS, InputPage.REUSE -> layoutScope?.game?.second ?: "${profileLabel(context, profile)} · ${roleLabel(role)}"
            else -> null
        }
        SettingsPage(host, title = null, onBack = ::back, showBack = title != null, compactLayout = true,
            header = {
                if (title != null) Column {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
                }
            }) {
            when (page) {
                InputPage.HOME -> {
                    val current = library.activeId(desktop)
                    val main = library.activeLayout(desktop, InputRole.PRIMARY)
                    fun openMain() {
                        profileId = current
                        role = InputRole.PRIMARY
                    }
                    if (!inSession) LayoutShortcuts(main?.let { layoutLabel(it, InputRole.PRIMARY) } ?: profileLabel(context, library.profile(current)),
                        if (main?.editable == true) ({ openMain(); surface = true }) else null,
                        { openMain(); layoutParent = InputPage.HOME; go(InputPage.LAYOUTS) })
                    if (embedded && SessionPrefs.cursorSizeAvailable(context)) SettingsGroup(stringResource(R.string.drawer_section_mouse)) {
                        ChoiceRow(
                            host, "cursor-size", stringResource(R.string.perf_cursor_size),
                            stringResource(R.string.perf_cursor_size_hint),
                            listOf(100, 150, 200, 300).map { it to "$it%" }, cursorSizePercent,
                            onPick = { percent ->
                                SessionPrefs.setCursorSizePercent(context, percent)
                                cursorSizePercent = percent
                            },
                        )
                    }
                    if (InputLibraries.hasPendingScreenKeyMigration(context)) InputHint(stringResource(R.string.input_import_failed))
                    if (InputLibraries.hasLibraryRecovery(context)) InputHint(stringResource(R.string.input_library_recovery_saved))
                    if (library.profiles.any { it.id.startsWith("migrated.screenkeys.") }) Text(stringResource(R.string.input_imported_keys_hint),
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SettingsGroup(stringResource(R.string.input_profiles)) {
                        for (p in library.profiles.sortedByDescending { it.id == current }) {
                            val pinned = library.games.values.count { it.profile == p.id }
                            val inGame = library.activeId(false) == p.id
                            val inDesktop = library.activeId(true) == p.id
                            val uses = listOfNotNull(when {
                                inGame && inDesktop -> stringResource(R.string.flow_in_use_both)
                                inGame -> stringResource(R.string.flow_in_use_game)
                                inDesktop -> stringResource(R.string.flow_in_use_desktop)
                                else -> null
                            }, when {
                                !inGame && !inDesktop && p.id == library.steam && p.id == library.desktop -> stringResource(R.string.input_default_both)
                                !inGame && p.id == library.steam -> stringResource(R.string.input_default_game)
                                !inDesktop && p.id == library.desktop -> stringResource(R.string.input_default_desktop)
                                else -> null
                            }, if (pinned > 0) stringResource(R.string.flow_used_games, pinned) else null)
                            InputNavigationRow(profileLabel(context, p), uses.joinToString(" · ").ifEmpty { null }, Modifier.testTag("input-profile-${p.id}")) { profileId = p.id; go(InputPage.PROFILE) }
                        }
                        for (desktop in listOf(true, false)) {
                            val selection = library.selection(desktop)
                            if (selection.profile != InputProfiles.AUTO && library.activeId(desktop) != library.defaultId(desktop) || library.mixed(desktop)) InputHint(stringResource(R.string.flow_mode_override_hint,
                                stringResource(if (desktop) R.string.input_desktop_mode else R.string.input_game_mode)))
                        }
                        PadTextButton(onClick = { newProfile(false) }, modifier = Modifier.padding(8.dp)) { Text(stringResource(R.string.input_new_profile)) }
                    }
                    if (library.games.isNotEmpty()) SettingsGroup(stringResource(R.string.flow_games)) {
                        InputHint(stringResource(R.string.flow_games_hint))
                        for ((key, game) in library.games.entries.sortedBy { it.value.name.lowercase() }) {
                            val pinned = game.profile?.let { id -> library.profiles.firstOrNull { it.id == id }?.let { profileLabel(context, it) } }
                            val changes = library.gameChanges(false, key)
                            ActionRow(game.name, listOfNotNull(pinned, if (changes > 0) stringResource(R.string.flow_changes_count, changes) else null,
                                game.deadZone?.let { stringResource(R.string.ctrl_dead_zone) + " " + stringResource(R.string.ctrl_percent, it) })
                                .joinToString(" · ").ifEmpty { null }, stringResource(R.string.flow_clear), { confirmation = InputConfirmation(context.getString(R.string.flow_clear_title, game.name), context.getString(R.string.flow_clear_body, game.name)) { update { it.resetGame(key) } } },
                                modifier = Modifier.testTag("input-game-$key"))
                        }
                    }
                    SettingsGroup(stringResource(R.string.flow_touch_controls)) {
                        ToggleRow(host, "corner-tap", stringResource(R.string.input_corner_tap), null, rememberDrawerCornerTap()) {
                            SessionPrefs.setDrawerCornerTap(context, it)
                            onChanged()
                        }
                        ToggleRow(host, "steam-menu-swipes", stringResource(R.string.input_steam_menu_swipes),
                            stringResource(R.string.input_steam_menu_swipes_hint), rememberSteamMenuSwipes()) {
                            SessionPrefs.setSteamMenuSwipes(context, it)
                            onChanged()
                        }
                        var momentum by remember { mutableStateOf(ControllerPrefs.trackpadMomentum(context)) }
                        ToggleRow(host, "trackpad-momentum", stringResource(R.string.input_trackpad_momentum),
                            stringResource(R.string.input_trackpad_momentum_hint), momentum) {
                            ControllerPrefs.setTrackpadMomentum(context, it)
                            momentum = it
                            onChanged()
                        }
                        if (!inSession) {
                            var touch by remember { mutableStateOf(ControllerPrefs.read(context)) }
                            SliderRow(stringResource(R.string.flow_size_overall), null, touch.size, ControllerPrefs.sizes.first()..ControllerPrefs.sizes.last(), step = 5, modifier = slider,
                                format = { "$it%" }) { ControllerPrefs.setSize(context, it); touch = ControllerPrefs.read(context); onChanged() }
                            SliderRow(stringResource(R.string.ctrl_opacity), null, touch.onScreenOpacity, ControllerPrefs.onScreenOpacityRange, step = 5, modifier = slider,
                                format = { "$it%" }) { ControllerPrefs.setOnScreenOpacity(context, it); touch = ControllerPrefs.read(context); onChanged() }
                        }
                    }
                    SettingsGroup(stringResource(R.string.input_device_settings)) {
                        ToggleRow(host, "controller-virtual-haptics", stringResource(R.string.ctrl_virtual_haptics),
                            stringResource(R.string.ctrl_virtual_haptics_hint), controller.virtualHaptics) {
                            ControllerPrefs.setVirtualHaptics(context, it); onChanged()
                        }
                        ToggleRow(host, "controller-rumble", stringResource(R.string.ctrl_rumble), null, controller.rumble) { ControllerPrefs.setRumble(context, it); onChanged() }
                        if (controller.rumble) {
                            val offLabel = stringResource(R.string.input_haptics_off)
                            SliderRow(stringResource(R.string.ctrl_rumble_left_min),
                                stringResource(R.string.ctrl_rumble_min_hint, controller.rumbleLeftMin, controller.rumbleLeftMax),
                                controller.rumbleLeftMin, 0..255, step = 5, format = { "$it" },
                                modifier = slider.testTag("setting-rumble-left-min")) { v ->
                                ControllerPrefs.setRumbleLeftRange(context, v, maxOf(v, controller.rumbleLeftMax)); onChanged()
                            }
                            SliderRow(stringResource(R.string.ctrl_rumble_left_max), stringResource(R.string.ctrl_rumble_max_hint),
                                controller.rumbleLeftMax, 0..255, step = 5, format = { if (it == 0) offLabel else "$it" },
                                modifier = slider.testTag("setting-rumble-left-max")) { v ->
                                ControllerPrefs.setRumbleLeftRange(context, minOf(controller.rumbleLeftMin, v), v); onChanged()
                            }
                            SliderRow(stringResource(R.string.ctrl_rumble_right_min),
                                stringResource(R.string.ctrl_rumble_min_hint, controller.rumbleRightMin, controller.rumbleRightMax),
                                controller.rumbleRightMin, 0..255, step = 5, format = { "$it" },
                                modifier = slider.testTag("setting-rumble-right-min")) { v ->
                                ControllerPrefs.setRumbleRightRange(context, v, maxOf(v, controller.rumbleRightMax)); onChanged()
                            }
                            SliderRow(stringResource(R.string.ctrl_rumble_right_max), stringResource(R.string.ctrl_rumble_max_hint),
                                controller.rumbleRightMax, 0..255, step = 5, format = { if (it == 0) offLabel else "$it" },
                                modifier = slider.testTag("setting-rumble-right-max")) { v ->
                                ControllerPrefs.setRumbleRightRange(context, minOf(controller.rumbleRightMin, v), v); onChanged()
                            }
                        }
                        ChoiceRow(host, "controller-dead-zone", stringResource(R.string.ctrl_dead_zone), null, ControllerPrefs.deadZones.map { it to stringResource(R.string.ctrl_percent, it) }, controller.deadZone) { ControllerPrefs.setDeadZone(context, it); onChanged() }
                        ToggleRow(host, "controller-joycon-vr", stringResource(R.string.ctrl_joycon_vr), stringResource(R.string.ctrl_joycon_vr_hint), controller.joyConVr) { ControllerPrefs.setJoyConVr(context, it); onChanged() }
                    }
                    SettingsGroup(stringResource(R.string.shortcuts_title)) { PhysicalShortcutRows() }
                    SettingsGroup(stringResource(R.string.input_latency)) {
                        var measuring by remember { mutableStateOf(InputTiming.enabled) }
                        var timing by remember { mutableStateOf(InputTiming.report()) }
                        InputHint(stringResource(R.string.input_latency_hint))
                        ToggleRow(host, "input-measure", stringResource(R.string.input_measure), null, measuring) { measuring = it; InputTiming.enabled = it; if (it) InputTiming.reset() }
                        var reading by remember { mutableStateOf(false) }
                        ActionRow(stringResource(R.string.input_measurements), stringResource(R.string.input_measure_instructions),
                            stringResource(R.string.input_read_timing), { timing = InputTiming.report(); reading = true })
                        if (reading) AlertDialog(onDismissRequest = { reading = false }, title = { Text(stringResource(R.string.input_measurements)) },
                            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(timing)
                                Text(stringResource(R.string.input_measure_instructions), style = MaterialTheme.typography.bodySmall)
                            } }, confirmButton = { PadTextButton(onClick = { reading = false }) { Text(stringResource(R.string.common_close)) } })
                    }
                }
                InputPage.PROFILE -> {
                    val uses = when {
                        library.steam == profileId && library.desktop == profileId -> "both"
                        library.steam == profileId -> "game"
                        library.desktop == profileId -> "desktop"
                        else -> "none"
                    }
                    fun applyDefault(l: InputLibrary, pick: String) =
                        l.copy(steam = if (pick == "game" || pick == "both") profileId else if (l.steam == profileId) InputProfile.GAME else l.steam,
                            desktop = if (pick == "desktop" || pick == "both") profileId else if (l.desktop == profileId) InputProfile.DESKTOP else l.desktop)
                    fun usesIn(l: InputLibrary) = when {
                        l.steam == profileId && l.desktop == profileId -> "both"
                        l.steam == profileId -> "game"
                        l.desktop == profileId -> "desktop"
                        else -> "none"
                    }
                    // A built-in profile is the fallback for its own mode, so it can't give that mode up.
                    val defaults = listOf("game" to stringResource(R.string.input_game_mode), "desktop" to stringResource(R.string.input_desktop_mode),
                        "both" to stringResource(R.string.flow_both_modes), "none" to stringResource(R.string.flow_no_mode))
                        .filter { (pick, _) -> pick == uses || usesIn(applyDefault(library, pick)) == pick }
                    SettingsGroup(stringResource(R.string.flow_touch_controls)) {
                        for (r in listOf(InputRole.PRIMARY, InputRole.SECONDARY)) {
                            InputNavigationRow(if (r == InputRole.PRIMARY) stringResource(R.string.flow_layout) else roleLabel(r), library.layout(profileId, r)?.let { layoutLabel(it, r) },
                                Modifier.testTag("input-part-${r.name.lowercase()}"), leading = {
                                    library.layout(profileId, r)?.let { InputLayoutThumbnail(it, r) }
                                }) { editPart(r) }
                        }
                    }
                    SettingsGroup(stringResource(R.string.input_physical)) {
                        InputNavigationRow(stringResource(R.string.flow_buttons), stringResource(R.string.input_physical_hint),
                            Modifier.testTag("input-part-physical")) { role = InputRole.PHYSICAL; go(InputPage.BUTTONS) }
                    }
                    ChoiceRow(host, "profile-default", stringResource(R.string.flow_default_for), null, defaults, uses) { pick ->
                        update { applyDefault(it, pick) }
                    }
                    Spacer(Modifier.height(16.dp))
                    Actions {
                        SecondaryButton(stringResource(R.string.input_rename)) { rename(R.string.input_rename, profile.name) { name -> update { it.withProfile(profile.copy(name = name)) } } }
                        SecondaryButton(stringResource(R.string.input_copy_profile)) { newProfile(true) }
                        SecondaryButton(stringResource(R.string.input_reset_actions)) {
                            confirmation = InputConfirmation(context.getString(R.string.input_reset_actions), context.getString(R.string.input_reset_profile_detail, profileLabel(context, profile))) { update { it.resetProfile(profileId) } }
                        }
                        if (profileId !in listOf(InputProfile.GAME, InputProfile.DESKTOP)) SecondaryButton(stringResource(R.string.input_delete)) {
                            confirmation = InputConfirmation(context.getString(R.string.input_delete), context.getString(R.string.input_delete_profile_detail, profileLabel(context, profile))) {
                                if (update { it.removeProfile(profileId) }) { profileId = InputProfile.GAME; go(InputPage.HOME) }
                            }
                        }
                    }
                }
                InputPage.SOURCE -> {
                    if (layout != null) SettingsGroup(stringResource(R.string.ctrl_layout)) {
                        if (layout.editable) InputNavigationRow(stringResource(R.string.input_edit_layout), layoutLabel(layout, role), Modifier.testTag("input-surface-${role.name.lowercase()}")) { surface = true }
                        else InputHint(layout.name)
                        InputNavigationRow(stringResource(R.string.layouts_title), stringResource(R.string.input_saved_layouts_hint)) {
                            layoutParent = InputPage.SOURCE
                            go(InputPage.LAYOUTS)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PadTextButton(onClick = ::importLayout, modifier = Modifier.weight(1f).testTag("input-source-import")) {
                                Text(stringResource(R.string.boot_movie_import))
                            }
                            if (layout.editable) PadTextButton(onClick = { exportLayout(layout) }, modifier = Modifier.weight(1f).testTag("input-source-export")) {
                                Text(stringResource(R.string.screen_key_layout_export))
                            }
                        }
                        if (layout.editable) {
                            if (PadKit.forOverlay(context, layout).let { kit -> role != InputRole.PRIMARY || kit == null || layout.elements.any { !kit.artwork(it) || it.stickShape == InputStickShape.DPAD } }) {
                                InputColorRow(host, layout.style.tint) { color -> update { it.withLayout(layout.copy(style = layout.style.copy(tint = color))) } }
                            }
                            if (!library.isGameOwnedLayout(layout.id)) {
                                SliderRow(stringResource(R.string.ctrl_opacity), null, layout.style.opacity, 1..100,
                                    format = { "$it%" }, modifier = slider.testTag("input-layout-opacity")) { opacity ->
                                    update { current ->
                                        val saved = current.layouts.firstOrNull { it.id == layout.id }
                                        if (saved == null || current.isGameOwnedLayout(saved.id)) current
                                        else current.withLayout(saved.copy(style = saved.style.copy(opacity = opacity)))
                                    }
                                }
                            }
                        }
                        if (role == InputRole.SECONDARY) InputHint(stringResource(R.string.flow_second_screen_hint))
                    }
                    SettingsGroup(stringResource(R.string.input_assign_actions)) {
                        val users = library.usersOfBindings(preset.id)
                        if (users.size > 1) InputHint(stringResource(R.string.input_shared_with, users.filterNot { it.id == profileId }.joinToString { profileLabel(context, it) }))
                        val elements = layout?.takeIf { it.editable }?.elements
                        if (elements != null) {
                            if (elements.isEmpty()) InputHint(stringResource(R.string.input_empty_elements))
                            for (e in elements) {
                                InputNavigationRow(e.name, actionLabel(preset.action(e)), Modifier.testTag("input-element-${e.id}")) { edit = InputBindingEdit(preset.id, e.control, e) }
                                if (e.hasClick) InputNavigationRow(stringResource(R.string.input_click_name, e.name), actionLabel(preset.clickAction(e)), Modifier.testTag("input-click-${e.id}")) { edit = InputBindingEdit(preset.id, InputControl.A, e, click = true) }
                            }
                        } else {
                            Box(Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
                            SheetChips(listOf(stringResource(R.string.input_buttons), stringResource(R.string.input_axes)) +
                                if (preset.physical) listOf(stringResource(R.string.input_extra_keys)) else emptyList(), bindingsTab) { bindingsTab = it }
                            }
                            val controls = InputControl.padControls.asList()
                            if (bindingsTab != 2) InputControlGrid(preset, controls, bindingsTab == 1) { edit = InputBindingEdit(preset.id, it) }
                            else {
                                for (b in preset.keys) {
                                    InputNavigationRow(b.key.label, actionLabel(b.action)) { edit = InputBindingEdit(preset.id, InputControl.A, key = b.key) }
                                    PadTextButton(onClick = { update { it.withPreset(preset.copy(keys = preset.keys - b)) } }) { Text(stringResource(R.string.input_remove_binding)) }
                                }
                                InputNavigationRow(stringResource(R.string.input_capture), stringResource(R.string.input_capture_hint)) { capture = true }
                            }
                        }
                    }
                    SettingsGroup(stringResource(R.string.input_reuse)) {
                        InputNavigationRow(stringResource(R.string.input_use_settings_from), stringResource(R.string.input_reuse_hint)) { go(InputPage.REUSE) }
                        if (library.usersOfBindings(preset.id).size > 1 || layout?.let { it.editable && library.usersOfLayout(it.id).size > 1 } == true)
                            InputNavigationRow(stringResource(R.string.input_make_independent), stringResource(R.string.input_independent_hint), Modifier.testTag("input-make-independent")) {
                                update { it.usePart(profileId, role, profileId, shared = false) }
                            }
                    }
                }
                InputPage.LAYOUTS -> {
                    var community by remember { mutableStateOf(false) }
                    Box(Modifier.padding(top = 6.dp, bottom = 2.dp)) {
                        SheetChips(listOf(stringResource(R.string.flow_mine), stringResource(R.string.flow_community)), if (community) 1 else 0) { community = it == 1 }
                    }
                    if (community) CommunityLayouts(role) { imported ->
                        if (useImported(imported)) community = false
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            PadTextButton(onClick = { naming = InputNameRequest(R.string.input_new_layout, "") { name, _, _ ->
                                val created = SavedInputLayout(newInputId(), name, screen = if (role == InputRole.PRIMARY) InputLayoutScreen.MAIN else InputLayoutScreen.SECONDARY)
                                if (useImported(created to SavedInputBindings(newInputId(), name, false, created.id))) {
                                    editingLayout = created
                                    surface = true
                                }
                            } }, modifier = Modifier.weight(1f).testTag("input-layout-new")) { Text(stringResource(R.string.input_new_layout)) }
                            PadTextButton(onClick = ::importLayout, modifier = Modifier.weight(1f).testTag("input-layout-import")) {
                                Text(stringResource(R.string.boot_movie_import))
                            }
                        }
                        val recent = addedLayout?.let { id -> library.layouts.find { it.id == id } }
                        val available = (listOfNotNull(recent, layout) + library.sharedLayouts(role)).distinctBy { it.id }
                        for (saved in available) key(saved.id) {
                            val label = layoutLabel(saved, role)
                            val used = library.usersOfLayout(saved.id).isNotEmpty() ||
                                library.bindings.any { it.layoutId == saved.id && library.selectedBindings(it.id) }
                            InputLayoutRow(saved, role, saved.id == layout?.id,
                                onEdit = { editingLayout = saved; surface = true },
                                onRename = {
                                    rename(R.string.input_rename, label) { name ->
                                        if (name == label) return@rename
                                        update { l ->
                                            val game = layoutScope?.game?.takeIf { saved.id == layout?.id && saved.editable }
                                            if (game == null) l.withLayout(saved.copy(name = name))
                                            else GameInputEdit(layoutScope.desktop, game.first, game.second, role).apply(l) { own, part ->
                                                own.withLayout(own.layouts.single { it.id == part.layout }.copy(name = name))
                                            }
                                        }
                                    }
                                },
                                onExport = { exportLayout(saved) },
                                onDelete = if (used) null else ({
                                    confirmation = InputConfirmation(context.getString(R.string.input_delete),
                                        context.getString(R.string.input_delete_layout_detail, saved.name)) { update { it.removeLayout(saved.id) } }
                                })) {
                                reuse = InputReuseRequest(label, layoutOnly = true) { shared ->
                                    if (activeScope != null) {
                                        if (update { activeScope.apply(it, saved, mapping(saved), shared) }) addedLayout = null
                                    } else if (update { it.useLayout(profileId, role, saved.id, shared) }) go(InputPage.SOURCE)
                                }
                            }
                        }
                    }
                }
                InputPage.BUTTONS -> Unit
                InputPage.REUSE -> {
                    InputHint(stringResource(R.string.input_reuse_explanation, roleLabel(role)))
                    SettingsGroup(stringResource(R.string.input_profiles)) {
                        for (p in library.profiles.filterNot { it.id == profileId }) InputNavigationRow(profileLabel(context, p), library.layout(p.id, role)?.name) {
                            reuse = InputReuseRequest(profileLabel(context, p), layoutOnly = false) { shared -> if (update { it.usePart(profileId, role, p.id, shared) }) go(InputPage.SOURCE) }
                        }
                    }
                }

            }
        }
    }
    }
    format?.let { request ->
        InputForm(layoutLabel(request.layout, role), { format = null }) {
            InputNavigationRow("DroidDeck · .ddlayout", stringResource(R.string.layout_full),
                Modifier.testTag("layout-format-native")) { export(request.copy(icp = null)) }
            InputNavigationRow("Winlator · .icp", stringResource(R.string.layout_keys_only),
                Modifier.testTag("layout-format-icp")) { export(request) }
        }
    }
    if (capture) InputCaptureDialog(onDismiss = { capture = false }) { capture = false; edit = InputBindingEdit(preset.id, InputControl.A, key = it) }
    if (surface) {
        val target = requireNotNull(editingLayout ?: layout)
        val actionSet = remember(target.id) { mapping(target) }
        val game = layoutScope?.game?.takeIf { target.id == layout?.id }
        val owner = library.usersOfBindings(actionSet.id).firstOrNull()
        InputSurfaceDialog(profileId, onDismiss = {
            surface = false
            editingLayout = null
            library = InputLibraries.read(context)
        }, onChanged = { library = InputLibraries.read(context); onChanged() },
            role = role, layoutId = target.id, bindingsId = actionSet.id,
            scope = game?.second ?: owner?.let { profileLabel(context, it) } ?: target.name,
            gameEdit = game?.let { GameInputEdit(layoutScope.desktop, it.first, it.second, role) })
    }
    naming?.let { request -> key(request) { InputNameDialog(request) { naming = null } } }
    reuse?.let { request -> key(request) { InputReuseDialog(request, { reuse = null }, layoutScope?.game?.second) } }
    confirmation?.let { request -> AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(request.title) },
        text = { Text(request.detail) }, confirmButton = { PadTextButton(onClick = { confirmation = null; request.action() }) { Text(stringResource(R.string.common_ok)) } },
        dismissButton = { PadTextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.common_cancel)) } }) }
    error?.let { message -> AlertDialog(onDismissRequest = { error = null }, title = { Text(stringResource(R.string.input_save_failed)) },
        text = { Text(message) }, confirmButton = { PadTextButton(onClick = { error = null }) { Text(stringResource(R.string.common_ok)) } }) }
}

@Composable
private fun InputForm(title: String, dismiss: () -> Unit, saveLabel: String? = null, enabled: Boolean = true,
    save: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        InputSideSheet(dismiss) {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    PadTextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) }
                    if (saveLabel != null) PrimaryButton(saveLabel, compact = true, enabled = enabled, onClick = save)
                }
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
            }
        }
    }
}

@Composable
private fun InputNameDialog(request: InputNameRequest, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(request.initial) }
    var source by remember { mutableStateOf(request.source) }
    var shared by remember { mutableStateOf(false) }
    val host = rememberMenuHost()
    fun save() {
        if (name.isBlank()) return
        request.save(name.trim(), source, shared)
        onDismiss()
    }
    InputForm(stringResource(request.title).removePrefix("+ "), onDismiss, stringResource(R.string.gesture_save_changes),
        name.isNotBlank(), ::save) {
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        OutlinedTextField(name, { name = it.take(80) }, label = { Text(stringResource(R.string.input_name)) },
            singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("input-name"),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { save() }))
        if (request.sources.isNotEmpty()) ChoiceRow(host, "input-copy-source", stringResource(R.string.input_start_from),
            null, request.sources, source) { source = it }
        if (request.offerSharing) {
            Row(Modifier.fillMaxWidth().focusRow(role = Role.Checkbox, checked = shared) { shared = !shared }
                .testTag("input-share-physical").padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.layout_share_pad), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                ToggleSwitch(shared, modifier = Modifier.focusProperties { canFocus = false }) { shared = it }
            }
            InputHint(stringResource(if (shared) R.string.layout_shared else R.string.layout_independent))
        }
    }
}

@Composable
private fun InputReuseDialog(request: InputReuseRequest, onDismiss: () -> Unit, game: String? = null) {
    var shared by remember { mutableStateOf(false) }
    InputForm(request.name, onDismiss, stringResource(R.string.common_ok), save = { request.apply(shared); onDismiss() }) {
        if (game != null) {
            Text(game, color = MaterialTheme.colorScheme.primary)
            InputHint(stringResource(R.string.layout_for_game))
        } else {
            for (link in listOf(false, true)) Row(Modifier.fillMaxWidth().focusRow(role = Role.RadioButton,
                checked = shared == link) { shared = link }.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RadioButton(shared == link, null)
                Text(stringResource(if (link) R.string.input_keep_shared else R.string.input_independent_copy))
            }
            InputHint(stringResource(when {
                !shared -> R.string.layout_independent
                request.layoutOnly -> R.string.layout_linked
                else -> R.string.input_reuse_part_detail
            }))
        }
    }
}
@Composable
private fun InputControlGrid(preset: SavedInputBindings, available: List<InputControl>, axes: Boolean, onPick: (InputControl) -> Unit) {
    val controls = available.filter { (it.dimensions == 2 || it == InputControl.LT || it == InputControl.RT) == axes }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(12.dp)) {
        val columns = if (maxWidth < 480.dp) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in controls.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (control in row) OutlinedCard(onClick = { onPick(control) }, modifier = Modifier.weight(1f).controllerConfirm { onPick(control) }.testTag("input-binding-${control.id}")) {
                    Column(Modifier.padding(12.dp).heightIn(min = 48.dp)) {
                        Text(control.label, style = MaterialTheme.typography.titleMedium)
                        Text(actionLabel(preset.controls[control] ?: InputAction.Native()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun InputNavigationRow(title: String, detail: String?, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().focusRow(RoundedCornerShape(0.dp), onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("›", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun quickButtonLabel(button: InputCommand) = when (button) {
    InputCommand.STEAM -> R.string.ctrl_steam_button
    InputCommand.QUICK_ACCESS -> R.string.ctrl_qam_button
    else -> R.string.ctrl_keyboard_button
}

@Suppress("DEPRECATION")
internal fun inputDisplayMetrics(context: Context, role: InputRole): DisplayMetrics = DisplayMetrics().also { metrics ->
    (context.findActivity() as? com.droiddeck.launcher.SessionActivity)?.inputEditorDisplay(role)?.getRealMetrics(metrics)
        ?: metrics.setTo(context.resources.displayMetrics)
}

private fun layoutFileName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0)?.substringBeforeLast('.')?.trim()?.takeIf { it.isNotEmpty() } else null
    }
}.getOrNull()

@Composable
internal fun roleLabel(role: InputRole) = stringResource(when (role) {
    InputRole.PHYSICAL -> R.string.input_physical; InputRole.PRIMARY -> R.string.input_primary; InputRole.SECONDARY -> R.string.input_secondary
})

@Composable
private fun InputHint(text: String) {
    Text(text, Modifier.padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
