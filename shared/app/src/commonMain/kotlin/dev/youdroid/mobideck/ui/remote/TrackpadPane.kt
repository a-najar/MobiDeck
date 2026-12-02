package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.ui.platform.uptimeMillis
import dev.youdroid.mobideck.ui.platform.DeckBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.foundation.DeckHapticEvent
import dev.youdroid.mobideck.designsystem.foundation.DeckHaptics
import dev.youdroid.mobideck.designsystem.foundation.DeckPressHaptics
import dev.youdroid.mobideck.designsystem.foundation.LocalDeckHaptics
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ClickState
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.KeyModifier
import dev.youdroid.mobideck.domain.remote.PointerAcceleration
import dev.youdroid.mobideck.domain.remote.PointerButton
import dev.youdroid.mobideck.domain.remote.RemoteTyping
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.domain.remote.TrackpadAction
import dev.youdroid.mobideck.domain.remote.TrackpadGestureRecognizer
import dev.youdroid.mobideck.domain.remote.TypingEdit

/** PROTOCOL.md v1.4 remote input intents (trackpad & keyboard mode, track T5). */
@Immutable
class TrackpadActions(
    val onPointerMove: (Float, Float) -> Unit,
    val onScroll: (Float, Float) -> Unit,
    val onClick: (PointerButton, ClickState) -> Unit,
    val onTypeText: (String) -> Unit,
    val onTypeKey: (String, Set<KeyModifier>) -> Unit,
) {
    companion object {
        val None = TrackpadActions({ _, _ -> }, { _, _ -> }, { _, _ -> }, {}, { _, _ -> })
    }
}

/** True when the desktop lets this phone use the pointer and/or the keyboard. */
internal val RemoteDeckUiState.canUseTrackpad: Boolean
    get() = connection is ConnectionState.Connected &&
        (ServerFeatures.POINTER in serverFeatures || ServerFeatures.KEYBOARD in serverFeatures)

/**
 * Whether trackpad mode fills the deck area. Plain UI state (like the settings panel): it
 * survives rotation, hides while the desktop doesn't allow remote input (e.g. reconnecting) and
 * comes back once it does.
 */
@Stable
class TrackpadMode internal constructor(val available: Boolean, private val open: MutableState<Boolean>) {
    val isOpen: Boolean get() = available && open.value

    fun open() {
        open.value = true
    }

    fun close() {
        open.value = false
    }
}

@Composable
internal fun rememberTrackpadMode(state: RemoteDeckUiState): TrackpadMode {
    val open = rememberSaveable { mutableStateOf(false) }
    val available = state.canUseTrackpad
    return remember(available, open) { TrackpadMode(available, open) }
}

/** The rail's entry point; only there when the desktop allows remote input. [onOpen] runs before it opens. */
@Composable
internal fun TrackpadRailButton(mode: TrackpadMode, onOpen: () -> Unit = {}) {
    if (!mode.available) return
    val icon = deckSymbol(if (mode.isOpen) "grid" else "trackpad") ?: return
    DeckIconButton(
        icon,
        stringResource(if (mode.isOpen) Res.string.trackpad_close else Res.string.trackpad_open),
        onClick = {
            if (mode.isOpen) {
                mode.close()
            } else {
                onOpen()
                mode.open()
            }
        },
    )
}

/**
 * Trackpad & keyboard mode: a laptop touchpad that fills the deck area, with click buttons under
 * it and a keyboard bar that streams what you type. Back (system or the header) returns to keys.
 */
@Composable
internal fun TrackpadPane(
    features: Set<String>,
    actions: TrackpadActions,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DeckBackHandler(onBack = onClose)
    val pointer = ServerFeatures.POINTER in features
    val keyboard = ServerFeatures.KEYBOARD in features
    var keyboardOpen by rememberSaveable { mutableStateOf(false) }
    val spacing = DeckTheme.spacing
    Column(
        modifier.padding(spacing.sm).imePadding(),
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        TrackpadHeader(
            keyboard = keyboard,
            keyboardOpen = keyboardOpen,
            onToggleKeyboard = { keyboardOpen = !keyboardOpen },
            onClose = onClose,
        )
        if (pointer) {
            TrackpadSurface(actions, Modifier.weight(1f).fillMaxWidth())
            MouseButtons(actions)
        } else {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                DeckText(
                    stringResource(Res.string.trackpad_pointer_off),
                    modifier = Modifier.widthIn(max = DeckTheme.sizes.contentMaxWidth),
                    color = DeckTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (keyboard && keyboardOpen) KeyboardBar(actions)
    }
}

@Composable
private fun TrackpadHeader(keyboard: Boolean, keyboardOpen: Boolean, onToggleKeyboard: () -> Unit, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        deckSymbol("back")?.let { DeckIconButton(it, stringResource(Res.string.trackpad_close), onClick = onClose) }
        DeckText(
            stringResource(Res.string.trackpad_title),
            modifier = Modifier.weight(1f).padding(horizontal = DeckTheme.spacing.sm),
            style = DeckTheme.typography.heading,
            maxLines = 1,
        )
        if (keyboard) {
            deckSymbol("keyboard")?.let {
                DeckIconButton(
                    it,
                    stringResource(if (keyboardOpen) Res.string.trackpad_keyboard_hide else Res.string.trackpad_keyboard_show),
                    onClick = onToggleKeyboard,
                )
            }
        }
    }
}

@Composable
private fun TrackpadSurface(actions: TrackpadActions, modifier: Modifier) {
    val haptics = LocalDeckHaptics.current
    val current by rememberUpdatedState(actions)
    val recognizer = remember { TrackpadGestureRecognizer() }
    // Leaving the pane mid-drag must never leave the desktop's button down.
    DisposableEffect(recognizer) { onDispose { recognizer.cancel().forEach { it.dispatchTo(current, haptics) } } }
    val shape = DeckTheme.shapes.large
    val description = stringResource(Res.string.trackpad_surface)
    Box(
        modifier
            .background(DeckTheme.colors.surfaceRaised, shape)
            .semantics { contentDescription = description }
            .pointerInput(recognizer) {
                val dpPerPx = 1f / density
                awaitPointerEventScope {
                    while (true) {
                        val deadline = recognizer.holdDeadline
                        val event = if (deadline == null) {
                            awaitPointerEvent()
                        } else {
                            val wait = (deadline - uptimeMillis()).coerceAtLeast(1L)
                            withTimeoutOrNull(wait) { awaitPointerEvent() }
                        }
                        if (event == null) {
                            recognizer.holdElapsed(uptimeMillis()).forEach { it.dispatchTo(current, haptics) }
                            continue
                        }
                        for (change in event.changes) {
                            val id = change.id.value
                            val x = change.position.x * dpPerPx
                            val y = change.position.y * dpPerPx
                            val time = change.uptimeMillis
                            val out = when {
                                !change.previousPressed && change.pressed -> recognizer.down(id, x, y, time)
                                change.previousPressed && !change.pressed -> recognizer.up(id, x, y, time)
                                change.pressed && change.positionChanged() -> recognizer.move(id, x, y, time)
                                else -> emptyList()
                            }
                            change.consume()
                            out.forEach { it.dispatchTo(current, haptics) }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(DeckTheme.spacing.lg).widthIn(max = DeckTheme.sizes.contentMaxWidth),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
        ) {
            deckSymbol("trackpad")?.let { DeckIcon(it, contentDescription = null, tint = DeckTheme.colors.textMuted, size = DeckTheme.sizes.expandedIcon) }
            DeckText(
                stringResource(Res.string.trackpad_hint),
                style = DeckTheme.typography.caption,
                color = DeckTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Sends one recognised gesture, with the mechanical-deck haptics for clicks. */
internal fun TrackpadAction.dispatchTo(actions: TrackpadActions, haptics: DeckHaptics) {
    when (this) {
        is TrackpadAction.Move -> {
            val (dx, dy) = PointerAcceleration.pointerDelta(dxDp, dyDp, dtMs)
            actions.onPointerMove(dx, dy)
        }
        is TrackpadAction.Scroll -> {
            val (dx, dy) = PointerAcceleration.scrollDelta(dxDp, dyDp)
            actions.onScroll(dx, dy)
        }
        is TrackpadAction.Click -> {
            haptics.perform(
                when (state) {
                    ClickState.Click -> DeckHapticEvent.KeyDown
                    ClickState.Down -> DeckHapticEvent.Grab
                    ClickState.Up -> DeckHapticEvent.KeyUp
                },
            )
            actions.onClick(button, state)
        }
    }
}

/** Real buttons too: for D-pad / keyboard users, and anyone who prefers clicking a button. */
@Composable
private fun MouseButtons(actions: TrackpadActions) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
        DeckButton(
            stringResource(Res.string.trackpad_left_click),
            onClick = { actions.onClick(PointerButton.Left, ClickState.Click) },
            modifier = Modifier.weight(1f),
            variant = DeckButtonVariant.Secondary,
        )
        DeckButton(
            stringResource(Res.string.trackpad_right_click),
            onClick = { actions.onClick(PointerButton.Right, ClickState.Click) },
            modifier = Modifier.weight(1f),
            variant = DeckButtonVariant.Secondary,
        )
    }
}

/**
 * Special keys and one-shot modifiers, plus the invisible field that holds the soft keyboard and
 * turns what it types into `typeText` / `typeKey` (see [RemoteTyping]).
 */
@Composable
private fun KeyboardBar(actions: TrackpadActions) {
    var modifiers by remember { mutableStateOf(emptySet<KeyModifier>()) }
    val focus = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val showKeyboard: () -> Unit = {
        focus.requestFocus()
        keyboardController?.show()
    }
    val inPreview = LocalInspectionMode.current
    LaunchedEffect(Unit) { if (!inPreview) showKeyboard() }
    DisposableEffect(Unit) {
        onDispose {
            keyboardController?.hide()
            focusManager.clearFocus()
        }
    }
    val sendKey = { key: String ->
        actions.onTypeKey(key, modifiers)
        modifiers = emptySet()
    }
    val onEdit = { edit: TypingEdit ->
        repeat(edit.backspaces) { actions.onTypeKey(BACKSPACE, emptySet()) }
        val shortcut = if (modifiers.isNotEmpty()) RemoteTyping.shortcutKey(edit.text) else null
        if (shortcut != null) {
            val shifted = edit.text.single().isUpperCase()
            actions.onTypeKey(shortcut, if (shifted) modifiers + KeyModifier.Shift else modifiers)
            modifiers = emptySet()
        } else {
            RemoteTyping.chunks(edit.text).forEach(actions.onTypeText)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        RemoteTypingField(focus, onEdit)
        SpecialKeys(modifiers, onModifiersChange = { modifiers = it }, onKey = sendKey, onShowKeyboard = showKeyboard)
    }
}

/** Keys a phone keyboard lacks (arrows, esc, tab) and one-shot modifiers for shortcuts. */
@Composable
private fun SpecialKeys(
    modifiers: Set<KeyModifier>,
    onModifiersChange: (Set<KeyModifier>) -> Unit,
    onKey: (String) -> Unit,
    onShowKeyboard: () -> Unit,
) {
    Row(
        // Padding inside the scroll so the focus ring and glow aren't clipped.
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(DeckTheme.spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        deckSymbol("keyboard")?.let { KeyCap(stringResource(Res.string.trackpad_keyboard_show), onClick = onShowKeyboard, icon = it) }
        KeyCap(stringResource(Res.string.trackpad_key_escape_description), onClick = { onKey("escape") }, label = stringResource(Res.string.trackpad_key_escape))
        KeyCap(stringResource(Res.string.trackpad_key_tab_description), onClick = { onKey("tab") }, label = stringResource(Res.string.trackpad_key_tab))
        KeyCap(stringResource(Res.string.trackpad_key_left), onClick = { onKey("left") }, icon = DeckIcons.ChevronRight, rotation = HALF_TURN)
        KeyCap(stringResource(Res.string.trackpad_key_up), onClick = { onKey("up") }, icon = DeckIcons.ChevronRight, rotation = -QUARTER_TURN)
        KeyCap(stringResource(Res.string.trackpad_key_down), onClick = { onKey("down") }, icon = DeckIcons.ChevronRight, rotation = QUARTER_TURN)
        KeyCap(stringResource(Res.string.trackpad_key_right), onClick = { onKey("right") }, icon = DeckIcons.ChevronRight)
        KeyCap(stringResource(Res.string.trackpad_key_backspace_description), onClick = { onKey(BACKSPACE) }, label = stringResource(Res.string.trackpad_key_backspace))
        KeyCap(stringResource(Res.string.trackpad_key_enter_description), onClick = { onKey("enter") }, label = stringResource(Res.string.trackpad_key_enter))
        Spacer(Modifier.size(DeckTheme.spacing.sm))
        MODIFIER_LABELS.forEach { (modifier, label) ->
            val on = modifier in modifiers
            KeyCap(
                stringResource(label),
                onClick = { onModifiersChange(if (on) modifiers - modifier else modifiers + modifier) },
                label = stringResource(label),
                selected = on,
            )
        }
    }
}

/** Invisible, but focused: the soft keyboard types into it and every change is diffed. */
@Composable
private fun RemoteTypingField(focus: FocusRequester, onEdit: (TypingEdit) -> Unit) {
    var field by remember { mutableStateOf(sentinelField()) }
    val description = stringResource(Res.string.trackpad_typing_field)
    BasicTextField(
        value = field,
        onValueChange = { next ->
            val result = RemoteTyping.diff(field.text, next.text)
            if (!result.edit.isEmpty) onEdit(result.edit)
            field = if (result.resetField) sentinelField() else next
        },
        modifier = Modifier
            .focusRequester(focus)
            .size(DeckTheme.sizes.divider)
            .alpha(0f)
            .semantics { contentDescription = description },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.None,
        ),
    )
}

private fun sentinelField() = TextFieldValue(RemoteTyping.SENTINEL, TextRange(RemoteTyping.SENTINEL.length))

/** A small key cap: an icon or a short label, optionally a sticky (toggle) key. */
@Composable
private fun KeyCap(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: ImageVector? = null,
    rotation: Float = 0f,
    selected: Boolean? = null,
) {
    val colors = DeckTheme.colors
    val shape = DeckTheme.shapes.medium
    val source = remember { MutableInteractionSource() }
    DeckPressHaptics(source)
    val lit = selected == true
    val content = if (lit) colors.onAccent else colors.textPrimary
    val base = modifier
        .defaultMinSize(minWidth = DeckTheme.sizes.minTouchTarget, minHeight = DeckTheme.sizes.minTouchTarget)
        .background(if (lit) colors.accent else colors.surfaceRaised, shape)
    val interactive = if (selected != null) {
        base.toggleable(value = selected, interactionSource = source, indication = rememberDeckIndication(shape), role = Role.Checkbox) { onClick() }
    } else {
        base.clickable(interactionSource = source, indication = rememberDeckIndication(shape), role = Role.Button, onClick = onClick)
    }
    Box(
        interactive.semantics { contentDescription = description }.padding(horizontal = DeckTheme.spacing.md),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            DeckIcon(icon, contentDescription = null, tint = content, size = DeckTheme.sizes.iconSmall, modifier = Modifier.rotate(rotation))
        } else if (label != null) {
            DeckText(label, style = DeckTheme.typography.label, color = content, maxLines = 1)
        }
    }
}

private const val BACKSPACE = "backspace"
private const val QUARTER_TURN = 90f
private const val HALF_TURN = 180f

private val MODIFIER_LABELS = listOf(
    KeyModifier.Cmd to Res.string.trackpad_mod_cmd,
    KeyModifier.Ctrl to Res.string.trackpad_mod_ctrl,
    KeyModifier.Alt to Res.string.trackpad_mod_alt,
    KeyModifier.Shift to Res.string.trackpad_mod_shift,
)

@Preview(widthDp = 900, heightDp = 120)
@Composable
private fun SpecialKeysPreview() = DeckTheme {
    Box(Modifier.fillMaxSize().background(DeckTheme.colors.background).padding(DeckTheme.spacing.sm)) {
        SpecialKeys(setOf(KeyModifier.Cmd), onModifiersChange = {}, onKey = {}, onShowKeyboard = {})
    }
}

@Preview(widthDp = 900, heightDp = 420)
@Composable
private fun TrackpadPanePreview() = DeckTheme {
    Box(Modifier.fillMaxSize().background(DeckTheme.colors.background)) {
        TrackpadPane(
            features = setOf(ServerFeatures.POINTER, ServerFeatures.KEYBOARD),
            actions = TrackpadActions.None,
            onClose = {},
            modifier = Modifier.fillMaxSize(),
        )
    }
}

