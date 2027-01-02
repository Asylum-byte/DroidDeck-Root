package com.droiddeck.launcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.nativeCanvas
import com.droiddeck.launcher.input.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import com.droiddeck.launcher.R
import kotlin.math.roundToInt

internal enum class ElementPage { ACTION, CLICK, APPEARANCE, TEXT, MORE }

internal val InputSurfaceElement.hasDefaultStyle get() = id.startsWith("legacy:") || id == "builtin:keyboard"
internal val InputSurfaceElement.displayStyle get() =
    if (!hasDefaultStyle && buttonStyle == InputButtonStyle.AUTO) InputButtonStyle.SOLID else buttonStyle

@Composable
internal fun buttonStyles(default: Boolean, outline: Boolean) = buildList {
    if (default) add(InputButtonStyle.AUTO to stringResource(R.string.game_settings_default))
    add(InputButtonStyle.GLASS to stringResource(R.string.input_button_style_glass))
    add(InputButtonStyle.SOLID to stringResource(R.string.input_button_style_solid))
    if (outline) add(InputButtonStyle.OUTLINE to stringResource(R.string.input_button_style_outline))
}

@Composable
internal fun InputElementProperties(element: InputSurfaceElement, action: InputAction? = null,
    page: ElementPage? = null, onChange: (InputSurfaceElement) -> Unit) {
    val host = rememberMenuHost()
    val appearance = page == null || page == ElementPage.APPEARANCE
    val text = page == null || page == ElementPage.TEXT
    if (page == null) {
        OutlinedTextField(element.name, { onChange(element.renamed(it)) }, label = { Text(stringResource(R.string.input_name)) },
            singleLine = true, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp))
    }
    if (element.isButton && text) {
        val context = LocalContext.current
        val open = host.open == "element-icon"
        SettingsRow(stringResource(R.string.input_button_symbol), null, highlighted = open) {
            Box {
                ValueChip(if (element.image.isNotEmpty()) stringResource(R.string.input_imported_image) else if (element.icon == 0) stringResource(R.string.input_button_text) else InputButtonIcons.label(context, element.icon), open) { host.open = if (open) null else "element-icon" }
                AnchoredMenu(open, onDismiss = { host.open = null }, title = stringResource(R.string.input_button_symbol)) { firstItemFocus ->
                    MenuItem(stringResource(R.string.input_button_text), element.icon == 0 && element.image.isEmpty(), focusRequester = firstItemFocus) { onChange(element.copy(icon = 0, image = "", imageCrop = null)); host.open = null }
                    for (code in InputButtonIcons.codes) MenuItem(InputButtonIcons.label(context, code), element.icon == code && element.image.isEmpty(), leading = {
                        val color = MaterialTheme.colorScheme.onSurface
                        val symbol = remember(context, code) { InputButtonIcons.drawable(context, code) }
                        val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
                        Canvas(Modifier.size(22.dp)) {
                            paint.color = android.graphics.Color.argb((color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
                            InputButtonIcons.draw(drawContext.canvas.nativeCanvas, code, size.width / 2, size.height / 2, size.minDimension, paint, symbol)
                        }
                    }) { onChange(element.copy(icon = code, image = "", imageCrop = null)); host.open = null }
                }
            }
        }
        ButtonImageField(element, background = false, element.image, element.imageCrop) { name, crop ->
            onChange(element.copy(image = name, imageCrop = crop))
        }
    }
    if (appearance) {
        if (element.kind != InputElementKind.TRACKPAD) {
            val options = buttonStyles(element.hasDefaultStyle, element.isButton)
            val selected = element.buttonStyle.takeIf { style -> options.any { it.first == style } } ?: InputButtonStyle.SOLID
            ChoiceRow(host, "element-button-style", stringResource(R.string.theme_custom_background), null, options, selected) {
                onChange(element.copy(buttonStyle = it))
            }
            BackgroundImageField(listOf(element.decoration), element) { _, change ->
                onChange(element.copy(decoration = change(element.decoration)))
            }
        }
        if (element.isButton && !element.dpadPiece) {
            ChoiceRow(host, "element-shape", stringResource(R.string.input_button_shape), null,
                listOf(InputButtonShape.ROUNDED to stringResource(R.string.input_shape_rounded),
                    InputButtonShape.PILL to stringResource(R.string.input_shape_pill),
                    InputButtonShape.CIRCLE to stringResource(R.string.input_shape_circle),
                    InputButtonShape.RECTANGLE to stringResource(R.string.input_shape_rectangle)), element.buttonShape) {
                onChange(element.copy(buttonShape = it, lockedAspect = when {
                    it == InputButtonShape.CIRCLE && !element.dpadPiece -> 1f
                    element.circular -> null
                    else -> element.lockedAspect
                }))
            }
        } else if (!element.isButton) ControlLook(element, onChange)
        if (element.kind != InputElementKind.TRACKPAD) BackgroundColorField(element) { onChange(element.copy(backgroundColor = it)) }
        PreviewSliderRow(stringResource(R.string.ctrl_opacity), (element.opacity * 100).roundToInt().coerceIn(0, 100), 0..100, step = 5,
            format = { "$it%" }, modifier = Modifier.testTag("setting-element-opacity")) { onChange(element.copy(opacity = it / 100f)) }
        if (element.kind != InputElementKind.TRACKPAD) StrokeFields(listOf(element.decoration)) { _, change ->
            onChange(element.copy(decoration = change(element.decoration)))
        }
    }
    val buttonText = element.isButton && element.icon == 0 && element.image.isEmpty()
    val directions = action as? InputAction.Directions
    val hasDirections = directions != null && (element.kind == InputElementKind.STICK || element.kind == InputElementKind.DPAD) &&
        (listOf(directions.up, directions.right, directions.down, directions.left) +
            if (element.kind == InputElementKind.STICK) directions.diagonals.orEmpty() else emptyList()).any { it != 0 }
    if (text && buttonText || appearance && (element.kind == InputElementKind.STICK && element.id.startsWith("legacy:") || hasDirections)) {
        ToggleRow(host, "element-label", stringResource(R.string.input_show_label), null, element.showLabel) { onChange(element.copy(showLabel = it)) }
        if (buttonText && element.showLabel) LabelStyleFields(element.labelStyle) { onChange(element.copy(labelStyle = it)) }
    }
    if (page != null && page != ElementPage.MORE) return
    if (element.isButton) {
        ToggleRow(host, "element-toggle", stringResource(R.string.input_toggle_button), stringResource(R.string.input_toggle_button_hint), element.toggle) { onChange(element.copy(toggle = it)) }
        ToggleRow(host, "element-turbo", stringResource(R.string.input_turbo_button), null, element.turbo) { onChange(element.copy(turbo = it)) }
        androidx.compose.animation.AnimatedVisibility(element.turbo) {
            val turbo = element.turboSettings
            Column {
                TurboSliderRow("input-turbo-rate", stringResource(R.string.editor_rate), turbo.rate, TurboSettings.RATE) {
                    onChange(element.copy(turboSettings = turbo.copy(rate = it)))
                }
                TurboSliderRow("input-turbo-count", stringResource(R.string.editor_burst), turbo.count, TurboSettings.COUNT) {
                    onChange(element.copy(turboSettings = turbo.copy(count = it)))
                }
            }
        }
    }
    HapticFields(element, onChange)
}

@Composable
private fun TurboSliderRow(tag: String, label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    if (!editing) {
        val edit = stringResource(R.string.common_edit)
        PreviewSliderRow(label, value, range, format = { if (it == 0) "∞" else it.toString() },
            modifier = Modifier.testTag(tag), valueModifier = Modifier.testTag("$tag-value")
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { editing = true }) }
                .semantics { onClick(edit) { editing = true; true } }
                .background(colors.onSurface.copy(alpha = .06f), shape).padding(horizontal = 8.dp, vertical = 6.dp)
                .wrapContentWidth(),
            onChange = onChange)
        return
    }
    val draft = LocalSurfaceDraft.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var rowFocused by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(TextFieldValue(value.toString(), TextRange(0, value.toString().length))) }
    val number = field.text.toIntOrNull()?.takeIf { it in range }
    fun finish(apply: Boolean) {
        if (!editing) return
        editing = false
        if (focused) keyboard?.hide()
        if (apply && number != null && number != value) {
            draft?.finishAdjustment()
            onChange(number)
            draft?.finishAdjustment()
        }
    }
    BackHandler { finish(false) }
    LaunchedEffect(Unit) {
        focusSoon { requester }
        keyboard?.show()
    }
    val tint = if (number == null) colors.error else LocalPalette.current.signal
    // Moving to Cancel or OK stays in the row, so only leaving the row commits.
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 4.dp).onFocusChanged {
        if (rowFocused && !it.hasFocus) finish(true)
        rowFocused = it.hasFocus
    }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(if (range.first == 0) "0 = ∞  ·  1–${range.last}" else "${range.first}–${range.last}",
                style = MaterialTheme.typography.labelSmall, color = if (number == null) tint else colors.onSurfaceVariant)
        }
        BasicTextField(field, { next ->
            if (next.text.all(Char::isDigit)) field = next
        }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (number != null) finish(true) }),
            textStyle = MaterialTheme.typography.titleMedium.copy(color = colors.onSurface, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(tint), modifier = Modifier.testTag("$tag-input").width(56.dp)
                .focusRequester(requester).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label }
                .background(tint.copy(alpha = .12f), shape).border(1.dp, tint, shape).padding(vertical = 6.dp))
        HeaderIconButton(stringResource(R.string.common_cancel), Icons.Default.Close, "$tag-cancel",
            Modifier.size(40.dp).testTag("$tag-cancel")) { finish(false) }
        HeaderIconButton(stringResource(R.string.common_ok), Icons.Default.Check, "$tag-apply",
            Modifier.size(40.dp).testTag("$tag-apply"), enabled = number != null) { finish(true) }
    }
    HorizontalDivider()
}

@Composable
internal fun BackgroundColorField(element: InputSurfaceElement, mixed: Boolean = false, onChange: (Int?) -> Unit) {
    val title = stringResource(if (element.isButton) R.string.touch_button_color else R.string.ctrl_color)
    val color = element.backgroundColor ?: if (element.buttonStyle == InputButtonStyle.GLASS) 0xff15171b.toInt() else ControllerPrefs.STEAM_BLUE
    SettingsRow(title, null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EditorColorChip(title, color, EditorInk.BACKGROUND, mixed) { onChange(it) }
            HeaderIconButton(stringResource(R.string.game_settings_default), Icons.Default.RestartAlt, "reset-button-color",
                Modifier.size(42.dp).testTag("input-color-reset"), enabled = mixed || element.backgroundColor != null) { onChange(null) }
        }
    }
}

@Composable
internal fun StrokeFields(styles: List<InputDecoration>, onChange: (String?, (InputDecoration) -> InputDecoration) -> Unit) {
    val reset = stringResource(R.string.game_settings_default)
    val mixed = stringResource(R.string.editor_mixed)
    val colors = styles.map { it.strokeColor }.distinct()
    val title = stringResource(R.string.editor_stroke)
    val widths = styles.map { it.strokeDp }.distinct()
    SettingsRow(title, null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EditorColorChip(title, colors.first() ?: android.graphics.Color.WHITE, EditorInk.BORDER, colors.size > 1) { color ->
                onChange(null) { it.copy(strokeColor = color) }
            }
            HeaderIconButton(reset, Icons.Default.RestartAlt, "stroke-reset", Modifier.size(42.dp).testTag("input-stroke-reset"),
                enabled = colors.any { it != null } || widths.any { it != null }) {
                onChange(null) { it.copy(strokeColor = null, strokeDp = null) }
            }
        }
    }
    PreviewSliderRow(stringResource(R.string.editor_stroke_width), widths.singleOrNull() ?: -1, -1..InputDecoration.WIDTH.last,
        format = { when { widths.size > 1 -> mixed; it < 0 -> reset; else -> "$it dp" } },
        modifier = Modifier.testTag("input-stroke-width")) { value ->
        onChange("stroke-width") { it.copy(strokeDp = value.takeIf { it >= 0 }) }
    }
}

@Composable
private fun ControlLook(element: InputSurfaceElement, onChange: (InputSurfaceElement) -> Unit) {
    if (element.kind == InputElementKind.TRACKPAD) {
        ToggleRow(rememberMenuHost(), "element-mouse-gestures", stringResource(R.string.input_mouse_gestures), stringResource(R.string.input_mouse_gestures_hint), element.mouseGestures) { onChange(element.copy(mouseGestures = it)) }
    }
    if (element.kind == InputElementKind.STICK) {
        val host = rememberMenuHost()
        ChoiceRow(host, "element-stick-shape", stringResource(R.string.input_stick_shape), null,
            InputStickShape.entries.map { it to stringResource(when (it) { InputStickShape.STICK -> R.string.input_stick_shape_stick; InputStickShape.DPAD -> R.string.input_stick_shape_dpad }) },
            element.stickShape) { onChange(element.copy(stickShape = it)) }
        if (element.stickShape == InputStickShape.STICK) {
            val adaptive = element.adaptiveCapture ?: element.adaptiveStick
            ToggleRow(host, "element-floating", stringResource(R.string.input_floating_stick), null, element.floating) {
                onChange(element.copy(floating = it, hideWhenIdle = element.hideStickAtRest, adaptiveCapture = adaptive))
            }
            if (element.floating) {
                ToggleRow(host, "element-adaptive-capture", stringResource(R.string.input_adaptive_capture), null, element.adaptiveStick) {
                    onChange(element.copy(hideWhenIdle = element.hideStickAtRest, adaptiveCapture = it))
                }
            }
            ToggleRow(host, "element-hide-idle", stringResource(R.string.input_hide_idle), null, element.hideStickAtRest) {
                onChange(element.copy(hideWhenIdle = it, adaptiveCapture = adaptive))
            }
        }
    }
    if (element.kind == InputElementKind.DPAD || element.kind == InputElementKind.STICK && element.stickShape == InputStickShape.DPAD) {
        val host = rememberMenuHost()
        ChoiceRow(host, "element-dpad-style", stringResource(R.string.input_dpad_style), null,
            listOf(InputDpadStyle.CROSS to stringResource(R.string.input_dpad_style_cross), InputDpadStyle.BUTTONS to stringResource(R.string.input_dpad_style_buttons)),
            element.dpadStyle) { onChange(element.copy(dpadStyle = it)) }
        ChoiceRow(host, "element-dpad-ways", stringResource(R.string.input_dpad_ways), null,
            listOf(InputDpadWays.FOUR to stringResource(R.string.input_dpad_4way), InputDpadWays.EIGHT to stringResource(R.string.input_dpad_8way)),
            element.dpadWays) { onChange(element.copy(dpadWays = it)) }
    }
}

@Composable
private fun LabelStyleFields(style: InputLabelStyle, onChange: (InputLabelStyle) -> Unit) {
    val title = stringResource(R.string.input_label_color)
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (bold in listOf(true, false)) {
            val on = if (bold) style.bold else style.italic
            val tint by animateColorAsState(if (on) palette.signal else palette.onBackground, Motion.tw(180), label = "textEmphasis")
            val shape = RoundedCornerShape(10.dp)
            Box(Modifier.size(44.dp).background(tint.copy(alpha = if (on) .16f else .05f), shape)
                .testTag(if (bold) "input-label-bold" else "input-label-italic").focusRow(shape, Role.Checkbox, checked = on) {
                    onChange(if (bold) style.copy(bold = !on) else style.copy(italic = !on))
                }, contentAlignment = Alignment.Center) {
                Icon(if (bold) Icons.Default.FormatBold else Icons.Default.FormatItalic,
                    stringResource(if (bold) R.string.input_label_bold else R.string.input_label_italic), tint = tint)
            }
        }
        EditorColorChip(title, style.color ?: android.graphics.Color.WHITE, EditorInk.TEXT) { onChange(style.copy(color = it)) }
        Spacer(Modifier.weight(1f))
        SecondaryButton(stringResource(R.string.game_settings_default), compact = true,
            enabled = style != InputLabelStyle.DEFAULT) { onChange(InputLabelStyle.DEFAULT) }
    }
    PreviewSliderRow(stringResource(R.string.input_label_size), style.scale, InputLabelStyle.SCALE, step = 5,
        format = { "$it%" }, modifier = Modifier.testTag("input-label-size")) { onChange(style.copy(scale = it)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HapticFields(element: InputSurfaceElement, onChange: (InputSurfaceElement) -> Unit) {
    val hapticContext = LocalContext.current
    val view = LocalView.current
    var preview by remember(element.id) { mutableStateOf<VirtualHaptics.Spec?>(null) }
    var lastPulse by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(preview) {
        val spec = preview?.takeIf { it.amp > 0 } ?: return@LaunchedEffect
        kotlinx.coroutines.delay((lastPulse + 50 - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0L))
        VirtualHaptics.play(hapticContext, view, spec.amp, spec.ms, preferPrimitive = false)
        lastPulse = android.os.SystemClock.uptimeMillis()
        preview = null
    }
    val editClick = element.hasClick
    val effectiveHaptic = VirtualHaptics.effectiveSpec(element, click = editClick)
    val defaultHaptic = VirtualHaptics.defaultFor(element, click = editClick)
    fun applyHaptic(amp: Int, ms: Int) {
        val clampedAmp = amp.coerceIn(0, 255)
        val clampedMs = ms.coerceIn(2, 40)
        onChange(element.copy(hapticAmplitude = clampedAmp, hapticDurationMs = clampedMs))
        preview = VirtualHaptics.Spec(clampedAmp, clampedMs)
    }
    Spacer(Modifier.height(8.dp))
    Text(stringResource(R.string.input_haptics_title, defaultHaptic.amp, defaultHaptic.ms),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    val offLabel = stringResource(R.string.input_haptics_off)
    SliderRow(stringResource(R.string.input_haptics_strength),
        stringResource(R.string.input_haptics_strength_hint),
        effectiveHaptic.amp, 0..255, step = VirtualHaptics.AMP_STEP,
        format = { if (it == 0) offLabel else "$it" },
        modifier = Modifier.testTag("setting-element-haptic-amp")) { amp ->
        applyHaptic(amp, effectiveHaptic.ms)
    }
    SliderRow(stringResource(R.string.input_haptics_duration), null,
        effectiveHaptic.ms, 2..40, step = VirtualHaptics.MS_STEP,
        format = { "${it}ms" },
        modifier = Modifier.testTag("setting-element-haptic-ms")) { ms ->
        applyHaptic(effectiveHaptic.amp, ms)
    }
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton(offLabel) { applyHaptic(VirtualHaptics.PRESET_OFF.amp, VirtualHaptics.PRESET_OFF.ms) }
        SecondaryButton(stringResource(R.string.input_haptics_light)) { applyHaptic(VirtualHaptics.PRESET_LIGHT.amp, VirtualHaptics.PRESET_LIGHT.ms) }
        SecondaryButton(stringResource(R.string.input_haptics_crisp)) { applyHaptic(VirtualHaptics.PRESET_CRISP.amp, VirtualHaptics.PRESET_CRISP.ms) }
        SecondaryButton(stringResource(R.string.input_haptics_heavy)) { applyHaptic(VirtualHaptics.PRESET_HEAVY.amp, VirtualHaptics.PRESET_HEAVY.ms) }
        SecondaryButton(stringResource(R.string.input_haptics_reset)) {
            onChange(element.copy(hapticAmplitude = null, hapticDurationMs = null))
            preview = defaultHaptic
        }
    }
}
