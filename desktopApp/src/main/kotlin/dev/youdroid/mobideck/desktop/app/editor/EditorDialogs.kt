package dev.youdroid.mobideck.desktop.app.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSpinner
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** Whichever in-window dialog is open (at most one). */
@Composable
internal fun EditorDialogs(state: DeckEditorUiState, actions: DeckEditorActions, actionPicker: (@Composable (ActionPickTarget) -> Unit)?) {
    val picking = state.picking
    when {
        state.prompt != null -> PromptDialog(state.prompt, actions)
        state.iconChooser != null -> IconChooserDialog(state.iconChooser, actions)
        picking != null && actionPicker != null -> actionPicker(picking)
        state.quickPicker != null -> QuickPickerDialog(state.quickPicker, actions)
    }
}

/**
 * A modal card over a scrim. Clicking the scrim or pressing Escape calls [onDismiss]. [tall] dialogs
 * (lists) take most of the window's height.
 */
@Composable
private fun DialogFrame(title: String, onDismiss: () -> Unit, tall: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(DeckTheme.colors.scrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            .onPreviewKeyEvent { event -> (event.key == Key.Escape).also { if (it) onDismiss() } },
        contentAlignment = Alignment.Center,
    ) {
        DeckSurface(
            Modifier
                .width(DeckTheme.sizes.dialogWidth)
                .then(if (tall) Modifier.fillMaxHeight(TALL_DIALOG_HEIGHT) else Modifier)
                // Clicks inside the card must not reach the scrim.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
            color = DeckTheme.colors.surfaceRaised,
        ) {
            Column(Modifier.padding(DeckTheme.spacing.xl), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
                DeckText(title, style = DeckTheme.typography.heading, modifier = Modifier.semantics { heading() })
                content()
            }
        }
    }
}

@Composable
private fun PromptDialog(prompt: EditorPrompt, actions: DeckEditorActions) {
    var text by remember(prompt.kind, prompt.initial) { mutableStateOf(prompt.initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(prompt.kind) { runCatching { focus.requestFocus() } }
    DialogFrame(prompt.title, onDismiss = actions::cancelPrompt) {
        DeckTextField(
            value = text,
            onValueChange = { text = it.take(prompt.maxLength) },
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            errorText = prompt.error,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { actions.submitPrompt(text) }),
        )
        DeckText(prompt.hint, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm, Alignment.End)) {
            DeckButton("Cancel", onClick = actions::cancelPrompt, variant = DeckButtonVariant.Ghost)
            DeckButton(prompt.confirm, onClick = { actions.submitPrompt(text) })
        }
    }
}

@Composable
private fun IconChooserDialog(chooser: IconChooser, actions: DeckEditorActions) {
    DialogFrame(chooser.title, onDismiss = actions::closeIconChooser, tall = true) {
        DeckTextField(value = chooser.query, onValueChange = actions::setIconQuery, modifier = Modifier.fillMaxWidth(), placeholder = "Search icons")
        DeckText(chooser.note, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (chooser.names.isEmpty()) DeckText("No icons match.", style = DeckTheme.typography.body, color = DeckTheme.colors.textMuted)
            chooser.names.chunked(ICONS_PER_ROW).forEach { row ->
                Row { row.forEach { name -> IconCell(name, selected = name == chooser.selected, onClick = { actions.chooseIcon(name) }) } }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm, Alignment.End)) {
            DeckText(chooser.selected ?: "Automatic", Modifier.weight(1f).align(Alignment.CenterVertically), style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
            DeckButton("Close", onClick = actions::closeIconChooser, variant = DeckButtonVariant.Ghost)
            DeckButton(
                "Automatic",
                onClick = { actions.chooseIcon(null) },
                variant = if (chooser.selected == null) DeckButtonVariant.Primary else DeckButtonVariant.Secondary,
            )
        }
    }
}

@Composable
private fun IconCell(name: String, selected: Boolean, onClick: () -> Unit) {
    val shape = DeckTheme.shapes.medium
    val colors = DeckTheme.colors
    val icon = deckSymbol(name) ?: return
    Box(
        Modifier
            .size(DeckTheme.sizes.minTouchTarget)
            .then(if (selected) Modifier.background(colors.surfaceHigh, shape).border(DeckTheme.sizes.focusRingWidth, colors.accent, shape) else Modifier)
            .selectable(selected = selected, interactionSource = null, indication = rememberDeckIndication(shape), role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        DeckIcon(icon, contentDescription = null, tint = if (selected) colors.accent else colors.textPrimary)
    }
}

/** The stand-in action picker: catalogue entries that need no details, and installed apps. */
@Composable
private fun QuickPickerDialog(picker: QuickPicker, actions: DeckEditorActions) {
    DialogFrame(picker.title, onDismiss = actions::closePicker, tall = true) {
        DeckTextField(value = picker.query, onValueChange = actions::setPickerQuery, modifier = Modifier.fillMaxWidth(), placeholder = "Search actions and apps")
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            val entries = picker.visibleEntries
            if (entries.isNotEmpty()) item { DeckSectionHeader("Actions") }
            items(entries, key = { "entry:" + it.id }) { entry ->
                DeckListRow(title = entry.name, subtitle = entry.hint, leadingIcon = deckSymbol(entry.icon), onClick = { actions.pickEntry(entry.id) })
            }
            val apps = picker.apps
            when {
                apps == null -> item { DeckSpinner(contentDescription = "Loading apps") }
                apps.isNotEmpty() -> {
                    val visible = picker.visibleApps
                    if (visible.isNotEmpty()) item { DeckSectionHeader("Apps") }
                    items(visible, key = { "app:" + it.path }) { app ->
                        DeckListRow(title = app.name, subtitle = app.path, leadingIcon = deckSymbol("window"), onClick = { actions.pickApp(app) })
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            DeckButton("Cancel", onClick = actions::closePicker, variant = DeckButtonVariant.Ghost)
        }
    }
}

private const val ICONS_PER_ROW = 8
private const val TALL_DIALOG_HEIGHT = 0.86f
