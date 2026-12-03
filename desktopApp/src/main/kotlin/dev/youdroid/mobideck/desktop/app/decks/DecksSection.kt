package dev.youdroid.mobideck.desktop.app.decks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.server.profiles.ProfileSummary
import dev.youdroid.mobideck.desktop.server.profiles.RiskyAction

/** Intents of [DecksSection], bound to [DecksViewModel]. */
class DecksActions(
    val select: (String) -> Unit,
    val startCreate: () -> Unit = {},
    val startRename: (String) -> Unit = {},
    val startDuplicate: (String) -> Unit = {},
    val editPrompt: (String) -> Unit = {},
    val submitPrompt: () -> Unit = {},
    val cancelPrompt: () -> Unit = {},
    val requestDelete: (String) -> Unit = {},
    val export: (String) -> Unit = {},
    val pickImport: () -> Unit = {},
    val setImportConfirmed: (Boolean) -> Unit = {},
    val commitImport: () -> Unit = {},
    val cancelImport: () -> Unit = {},
) {
    companion object {
        fun of(viewModel: DecksViewModel) = DecksActions(
            select = viewModel::select,
            startCreate = viewModel::startCreate,
            startRename = viewModel::startRename,
            startDuplicate = viewModel::startDuplicate,
            editPrompt = viewModel::editPrompt,
            submitPrompt = viewModel::submitPrompt,
            cancelPrompt = viewModel::cancelPrompt,
            requestDelete = viewModel::requestDelete,
            export = viewModel::export,
            pickImport = viewModel::pickImport,
            setImportConfirmed = viewModel::setImportConfirmed,
            commitImport = viewModel::commitImport,
            cancelImport = viewModel::cancelImport,
        )
    }
}

/** FOUNDATION's call shape (switch only); the window uses the [DecksActions] overload. */
@Composable
fun DecksSection(state: DecksUiState, onSelect: (String) -> Unit, modifier: Modifier = Modifier) =
    DecksSection(state, DecksActions(onSelect), modifier)

/**
 * Settings › Decks (Electron: the "Decks" card of index.html + renderer/profiles.ts): every deck on
 * this computer with Use / Rename / Duplicate / Export… / Delete, New deck, and Import… with a
 * preview that lists every command or app the deck would run. Stateless over [DecksUiState]. Deck
 * names and imported commands come from files other people may have made: they are shown as text.
 */
@Composable
fun DecksSection(state: DecksUiState, actions: DecksActions, modifier: Modifier = Modifier) {
    val spacing = DeckTheme.spacing
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            DeckSectionHeader("Decks", Modifier.weight(1f))
            DeckButton("New deck", actions.startCreate, variant = DeckButtonVariant.Secondary, enabled = state.canCreate, leadingIcon = DeckIcons.Plus)
            DeckButton("Import…", actions.pickImport, variant = DeckButtonVariant.Secondary, enabled = !state.busy, leadingIcon = DeckIcons.Download)
        }
        state.message?.let { DeckBanner(it.text, tone = if (it.isError) DeckBannerTone.Error else DeckBannerTone.Info) }
        state.prompt?.let { NamePromptPanel(it, actions) }
        state.importing?.let { ImportPanel(it, state.busy, actions) }
        state.profiles.profiles.forEach { deck -> DeckCard(deck, armed = state.armedDelete == deck.id, busy = state.busy, actions) }
        DeckText(
            "One deck is on your phones at a time; phones can switch it too.",
            style = DeckTheme.typography.caption,
            color = DeckTheme.colors.textMuted,
        )
    }
}

@Composable
private fun DeckCard(deck: ProfileSummary, armed: Boolean, busy: Boolean, actions: DecksActions) {
    val spacing = DeckTheme.spacing
    val colors = DeckTheme.colors
    DeckSurface(Modifier.fillMaxWidth(), color = if (deck.active) colors.surfaceRaised else colors.surface) {
        Column(Modifier.padding(spacing.xs)) {
            DeckListRow(
                title = deck.name,
                subtitle = deckSubtitle(deck),
                trailing = {
                    when {
                        deck.active -> DeckText("ON PHONES", style = DeckTheme.typography.label, color = colors.accent)
                        deck.valid -> DeckButton("Use", { actions.select(deck.id) }, enabled = !busy)
                    }
                },
            )
            Row(Modifier.padding(horizontal = spacing.sm), horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                DeckButton("Rename", { actions.startRename(deck.id) }, variant = DeckButtonVariant.Ghost, enabled = !busy)
                DeckButton("Duplicate", { actions.startDuplicate(deck.id) }, variant = DeckButtonVariant.Ghost, enabled = !busy)
                if (deck.valid) DeckButton("Export…", { actions.export(deck.id) }, variant = DeckButtonVariant.Ghost, enabled = !busy)
                if (!deck.isDefault) {
                    DeckButton(
                        if (armed) "Confirm delete" else "Delete",
                        { actions.requestDelete(deck.id) },
                        variant = if (armed) DeckButtonVariant.Danger else DeckButtonVariant.Ghost,
                        enabled = !busy,
                    )
                }
            }
        }
    }
}

/** "profile.json" for the default deck, why a broken one can't be used, else nothing. Pure. */
fun deckSubtitle(deck: ProfileSummary): String? = when {
    !deck.valid -> "Has errors — fix the file to use it"
    deck.isDefault -> "profile.json"
    else -> null
}

@Composable
private fun NamePromptPanel(prompt: NamePrompt, actions: DecksActions) {
    val spacing = DeckTheme.spacing
    DeckSurface(Modifier.fillMaxWidth(), color = DeckTheme.colors.surfaceRaised) {
        Column(Modifier.padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            DeckText(prompt.title, style = DeckTheme.typography.heading)
            DeckTextField(
                value = prompt.value,
                onValueChange = actions.editPrompt,
                placeholder = "Deck name",
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { actions.submitPrompt() }),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                DeckButton("Save", actions.submitPrompt, enabled = prompt.canSubmit)
                DeckButton("Cancel", actions.cancelPrompt, variant = DeckButtonVariant.Ghost)
            }
        }
    }
}

@Composable
private fun ImportPanel(dialog: ImportDialog, busy: Boolean, actions: DecksActions) {
    val spacing = DeckTheme.spacing
    val colors = DeckTheme.colors
    val preview = dialog.preview
    DeckSurface(Modifier.fillMaxWidth(), color = colors.surfaceRaised) {
        Column(Modifier.padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            DeckText("Import “${preview.name}”", style = DeckTheme.typography.heading)
            DeckText(importSummary(preview.pages, preview.keys, preview.images), style = DeckTheme.typography.body, color = colors.textSecondary)
            if (dialog.needsConfirmation) {
                DeckBanner(
                    "This deck runs commands or opens apps on this computer. Import it only if you trust where it came from.",
                    tone = DeckBannerTone.Warning,
                )
                preview.risky.forEach { action ->
                    DeckListRow(title = action.detail, subtitle = "${riskLabel(action.kind)} · ${action.path}")
                }
                DeckToggleRow(
                    title = "I trust these commands and apps",
                    checked = dialog.confirmed,
                    onCheckedChange = actions.setImportConfirmed,
                )
            }
            dialog.error?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                DeckButton("Import deck", actions.commitImport, enabled = dialog.canSave && !busy)
                DeckButton("Cancel", actions.cancelImport, variant = DeckButtonVariant.Ghost)
            }
        }
    }
}

/** "2 page(s), 9 key(s), 1 image(s)." as the reference words it. Pure. */
fun importSummary(pages: Int, keys: Int, images: Int): String = "$pages page(s), $keys key(s), $images image(s)."

fun riskLabel(kind: RiskyAction.Kind): String = when (kind) {
    RiskyAction.Kind.Shell -> "Runs a command"
    RiskyAction.Kind.OpenApp -> "Opens an app"
}
