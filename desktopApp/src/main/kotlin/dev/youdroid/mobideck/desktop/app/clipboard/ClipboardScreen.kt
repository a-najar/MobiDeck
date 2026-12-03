package dev.youdroid.mobideck.desktop.app.clipboard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.app.common.StatusDot
import dev.youdroid.mobideck.desktop.server.snippets.SnippetLimits

/** Intents of [ClipboardScreen], bound to [ClipboardViewModel]. */
class ClipboardActions(
    val setHistoryEnabled: (Boolean) -> Unit,
    val setMaxItems: (Int) -> Unit,
    val addClipboardPage: () -> Unit,
    val dismissNotice: () -> Unit,
    val newSnippet: () -> Unit,
    val editSnippet: (String) -> Unit,
    val setDraftName: (String) -> Unit,
    val setDraftText: (String) -> Unit,
    val insertPlaceholder: (String) -> Unit,
    val saveDraft: () -> Unit,
    val deleteDraftSnippet: () -> Unit,
    val closeDraft: () -> Unit,
) {
    companion object {
        fun of(viewModel: ClipboardViewModel) = ClipboardActions(
            viewModel::setHistoryEnabled,
            viewModel::setMaxItems,
            viewModel::addClipboardPage,
            viewModel::dismissNotice,
            viewModel::newSnippet,
            viewModel::editSnippet,
            viewModel::setDraftName,
            viewModel::setDraftText,
            { token -> viewModel.insertPlaceholder(token) },
            viewModel::saveDraft,
            viewModel::deleteDraftSnippet,
            viewModel::closeDraft,
        )
    }
}

/**
 * Clipboard history and snippets, as the Electron window's Settings › "Clipboard history" and
 * "Snippets" cards (app/renderer/clipboard.ts): the privacy switch with "keep the last n copies" (the
 * copies themselves are never shown), "Add Clipboard page", and the snippet library with its editor
 * dialog. Stateless.
 */
@Composable
fun ClipboardScreen(state: ClipboardUiState, actions: ClipboardActions, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        ScreenFrame("Clipboard & snippets") {
            state.settings.problem?.let { DeckBanner(it, tone = DeckBannerTone.Warning) }
            state.notice?.let { notice ->
                DeckBanner(notice.message, tone = if (notice.tone == ClipboardNoticeTone.Error) DeckBannerTone.Error else DeckBannerTone.Info)
            }
            Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DeckSectionHeader("Clipboard history", Modifier.weight(1f))
                    StatePill(state.settings)
                }
                HistoryCard(state.settings, actions)
            }
            SnippetsSection(state, actions)
        }
        state.draft?.let { SnippetDialog(it, actions) }
    }
}

@Composable
private fun HistoryCard(view: ClipboardSettingsView, actions: ClipboardActions) {
    Card {
        Box(Modifier.alpha(if (view.available) 1f else DeckTheme.motion.disabledAlpha)) {
            DeckToggleRow(
                title = "Clipboard history",
                subtitle = "Paste your recent copies from the phone.",
                checked = view.enabled,
                onCheckedChange = { if (view.available) actions.setHistoryEnabled(it) },
            )
        }
        DeckDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md),
        ) {
            Column(Modifier.weight(1f).alpha(if (view.maxItemsEnabled) 1f else DeckTheme.motion.disabledAlpha)) {
                DeckText("Keep the last", style = DeckTheme.typography.bodyStrong)
                DeckText("copies (${view.minItems}–${view.maxItemsLimit})", style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
            }
            MaxItemsStepper(view, actions.setMaxItems)
        }
        DeckDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                DeckText("Clipboard page", style = DeckTheme.typography.bodyStrong)
                DeckText("A deck page of keys that paste your recent copies.", style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
            }
            DeckButton("Add Clipboard page", onClick = actions.addClipboardPage, variant = DeckButtonVariant.Secondary, leadingIcon = deckSymbol("clipboard"))
        }
        CardFoot(
            "Off by default. While on and a phone is connected, MobiDeck keeps your last copies (text only) in memory on this " +
                "computer — never saved, never shown here. Items a password manager marks as private are skipped. " +
                "Clipboard keys show a short preview and type the full text when pressed.",
        )
    }
}

@Composable
private fun MaxItemsStepper(view: ClipboardSettingsView, onChange: (Int) -> Unit) {
    val enabled = view.maxItemsEnabled
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
        StepButton("−", "Keep fewer copies", onClick = { onChange(view.maxItems - 1) }, enabled = enabled && view.maxItems > view.minItems)
        DeckText(
            view.maxItems.toString(),
            style = DeckTheme.typography.heading,
            modifier = Modifier.width(DeckTheme.sizes.minTouchTarget).alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        StepButton("+", "Keep more copies", onClick = { onChange(view.maxItems + 1) }, enabled = enabled && view.maxItems < view.maxItemsLimit)
    }
}

/** A − / + button of the stepper, announced by [description] (no Material icon set: plain glyphs). */
@Composable
private fun StepButton(glyph: String, description: String, onClick: () -> Unit, enabled: Boolean) {
    DeckButton(
        glyph,
        onClick = onClick,
        variant = DeckButtonVariant.Secondary,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = description },
    )
}

/** `.pill` / `.pill.ok` with the state line. */
@Composable
private fun StatePill(view: ClipboardSettingsView) {
    DeckSurface(color = DeckTheme.colors.surfaceHigh, shape = DeckTheme.shapes.pill) {
        Row(
            Modifier.padding(horizontal = DeckTheme.spacing.md, vertical = DeckTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
        ) {
            StatusDot(if (view.enabled) DeckTheme.colors.success else DeckTheme.colors.textMuted)
            DeckText(view.stateLine, style = DeckTheme.typography.label, maxLines = 1)
        }
    }
}

@Composable
private fun SnippetsSection(state: ClipboardUiState, actions: ClipboardActions) {
    val library = state.snippets
    Column(verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeckSectionHeader("Snippets", Modifier.weight(1f))
            DeckButton("New snippet", onClick = actions.newSnippet, variant = DeckButtonVariant.Secondary, enabled = library?.canAdd == true, leadingIcon = DeckIcons.Plus)
        }
        Card {
            when {
                library == null -> CardFoot(state.deckProblem ?: "Loading the deck…")
                library.items.isEmpty() -> CardFoot("No snippets yet.")
                else -> library.items.forEachIndexed { index, snippet ->
                    if (index > 0) DeckDivider()
                    DeckListRow(
                        title = snippet.name,
                        subtitle = SnippetLibraryView.preview(snippet.text),
                        leadingIcon = deckSymbol("snippet"),
                        onClick = { actions.editSnippet(snippet.id) },
                    ) {
                        DeckButton("Edit", onClick = { actions.editSnippet(snippet.id) }, variant = DeckButtonVariant.Ghost)
                    }
                }
            }
            CardFoot(
                "Snippets are typed into the app in front by a Snippet key, with {date}, {time}, {datetime} and {clipboard} filled in. " +
                    "Write {{ or }} for a literal brace. They belong to this deck.",
            )
        }
    }
}

@Composable
private fun SnippetDialog(draft: SnippetDraft, actions: ClipboardActions) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(draft.id) { runCatching { focus.requestFocus() } }
    Box(
        Modifier
            .fillMaxSize()
            .background(DeckTheme.colors.scrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = actions.closeDraft)
            .onPreviewKeyEvent { event -> (event.key == Key.Escape).also { if (it) actions.closeDraft() } },
        contentAlignment = Alignment.Center,
    ) {
        DeckSurface(
            Modifier
                .width(DeckTheme.sizes.dialogWidth)
                // Clicks inside the card must not reach the scrim.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
            color = DeckTheme.colors.surfaceRaised,
        ) {
            Column(Modifier.padding(DeckTheme.spacing.xl), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
                DeckText(draft.title, style = DeckTheme.typography.heading, modifier = Modifier.semantics { heading() })
                FieldLabel("Name")
                DeckTextField(
                    value = draft.name,
                    onValueChange = actions.setDraftName,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    placeholder = "Email sign-off",
                )
                FieldLabel("Text")
                DeckTextField(
                    value = draft.text,
                    onValueChange = actions.setDraftText,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = "Best regards,\nAhmad",
                    errorText = draft.error,
                    minLines = TEXT_LINES,
                    maxLines = TEXT_LINES * 2,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
                    ClipboardViewModel.PLACEHOLDERS.forEach { (token, _) ->
                        DeckButton(token, onClick = { actions.insertPlaceholder(token) }, variant = DeckButtonVariant.Secondary)
                    }
                }
                DeckText(
                    ClipboardViewModel.PLACEHOLDERS.joinToString("  ·  ") { (token, help) -> "$token ${help.lowercase()}" } +
                        "  ·  ${draft.text.length}/${SnippetLimits.MAX_TEXT}",
                    style = DeckTheme.typography.caption,
                    color = DeckTheme.colors.textSecondary,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    if (draft.canDelete) {
                        DeckButton(
                            if (draft.deleteArmed) "Confirm delete" else "Delete",
                            onClick = actions.deleteDraftSnippet,
                            variant = if (draft.deleteArmed) DeckButtonVariant.Danger else DeckButtonVariant.Ghost,
                        )
                    }
                    Box(Modifier.weight(1f))
                    DeckButton("Cancel", onClick = actions.closeDraft, variant = DeckButtonVariant.Ghost)
                    DeckButton("Save", onClick = actions.saveDraft)
                }
            }
        }
    }
}

@Composable
private fun FieldLabel(text: String) {
    DeckText(text, style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
}

/** A card of the window (styles.css `.card`): raised surface, rows inside. */
@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    DeckSurface(Modifier.fillMaxWidth(), shape = DeckTheme.shapes.medium) {
        Column(Modifier.padding(vertical = DeckTheme.spacing.sm), content = content)
    }
}

@Composable
private fun CardFoot(text: String) {
    DeckText(
        text,
        style = DeckTheme.typography.caption,
        color = DeckTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
    )
}

private const val TEXT_LINES = 4
