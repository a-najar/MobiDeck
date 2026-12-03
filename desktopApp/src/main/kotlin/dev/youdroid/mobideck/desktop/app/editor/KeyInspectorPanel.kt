package dev.youdroid.mobideck.desktop.app.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture

/**
 * The panel beside the grid (the Electron window's key popover, kept open): the selected key's
 * label, icon, colour, glyph and actions, "Move to" and Remove; for an empty slot, what can go
 * there; otherwise a short how-to.
 */
@Composable
internal fun KeyInspectorPanel(state: DeckEditorUiState, actions: DeckEditorActions, modifier: Modifier = Modifier) {
    DeckSurface(modifier, color = DeckTheme.colors.surface) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(DeckTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
        ) {
            val inspector = state.inspector
            val slot = state.selectedSlot
            val pageId = state.selectedPageId
            when {
                inspector != null -> KeyDetails(inspector, state.busy, state.canEditSteps, actions)
                slot != null && pageId != null -> EmptySlotDetails(slot, pageId, state.toolbar?.canAddFolder == true, actions)
                else -> Hint()
            }
        }
    }
}

@Composable
private fun ColumnScope.Hint() {
    DeckSectionHeader("Keys")
    DeckText(
        "Select a key to edit it, or an empty key to add one. Drag keys to move them; drop a key on a folder to move it in.",
        style = DeckTheme.typography.body,
        color = DeckTheme.colors.textSecondary,
    )
}

@Composable
private fun ColumnScope.EmptySlotDetails(slot: Int, pageId: String, canAddFolder: Boolean, actions: DeckEditorActions) {
    DeckSectionHeader("Empty key ${slot + 1}")
    DeckButton("Add action or app…", onClick = { actions.onAddAction(pageId, slot) }, modifier = Modifier.fillMaxWidth(), leadingIcon = DeckIcons.Plus)
    DeckButton(
        "New folder here",
        onClick = actions::askNewFolder,
        modifier = Modifier.fillMaxWidth(),
        variant = DeckButtonVariant.Secondary,
        enabled = canAddFolder,
        leadingIcon = deckSymbol("folder"),
    )
}

@Composable
private fun ColumnScope.KeyDetails(inspector: KeyInspector, busy: Boolean, canEditSteps: Boolean, actions: DeckEditorActions) {
    val keyId = inspector.keyId
    DeckSectionHeader("Key")
    DeckText(inspector.kind, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
    CommitField(
        value = inspector.label,
        key = keyId,
        placeholder = "No label",
        maxLength = ProfileLimits.MAX_LABEL,
        onCommit = { actions.renameKey(keyId, it) },
    )
    DeckListRow(
        title = "Icon",
        subtitle = if (inspector.iconIsCustom) inspector.icon else "Automatic${inspector.icon?.let { " · $it" }.orEmpty()}",
        leadingIcon = deckSymbol(inspector.icon),
        onClick = { actions.openIconChooser(keyId) },
    )
    ColourSwatches(inspector.background) { actions.setColour(keyId, it) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
        DeckText("Glyph", style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
        CommitField(
            value = inspector.glyph.orEmpty(),
            key = keyId,
            placeholder = "None",
            maxLength = ProfileLimits.MAX_GLYPH,
            onCommit = { actions.setGlyph(keyId, it) },
            modifier = Modifier.weight(1f),
        )
    }
    if (inspector.folderPageId != null) {
        DeckButton("Open folder", onClick = { actions.openFolder(keyId) }, modifier = Modifier.fillMaxWidth(), variant = DeckButtonVariant.Secondary, leadingIcon = deckSymbol("folder-open"))
    }
    if (!inspector.isNavigation) GestureRows(inspector, canEditSteps, actions)
    if (inspector.moveTargets.isNotEmpty()) {
        DeckSectionHeader("Move to")
        inspector.moveTargets.forEach { page ->
            DeckListRow(
                title = page.name,
                subtitle = if (page.hidden) "Folder" else null,
                leadingIcon = deckSymbol(if (page.hidden) "folder" else "grid"),
                onClick = { actions.moveKey(keyId, page.id) },
            )
        }
    }
    DeckDivider()
    DeckButton(
        if (inspector.folderPageId != null) "Remove folder" else "Remove key",
        onClick = { actions.removeKey(keyId) },
        modifier = Modifier.fillMaxWidth(),
        variant = DeckButtonVariant.Danger,
        enabled = !busy,
    )
}

@Composable
private fun ColumnScope.GestureRows(inspector: KeyInspector, canEditSteps: Boolean, actions: DeckEditorActions) {
    DeckSectionHeader("Actions")
    val byGesture = inspector.gestures.associateBy { it.gesture }
    for (gesture in KeyGesture.entries) {
        val line = byGesture[gesture]
        val blocked = if (gesture == KeyGesture.Tap) !inspector.canChangeTap else inspector.gestureBlocker != null
        if (blocked && line == null) continue
        DeckListRow(
            title = gestureTitle(gesture),
            subtitle = line?.let { listOfNotNull(it.title, it.detail).joinToString(" · ") } ?: "Nothing yet",
            onClick = if (blocked) null else ({ actions.onPickAction(inspector.keyId, gesture) }),
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
                    if (canEditSteps && !blocked) {
                        DeckButton("Steps…", onClick = { actions.editSteps(inspector.keyId, gesture) }, variant = DeckButtonVariant.Ghost)
                    }
                    if (line != null && gesture != KeyGesture.Tap) {
                        DeckButton("Clear", onClick = { actions.clearGesture(inspector.keyId, gesture) }, variant = DeckButtonVariant.Ghost)
                    }
                }
            },
        )
    }
    inspector.gestureBlocker?.let { DeckText(it, style = DeckTheme.typography.caption, color = DeckTheme.colors.textMuted) }
}

private fun gestureTitle(gesture: KeyGesture): String = when (gesture) {
    KeyGesture.Tap -> "Tap"
    KeyGesture.Hold -> "Hold"
    KeyGesture.Double -> "Double-tap"
}

/** The key colours (and "none") as round swatches; the chosen one is ringed. */
@Composable
private fun ColourSwatches(selected: String?, onSelect: (String?) -> Unit) {
    val options: List<String?> = listOf(null) + KEY_COLOURS
    Column {
        DeckText("Colour", style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
        options.chunked(SWATCHES_PER_ROW).forEach { row ->
            Row {
                row.forEach { colour -> Swatch(colour, selected = colour.equals(selected, ignoreCase = true), onClick = { onSelect(colour) }) }
            }
        }
    }
}

@Composable
private fun Swatch(colour: String?, selected: Boolean, onClick: () -> Unit) {
    val sizes = DeckTheme.sizes
    val colors = DeckTheme.colors
    Box(
        Modifier
            .size(sizes.minTouchTarget)
            .selectable(selected = selected, interactionSource = null, indication = rememberDeckIndication(CircleShape), role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = colour ?: "No colour" },
        contentAlignment = Alignment.Center,
    ) {
        val dot = Modifier
            .size(sizes.icon)
            .then(if (selected) Modifier.border(sizes.focusRingWidth, colors.focusRing, CircleShape) else Modifier)
        val fill = colour?.let(::userColour)
        if (fill != null) {
            Box(dot.background(fill, CircleShape))
        } else {
            Box(dot.border(sizes.divider, colors.textMuted, CircleShape), contentAlignment = Alignment.Center) {
                DeckText("–", style = DeckTheme.typography.caption, color = colors.textMuted)
            }
        }
    }
}

/**
 * A text field that saves when Enter is pressed, focus leaves it, or another key is selected / the
 * inspector closes (not on every keystroke, so a label is one edit). Clicking a grid key does not take
 * focus from the field in Compose Desktop, so the key change itself must commit ([CommitDraft]); the
 * DOM reference got a blur for free.
 */
@Composable
private fun CommitField(
    value: String,
    key: String,
    placeholder: String,
    maxLength: Int,
    onCommit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val draft = remember(key) { CommitDraft(value) }
    draft.sync(value)
    var focused by remember { mutableStateOf(false) }
    // Created per key with that key's onCommit: disposing it (another key selected, inspector gone)
    // saves what was typed for THIS key.
    val commitForKey by rememberUpdatedState(onCommit)
    DisposableEffect(key) {
        val commit = commitForKey
        onDispose { draft.pending()?.let(commit) }
    }
    DeckTextField(
        value = draft.text,
        onValueChange = { draft.text = it.take(maxLength) },
        placeholder = placeholder,
        modifier = modifier.fillMaxWidth().onFocusChanged { state ->
            if (focused && !state.isFocused) draft.pending()?.let(onCommit)
            focused = state.isFocused
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { draft.pending()?.let(onCommit) }),
    )
}

/**
 * The typed text of one key's [CommitField] against the saved [value]. Pure. A new saved value
 * (an edit landed, a reload) replaces the text only while nothing unsaved was typed.
 */
internal class CommitDraft(value: String) {
    private var saved: String = value
    var text: String by mutableStateOf(value)

    fun sync(value: String) {
        if (value == saved) return
        if (text == saved) text = value
        saved = value
    }

    /** The text to save, or null when it equals the saved value. Marks it saved. */
    fun pending(): String? = text.takeIf { it != saved }?.also { saved = it }
}

private const val SWATCHES_PER_ROW = 5
