package dev.youdroid.mobideck.desktop.app.actions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

// Small building blocks of the picker's forms and the steps editor, on Deck tokens only.

/** A labelled field with optional help text under it. */
@Composable
internal fun FormField(label: String, modifier: Modifier = Modifier, help: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        DeckText(label, style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
        content()
        help?.let { DeckText(it, style = DeckTheme.typography.caption, color = DeckTheme.colors.textMuted) }
    }
}

/** Multi-line input (text to type, shell commands); [monospace] for commands. */
@Composable
internal fun DeckTextArea(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    monospace: Boolean = false,
) {
    val colors = DeckTheme.colors
    val shape = DeckTheme.shapes.medium
    var focused by remember { mutableStateOf(false) }
    val style = DeckTheme.typography.body.let { if (monospace) it.copy(fontFamily = FontFamily.Monospace) else it }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        textStyle = style.copy(color = colors.textPrimary),
        cursorBrush = SolidColor(colors.accent),
        minLines = TEXT_AREA_LINES,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .semantics { this.contentDescription = contentDescription },
        decorationBox = { inner ->
            Box(
                Modifier
                    .background(colors.surfaceRaised, shape)
                    .border(DeckTheme.sizes.focusRingWidth, if (focused) colors.accent else colors.divider, shape)
                    .padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.md),
            ) {
                if (value.isEmpty()) DeckText(placeholder, style = style, color = colors.textMuted)
                inner()
            }
        },
    )
}

/** One-of choice as a row of buttons (the selected one lit). */
@Composable
internal fun <T> ChoiceRow(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
        options.forEach { (value, label) ->
            DeckButton(label, onClick = { onSelect(value) }, variant = if (value == selected) DeckButtonVariant.Primary else DeckButtonVariant.Secondary)
        }
    }
}

/**
 * The shortcut box: click it, then press the shortcut. Every key press (except a plain Tab, so
 * keyboard navigation keeps working) goes to [onKey] as a [ShortcutRecorder.KeyPress].
 */
@Composable
internal fun ShortcutBox(
    shown: String?,
    pending: String?,
    onKey: (ShortcutRecorder.KeyPress) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DeckTheme.colors
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val text = shown ?: pending ?: if (focused) "Press the shortcut…" else "Click here, then press the shortcut"
    DeckSurface(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget)
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                val plainTab = event.key == Key.Tab && !event.isMetaPressed && !event.isCtrlPressed && !event.isAltPressed
                if (plainTab || !focused) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown) {
                    onKey(
                        ShortcutRecorder.KeyPress(
                            code = ShortcutRecorder.codeForAwtKey(event.awtEventOrNull?.keyCode ?: 0),
                            meta = event.isMetaPressed,
                            ctrl = event.isCtrlPressed,
                            alt = event.isAltPressed,
                            shift = event.isShiftPressed,
                        ),
                    )
                }
                true
            }
            // One Tab stop: a click only moves focus here (a `clickable` would add a second, deaf one).
            .focusable()
            .pointerInput(Unit) { detectTapGestures(onTap = { focus.requestFocus() }) }
            .semantics { contentDescription = "Shortcut recorder" },
        shape = DeckTheme.shapes.medium,
        color = colors.surfaceRaised,
        border = BorderStroke(DeckTheme.sizes.focusRingWidth, if (focused) colors.accent else colors.divider),
    ) {
        DeckText(
            text,
            style = if (shown != null) DeckTheme.typography.heading else DeckTheme.typography.body,
            color = if (shown != null) colors.textPrimary else colors.textMuted,
            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.md),
        )
    }
}

/** A warning line (shell commands run with the user's permissions). */
@Composable
internal fun WarningLine(text: String, modifier: Modifier = Modifier) {
    DeckText("⚠ $text", style = DeckTheme.typography.caption, color = DeckTheme.colors.warning, modifier = modifier.heightIn(min = DeckTheme.spacing.lg))
}

private const val TEXT_AREA_LINES = 4
