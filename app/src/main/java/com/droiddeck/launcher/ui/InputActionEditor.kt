package com.droiddeck.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*

/** The action being edited, with what each kind of action was set to so switching kinds and back loses nothing. */
internal class InputActionDraft(initial: InputAction) {
    var action by mutableStateOf(initial)
    private val drafts = mutableMapOf<String, InputAction>()
    var localType by mutableStateOf(typeOf(initial).takeUnless { it == "native" || it == "disabled" } ?: "keys")
        private set

    fun switch(type: String, initial: () -> InputAction) {
        select(if (typeOf(action) == type) action else drafts[type] ?: initial())
    }

    fun select(next: InputAction) {
        drafts[typeOf(action)] = action
        action = next
        val type = typeOf(next)
        if (type != "native" && type != "disabled") localType = type
    }

    companion object {
        fun typeOf(action: InputAction): String = when (action) {
            is InputAction.Native -> "native"; InputAction.Disabled -> "disabled"
            is InputAction.MouseButton -> "mouse"; is InputAction.Command -> "command"
            is InputAction.Pointer -> "pointer"; is InputAction.Scroll -> "scroll"
            is InputAction.Directions -> "directions"; is InputAction.Keys -> "keys"
        }
    }
}

internal fun InputAction.validAs(control: InputControl, element: InputSurfaceElement?, click: Boolean) =
    if (click) validForClick() else if (element != null) validFor(element) else validFor(control)

@Composable
internal fun InputTabs(labels: List<String>, active: Int, tags: List<String> = emptyList(), onPick: (Int) -> Unit) {
    val bounds = remember(labels) { mutableStateMapOf<Int, Rect>() }
    val colors = MaterialTheme.colorScheme
    val tint = rememberUpdatedState(LocalPalette.current.signal)
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val style = LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widths = remember(labels, style, measurer, density) {
        labels.map { with(density) { maxOf(48.dp, measurer.measure(it, style, maxLines = 1).size.width.toDp() + 14.dp) } }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.background, Shape12).padding(2.dp)) {
        val space = (maxWidth - widths.reduce { a, b -> a + b }).coerceAtLeast(0.dp) / labels.size
        val scroll = rememberScrollState()
        val target = bounds[active]
        LaunchedEffect(active, target, scroll.maxValue) {
            if (target != null && scroll.maxValue > 0) {
                val offset = (target.center.x - constraints.maxWidth / 2).toInt()
                scroll.animateScrollTo(offset.coerceIn(0, scroll.maxValue), Motion.tw(230))
            }
        }
        Box(Modifier.horizontalScroll(scroll)) {
            Row(Modifier.selectableGroup()) {
                labels.forEachIndexed { i, label ->
                    val on = active == i
                    val color by animateColorAsState(if (on && keyboard) tint.value else if (on) colors.onSurface else colors.onSurfaceVariant,
                        Motion.tw(170), label = "tabInk")
                    Box(Modifier.width(widths[i] + space).heightIn(min = 36.dp)
                        .onGloballyPositioned { bounds[i] = it.boundsInParent() }
                        .then(tags.getOrNull(i)?.let { Modifier.testTag(it) } ?: Modifier)
                        .semantics { selected = on }.focusRow(role = Role.Tab) { onPick(i) }
                        .padding(vertical = 3.dp), contentAlignment = Alignment.Center) {
                        Text(label, style = style, color = color, maxLines = 1)
                    }
                }
            }
            ChipGlide(active, target, tint, GlideAxis.Horizontal, corner = 9.dp, fill = .2f, outline = .45f)
        }
    }
}

@Composable
internal fun InputActionEditor(
    control: InputControl, current: InputAction, title: String, onBack: () -> Unit, onSave: (InputAction) -> Unit,
    element: InputSurfaceElement? = null, nativeTargets: Boolean = true, detail: String? = null,
    properties: (@Composable ColumnScope.(InputAction) -> Unit)? = null,
    click: Boolean = false,
) {
    val host = rememberMenuHost()
    val draft = remember(current, title) { InputActionDraft(current) }
    BackHandler(onBack = onBack)
    SettingsPage(host, title, onBack, eyebrow = stringResource(R.string.input_properties), lede = detail,
        action = { PrimaryButton(stringResource(R.string.gesture_save_changes), enabled = draft.action.validAs(control, element, click),
            modifier = Modifier.testTag("input-action-save")) { onSave(draft.action) } }) {
        properties?.invoke(this, draft.action)
        Spacer(Modifier.height(12.dp))
        CompositionLocalProvider(LocalCompactSettings provides true, LocalInputEditor provides true) {
            InputActionFields(host, control, draft, element, nativeTargets, click)
        }
    }
}

/** Where an action goes (the controller, DroidDeck's own input, or nowhere) and its settings. Edits [draft] in place. */
@Composable
internal fun InputActionFields(
    host: MenuHost, control: InputControl, draft: InputActionDraft,
    element: InputSurfaceElement? = null, nativeTargets: Boolean = true, click: Boolean = false,
    kit: PadKit? = null,
) {
    val context = LocalContext.current
    var keys by remember { mutableStateOf(false) }
    var direction by remember { mutableStateOf<Int?>(null) }
    val nativeOptions = remember(control, element, nativeTargets, click) {
        (listOf(InputAction.Native()) + if (nativeTargets) InputControl.entries.map { InputAction.Native(it) } else emptyList())
            .filter { it.validAs(control, element, click) }
    }
    val route = when (draft.action) { is InputAction.Native -> 0; InputAction.Disabled -> 2; else -> 1 }
    val labels = listOf(stringResource(R.string.flow_route_pad), stringResource(R.string.flow_route_keys), stringResource(R.string.flow_route_none))
    val pick: (Int) -> Unit = {
        when (it) {
            0 -> draft.switch("native") { nativeOptions.firstOrNull() ?: InputAction.Disabled }
            2 -> draft.switch("disabled") { InputAction.Disabled }
            else -> draft.switch(draft.localType) { InputAction.Keys(listOf(28)) }
        }
    }
    val dense = LocalInputEditor.current
    if (dense) InputTabs(labels, route, onPick = pick)
    else SheetChips(labels, route, width = 64.dp, onPick = pick)
    if (!dense) Spacer(Modifier.height(16.dp))
    when (route) {
        0 -> MappingGroup(stringResource(R.string.flow_route_pad)) {
            ChoiceRow(host, "native-target", stringResource(R.string.flow_acts_as), if (dense) null else stringResource(R.string.input_controller_route_hint),
                nativeOptions.map { option ->
                    val label = option.target?.let { kit?.label(it) ?: it.label }
                        ?: if (nativeTargets) stringResource(R.string.flow_as_itself,
                            if (element?.dpadPiece == true) stringResource(R.string.input_element_dpad) else kit?.label(control) ?: control.label)
                        else stringResource(R.string.input_normal_binding)
                    option to label
                },
                draft.action as InputAction.Native) { draft.action = it }
        }
        2 -> Text(stringResource(R.string.input_disabled_hint), Modifier.padding(if (dense) 6.dp else 16.dp))
        else -> {
            val types = listOf("keys" to stringResource(R.string.input_keys), "mouse" to stringResource(R.string.input_mouse_click),
                "command" to stringResource(R.string.input_command)) + if (control.dimensions == 2) listOf(
                "pointer" to stringResource(R.string.input_pointer), "scroll" to stringResource(R.string.input_scroll),
                "directions" to stringResource(R.string.input_direction_keys)) else emptyList()
            val type = when (draft.action) { is InputAction.MouseButton -> "mouse"; is InputAction.Command -> "command";
                is InputAction.Pointer -> "pointer"; is InputAction.Scroll -> "scroll"; is InputAction.Directions -> "directions"; else -> "keys" }
            MappingGroup(stringResource(R.string.input_action)) {
                ChoiceRow(host, "action-type", stringResource(R.string.input_action), null, types, type) {
                    draft.switch(it) { when (it) { "mouse" -> InputAction.MouseButton(272); "command" -> InputAction.Command(InputCommand.MENU);
                        "pointer" -> InputAction.Pointer(); "scroll" -> InputAction.Scroll();
                        "directions" -> InputAction.Directions(103, 106, 108, 105); else -> InputAction.Keys(listOf(28)) } }
                }
                if (!click && draft.action !is InputAction.Pointer && draft.action !is InputAction.Scroll && draft.action !is InputAction.Directions) {
                    val hint = when {
                        control.isTrackpad -> R.string.input_contact_action_hint
                        control.dimensions == 2 -> R.string.input_axis_action_hint
                        control == InputControl.LT || control == InputControl.RT -> R.string.input_trigger_action_hint
                        else -> null
                    }
                    hint?.let { Text(stringResource(it), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                when (val action = draft.action) {
                    is InputAction.Keys -> if (dense) KeyBindingRow(action) { keys = true }
                        else ActionRow(stringResource(R.string.input_keys), actionLabel(action), stringResource(R.string.ctrl_edit), { keys = true })
                    is InputAction.MouseButton -> ChoiceRow(host, "mouse-button", stringResource(R.string.input_mouse_click), null,
                        (272..274).map { it to actionLabel(InputAction.MouseButton(it)) }, action.code) { draft.action = InputAction.MouseButton(it) }
                    is InputAction.Command -> ChoiceRow(host, "command", stringResource(R.string.input_command), null,
                        InputCommand.entries.map { it to commandLabel(it) }, action.command) { draft.action = InputAction.Command(it) }
                    is InputAction.Pointer -> {
                        Text(stringResource(R.string.input_pointer_speed, action.speed.toInt()), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface)
                        Slider(action.speed, { draft.action = action.copy(speed = it) }, valueRange = 100f..3000f, modifier = Modifier.padding(horizontal = 16.dp))
                    }
                    is InputAction.Scroll -> {
                        ChoiceRow(host, "scroll-axis", stringResource(R.string.input_scroll_axis), null,
                            listOf(false to stringResource(R.string.input_vertical), true to stringResource(R.string.input_horizontal)), action.horizontal) {
                            draft.action = action.copy(horizontal = it)
                        }
                        Text(stringResource(R.string.input_scroll_speed, action.speed.toInt()), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface)
                        Slider(action.speed, { draft.action = action.copy(speed = it) }, valueRange = 1f..60f, modifier = Modifier.padding(horizontal = 16.dp))
                    }
                    is InputAction.Directions -> {
                        ToggleRow(host, "direction-diagonals", stringResource(R.string.input_diagonal_keys), stringResource(R.string.input_diagonal_keys_hint), action.diagonals != null) {
                            draft.action = action.copy(diagonals = if (it) action.diagonals ?: listOf(0, 0, 0, 0) else null)
                        }
                        val codes = listOf(action.up, action.right, action.down, action.left) + action.diagonals.orEmpty()
                        val arrows = listOf("↑", "→", "↓", "←", "↗", "↘", "↙", "↖")
                        codes.forEachIndexed { i, code ->
                            ActionRow(arrows[i], if (code == 0) stringResource(if (i < 4) R.string.input_disabled else R.string.input_diagonal_neighbors) else pcKeyLabel(context, code), stringResource(R.string.ctrl_edit), { direction = i })
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
    if (keys) ActionKeyPicker(draft) { keys = false }
    direction?.let { at ->
        val action = draft.action as? InputAction.Directions ?: return@let
        val codes = listOf(action.up, action.right, action.down, action.left) + action.diagonals.orEmpty()
        KeyCombinationPicker(onDismiss = { direction = null }, initial = listOf(codes[at]).filter { it != 0 }, sequence = true, sequenceLimit = 1, allowEmpty = true,
            title = stringResource(R.string.input_direction_keys), confirm = stringResource(R.string.gesture_save_changes), onAdd = {
                val next = codes.toMutableList().also { values -> values[at] = it.firstOrNull() ?: 0 }
                draft.action = InputAction.Directions(next[0], next[1], next[2], next[3], if (action.diagonals != null) next.drop(4) else null); direction = null
            })
    }
}

@Composable
private fun KeyBindingRow(action: InputAction.Keys, edit: () -> Unit) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).background(palette.primary.copy(alpha = .08f), Shape12)
        .testTag("input-edit-keys").focusRow(Shape12, onClick = edit).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.Keyboard, null, Modifier.size(20.dp), tint = palette.primary)
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            action.codes.forEachIndexed { index, code ->
                if (index > 0) Text("+", color = palette.primary)
                Text(pcKeyLabel(context, code), Modifier.background(palette.surface, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).padding(horizontal = 9.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        Icon(Icons.Default.Edit, stringResource(R.string.ctrl_edit), Modifier.size(18.dp), tint = palette.primary)
    }
}

@Composable
private fun MappingGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    if (LocalInputEditor.current) Column(content = content) else SettingsGroup(title, content = content)
}

@Composable
internal fun ActionKeyPicker(draft: InputActionDraft, onDismiss: () -> Unit) {
    ActionKeyPicker((draft.action as? InputAction.Keys)?.codes.orEmpty(), onDismiss, draft::select)
}

@Composable
internal fun ActionKeyPicker(initial: List<Int>, onDismiss: () -> Unit, onPick: (InputAction.Keys) -> Unit) {
    KeyCombinationPicker(onDismiss = onDismiss, initial = initial,
        sequence = true, sequenceLimit = 8, onAdd = { codes ->
            onPick(InputAction.Keys(codes.sortedBy { if (it in PC_MODIFIERS) 0 else 1 }))
            onDismiss()
        })
}
