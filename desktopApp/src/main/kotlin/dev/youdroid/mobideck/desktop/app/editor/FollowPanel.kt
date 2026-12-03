package dev.youdroid.mobideck.desktop.app.editor

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.component.DeckToggle
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** Intents of [FollowPanel], bound to [FollowPanelViewModel]. */
class FollowActions(
    val toggleExpanded: () -> Unit = {},
    val setEnabled: (Boolean) -> Unit = {},
    val setDraft: (String) -> Unit = {},
    val addDraft: () -> Unit = {},
    val addApp: (String) -> Unit = {},
    val removeApp: (String) -> Unit = {},
    val setDefaultPage: (String?) -> Unit = {},
    val dismissNotice: () -> Unit = {},
) {
    companion object {
        fun of(viewModel: FollowPanelViewModel) = FollowActions(
            viewModel::toggleExpanded,
            viewModel::setEnabled,
            viewModel::setDraft,
            viewModel::addDraft,
            viewModel::addApp,
            viewModel::removeApp,
            viewModel::setDefaultPage,
            viewModel::dismissNotice,
        )
    }
}

/**
 * Follow the app in front, for the page open in the deck editor (index.html `#follow-panel`):
 * collapsed to one line under the grid; expanded, the switch, “Show “page” when [apps] is in
 * front” with an app field, and the page for other apps. Stateless.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowPanel(state: FollowUiState, actions: FollowActions, modifier: Modifier = Modifier) {
    if (!state.available) return
    val spacing = DeckTheme.spacing
    DeckSurface(modifier.fillMaxWidth(), shape = DeckTheme.shapes.medium) {
        Column(Modifier.padding(horizontal = spacing.lg, vertical = spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
                deckSymbol("window")?.let { DeckIcon(it, contentDescription = null, size = DeckTheme.sizes.iconSmall) }
                Column(Modifier.weight(1f)) {
                    DeckText("Follow the app in front", style = DeckTheme.typography.bodyStrong)
                    if (!state.expanded) DeckText(state.summary, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary, maxLines = 1)
                }
                if (state.expanded) DeckToggle(state.enabled, onCheckedChange = actions.setEnabled, enabled = !state.busy)
                DeckButton(if (state.expanded) "Done" else "Edit", onClick = actions.toggleExpanded, variant = DeckButtonVariant.Ghost)
            }
            if (state.expanded) Expanded(state, actions)
            state.notice?.let { notice ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    DeckText(
                        notice.message,
                        style = DeckTheme.typography.caption,
                        color = if (notice.error) DeckTheme.colors.danger else DeckTheme.colors.success,
                        modifier = Modifier.weight(1f),
                    )
                    DeckButton("Dismiss", onClick = actions.dismissNotice, variant = DeckButtonVariant.Ghost)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Expanded(state: FollowUiState, actions: FollowActions) {
    val spacing = DeckTheme.spacing
    val editable = state.enabled && !state.busy
    FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
        Label("Show “${state.pageName}” when")
        if (state.matches.isEmpty()) Label("no app yet", muted = true)
        state.matches.forEach { match -> AppChip(match, enabled = editable) { actions.removeApp(match) } }
        Label("is in front")
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
        DeckTextField(
            value = state.draft,
            onValueChange = { if (editable) actions.setDraft(it) },
            placeholder = "App name, bundle id or exe…",
            modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { actions.addDraft() }),
        )
        DeckButton("Add", onClick = actions.addDraft, variant = DeckButtonVariant.Secondary, enabled = state.canAdd)
    }
    if (state.suggestions.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.xs), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            state.suggestions.forEach { name -> Suggestion(name, enabled = editable) { actions.addApp(name) } }
        }
    }
    DeckText("Other apps:", style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
    FlowRow(
        Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        state.options.forEach { option ->
            Option(option.label, selected = option.pageId == state.defaultPageId, enabled = editable) { actions.setDefaultPage(option.pageId) }
        }
    }
}

@Composable
private fun Label(text: String, muted: Boolean = false) {
    DeckText(
        text,
        style = DeckTheme.typography.body,
        color = if (muted) DeckTheme.colors.textMuted else DeckTheme.colors.textPrimary,
        modifier = Modifier.padding(vertical = DeckTheme.spacing.xs),
    )
}

/** An app that brings up the page, with its remove button. */
@Composable
private fun AppChip(match: String, enabled: Boolean, onRemove: () -> Unit) {
    val spacing = DeckTheme.spacing
    DeckSurface(color = DeckTheme.colors.surfaceRaised, shape = DeckTheme.shapes.pill) {
        Row(Modifier.padding(start = spacing.md), verticalAlignment = Alignment.CenterVertically) {
            DeckText(match, style = DeckTheme.typography.label, maxLines = 1)
            // The small cross sits in a full-size touch target (the pill grows to fit it).
            Box(
                Modifier
                    .size(DeckTheme.sizes.minTouchTarget)
                    .clickable(enabled = enabled, role = Role.Button, interactionSource = null, indication = rememberDeckIndication(DeckTheme.shapes.pill), onClick = onRemove)
                    .semantics { contentDescription = "Stop showing this page for $match" },
                contentAlignment = Alignment.Center,
            ) {
                DeckIcon(deckSymbol("close") ?: DeckIcons.Home, contentDescription = null, size = DeckTheme.sizes.iconSmall)
            }
        }
    }
}

/** The page for other apps: one radio pill of a [selectableGroup]. */
@Composable
private fun Option(text: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Pill(
        text,
        highlighted = selected,
        modifier = Modifier.selectable(
            selected = selected,
            enabled = enabled,
            role = Role.RadioButton,
            interactionSource = null,
            indication = rememberDeckIndication(DeckTheme.shapes.pill),
            onClick = onClick,
        ),
    )
}

/** An installed app matching the draft: a button that adds it. */
@Composable
private fun Suggestion(name: String, enabled: Boolean, onClick: () -> Unit) {
    Pill(
        name,
        highlighted = false,
        modifier = Modifier
            .clickable(enabled = enabled, role = Role.Button, interactionSource = null, indication = rememberDeckIndication(DeckTheme.shapes.pill), onClick = onClick)
            .semantics { contentDescription = "Add $name" },
    )
}

@Composable
private fun Pill(text: String, highlighted: Boolean, modifier: Modifier) {
    DeckSurface(
        modifier.defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget),
        color = if (highlighted) DeckTheme.colors.accent else DeckTheme.colors.surfaceRaised,
        contentColor = if (highlighted) DeckTheme.colors.background else DeckTheme.colors.textPrimary,
        shape = DeckTheme.shapes.pill,
    ) {
        Box(Modifier.defaultMinSize(minHeight = DeckTheme.sizes.minTouchTarget).padding(horizontal = DeckTheme.spacing.md), contentAlignment = Alignment.Center) {
            DeckText(text, style = DeckTheme.typography.label, maxLines = 1)
        }
    }
}

