package dev.youdroid.mobideck.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/**
 * Input on a raised surface; accent outline when focused, danger when [errorText] is set. Single-line
 * by default; [minLines] > 1 makes it a multi-line field (Return inserts a newline) that grows up to
 * [maxLines] and then scrolls — desktop-only use (snippet text), phone fields keep the default.
 */
@Composable
fun DeckTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    errorText: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    minLines: Int = 1,
    maxLines: Int = if (minLines > 1) Int.MAX_VALUE else 1,
) {
    val multiLine = minLines > 1
    val colors = DeckTheme.colors
    val shape = DeckTheme.shapes.medium
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val outline = when {
        errorText != null -> colors.danger
        focused -> colors.accent
        else -> colors.divider
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = !multiLine,
            minLines = minLines,
            maxLines = if (multiLine) maxLines.coerceAtLeast(minLines) else 1,
            textStyle = DeckTheme.typography.body.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            interactionSource = interactionSource,
            modifier = Modifier.fillMaxWidth().semantics { if (errorText != null) error(errorText) },
            decorationBox = { inner ->
                Box(
                    Modifier
                        .defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget)
                        .background(colors.surfaceRaised, shape)
                        .border(DeckTheme.sizes.focusRingWidth, outline, shape)
                        .padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.md),
                    contentAlignment = if (multiLine) Alignment.TopStart else Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) DeckText(placeholder, color = colors.textMuted, maxLines = 1)
                    inner()
                }
            },
        )
        if (errorText != null) {
            DeckText(errorText, style = DeckTheme.typography.caption, color = colors.danger)
        }
    }
}

/**
 * Pairing-code entry: [length] cells, digits only, numeric keyboard, focused on appear.
 * The real input is one invisible BasicTextField, so paste and IME autofill (SMS-style) work.
 */
@Composable
fun DeckCodeField(
    value: String,
    onValueChange: (String) -> Unit,
    length: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    onDone: () -> Unit = {},
) {
    val colors = DeckTheme.colors
    val shape = DeckTheme.shapes.medium
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    BasicTextField(
        value = value,
        onValueChange = { onValueChange(it.filter(Char::isDigit).take(length)) },
        singleLine = true,
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier
            .focusRequester(focusRequester)
            .semantics { this.contentDescription = contentDescription },
        decorationBox = {
            Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
                repeat(length) { index ->
                    val isCurrent = index == value.length
                    val outline = when {
                        isError -> colors.danger
                        isCurrent -> colors.accent
                        else -> colors.divider
                    }
                    Box(
                        Modifier
                            .size(DeckTheme.sizes.codeCell)
                            .background(colors.surfaceRaised, shape)
                            .border(DeckTheme.sizes.focusRingWidth, outline, shape),
                        contentAlignment = Alignment.Center,
                    ) {
                        DeckText(
                            value.getOrNull(index)?.toString().orEmpty(),
                            style = DeckTheme.typography.title,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
    )
}
