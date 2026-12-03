package dev.youdroid.mobideck.desktop.app.actions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckTabs
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.catalog.ActionForm

/** Intents of [ActionPicker], bound to [ActionPickerViewModel]. */
class ActionPickerActions(
    val close: () -> Unit,
    val selectTab: (PickerTab) -> Unit,
    val setAppQuery: (String) -> Unit,
    val refreshApps: () -> Unit,
    val chooseApp: (dev.youdroid.mobideck.desktop.server.apps.InstalledApp) -> Unit,
    val setActionQuery: (String) -> Unit,
    val chooseEntry: (String) -> Unit,
    val backToList: () -> Unit,
    val setLabel: (String) -> Unit,
    val setText: (String) -> Unit,
    val setUrl: (String) -> Unit,
    val setCommand: (String) -> Unit,
    val setPlayer: (String?) -> Unit,
    val setSnippet: (String) -> Unit,
    val setClip: (String) -> Unit,
    val recordKey: (ShortcutRecorder.KeyPress) -> Unit,
    val clearShortcut: () -> Unit,
    val choosePath: (PathKind) -> Unit,
    val submit: () -> Unit,
) {
    companion object {
        fun of(vm: ActionPickerViewModel) = ActionPickerActions(
            vm::close, vm::selectTab, vm::setAppQuery, vm::refreshApps, vm::chooseApp, vm::setActionQuery, vm::chooseEntry,
            vm::backToList, vm::setLabel, vm::setText, vm::setUrl, vm::setCommand, vm::setPlayer, vm::setSnippet, vm::setClip,
            vm::recordKey, vm::clearShortcut, vm::choosePath, vm::submit,
        )

        /** No-op intents (screenshots, previews). */
        val NONE = ActionPickerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

/**
 * The action picker panel: Apps and Actions tabs with search, then the chosen entry's form. The deck
 * editor places it (a side panel or a sheet) while [ActionPickerUiState.open]. Reference: the picker
 * dialog of desktop-companion/app/renderer (index.html `#picker`, renderer.ts).
 */
@Composable
fun ActionPicker(state: ActionPickerUiState, actions: ActionPickerActions, modifier: Modifier = Modifier) {
    if (!state.open) return
    val spacing = DeckTheme.spacing
    DeckSurface(modifier.fillMaxSize(), color = DeckTheme.colors.surface) {
        Column(Modifier.fillMaxSize().padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.md)) {
            PanelHeader(state.title, onClose = actions.close)
            val form = state.form
            if (form == null) {
                DeckTabs(
                    tabs = PickerTab.entries.map { it.title },
                    selectedIndex = state.tab.ordinal,
                    onSelect = { actions.selectTab(PickerTab.entries[it]) },
                    previousGlyph = null,
                    nextGlyph = null,
                )
                state.error?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
                when (state.tab) {
                    PickerTab.Apps -> AppsTab(state, actions, Modifier.weight(1f))
                    PickerTab.Actions -> ActionsTab(state, actions, Modifier.weight(1f))
                }
            } else {
                EntryForm(state, form, actions, Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun PanelHeader(title: String, onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
        DeckText(title, style = DeckTheme.typography.heading, maxLines = 1, modifier = Modifier.weight(1f).semantics { heading() })
        deckSymbol("close")?.let { DeckIconButton(it, contentDescription = "Close", onClick = onClose) }
    }
}

@Composable
private fun AppsTab(state: ActionPickerUiState, actions: ActionPickerActions, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
            DeckTextField(state.appQuery, actions.setAppQuery, placeholder = "Search apps", modifier = Modifier.weight(1f))
            DeckIconButton(DeckIcons.Refresh, contentDescription = "Refresh the app list", onClick = actions.refreshApps)
        }
        DeckText(state.appsStatus, style = DeckTheme.typography.caption, color = DeckTheme.colors.textMuted)
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(state.shownApps, key = { it.path }) { app ->
                // Disabled while a choice is saving: a double-click must not add the app twice.
                DeckListRow(title = app.name, leadingIcon = deckSymbol("window"), onClick = if (state.busy) null else ({ actions.chooseApp(app) }))
            }
        }
    }
}

@Composable
private fun ActionsTab(state: ActionPickerUiState, actions: ActionPickerActions, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
        DeckTextField(state.actionQuery, actions.setActionQuery, placeholder = "Search actions", modifier = Modifier.fillMaxWidth())
        if (state.groups.isEmpty()) DeckText("No actions match.", style = DeckTheme.typography.caption, color = DeckTheme.colors.textMuted)
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            state.groups.forEach { group ->
                item(key = "group-${group.id}") { DeckSectionHeader(group.name, Modifier.padding(top = DeckTheme.spacing.sm)) }
                group.warning?.let { warning -> item(key = "warning-${group.id}") { WarningLine(warning) } }
                items(group.entries, key = { "entry-${it.id}" }) { entry ->
                    DeckListRow(
                        title = entry.name,
                        subtitle = ActionPickerPresenter.hintFor(entry, state.platform),
                        leadingIcon = deckSymbol(entry.icon),
                        onClick = if (entry.available) ({ actions.chooseEntry(entry.id) }) else null,
                        modifier = if (entry.available) Modifier else Modifier.alpha(DeckTheme.motion.disabledAlpha),
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryForm(state: ActionPickerUiState, form: ActionFormUi, actions: ActionPickerActions, modifier: Modifier) {
    val spacing = DeckTheme.spacing
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
            deckSymbol(form.entry.icon)?.let { DeckIcon(it, contentDescription = null, tint = DeckTheme.colors.accent) }
            DeckText(form.entry.name.removeSuffix("…"), style = DeckTheme.typography.bodyStrong)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            FormFields(state.platform, form, actions)
            FormField("Label", help = "Shown under the key on the phone (up to ${state.labelLimit} characters).") {
                DeckTextField(form.label, actions.setLabel, modifier = Modifier.fillMaxWidth())
            }
            state.error?.let { DeckBanner(it, tone = DeckBannerTone.Error) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            DeckButton("Back", onClick = actions.backToList, variant = DeckButtonVariant.Ghost)
            Spacer(Modifier.weight(1f))
            DeckButton("Cancel", onClick = actions.close, variant = DeckButtonVariant.Secondary)
            DeckButton(state.submitLabel, onClick = actions.submit, enabled = !state.busy)
        }
    }
}

@Composable
private fun FormFields(platform: Platform, form: ActionFormUi, actions: ActionPickerActions) {
    val muted = DeckTheme.colors.textMuted
    when (form.entry.form) {
        ActionForm.None -> form.entry.hint?.let { DeckText("Sends $it.", style = DeckTheme.typography.caption, color = muted) }
        ActionForm.Media -> if (platform == Platform.Mac) {
            FormField(
                "Player",
                help = "Like the media keys on your keyboard by default: controls whatever is playing (Spotify, a browser tab, Music…). Pick an app to always control that one.",
            ) {
                ChoiceRow(listOf<Pair<String?, String>>(null to "Whatever is playing") + form.players.map { it to it }, form.player, actions.setPlayer)
            }
        } else {
            DeckText("Controls whichever player is active.", style = DeckTheme.typography.caption, color = muted)
        }
        ActionForm.Shortcut -> FormField(
            "Shortcut",
            help = if (platform == Platform.Mac) {
                "Some shortcuts (like ⌘Space or ⌘Tab) are taken by macOS before MobiDeck sees them; find those under System."
            } else {
                "The Windows key can’t be sent; use Ctrl, Alt and Shift."
            },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
                ShortcutBox(
                    shown = form.keys?.let { dev.youdroid.mobideck.desktop.server.catalog.ShortcutText.format(it, platform) },
                    pending = form.pendingKeys,
                    onKey = actions.recordKey,
                    modifier = Modifier.weight(1f),
                )
                if (form.keys != null) DeckButton("Clear", onClick = actions.clearShortcut, variant = DeckButtonVariant.Ghost)
            }
            form.recorderMessage?.let { DeckText(it, style = DeckTheme.typography.caption, color = DeckTheme.colors.danger) }
        }
        ActionForm.Text -> FormField("Text", help = "Typed into the app in front, as if from the keyboard. New lines press Enter.") {
            DeckTextArea(form.text, actions.setText, placeholder = "Text to type when the key is pressed", contentDescription = "Text")
        }
        ActionForm.Url -> FormField("Web address") {
            DeckTextField(form.url, actions.setUrl, placeholder = "https://example.com", modifier = Modifier.fillMaxWidth())
        }
        ActionForm.Path -> FormField("File or folder", help = "Opens with its usual app; folders open in the file manager.") {
            Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
                DeckButton("Choose file…", onClick = { actions.choosePath(PathKind.File) }, variant = DeckButtonVariant.Secondary)
                DeckButton("Choose folder…", onClick = { actions.choosePath(PathKind.Folder) }, variant = DeckButtonVariant.Secondary)
            }
            DeckText(form.picked?.path ?: "Nothing chosen yet.", style = DeckTheme.typography.caption, color = if (form.picked == null) muted else DeckTheme.colors.textSecondary)
        }
        ActionForm.Shell -> {
            WarningLine(
                "The command runs with your account’s full permissions every time the key is pressed " +
                    "(${if (platform == Platform.Windows) "PowerShell" else "/bin/sh"}). Only use commands you understand and trust.",
            )
            FormField("Command") {
                DeckTextArea(
                    form.command,
                    actions.setCommand,
                    placeholder = if (platform == Platform.Windows) "Start-Process notepad" else "say hello",
                    contentDescription = "Command",
                    monospace = true,
                )
            }
        }
        ActionForm.Snippet -> FormField("Snippet", help = "Types the snippet’s text; {date}, {time} and {clipboard} are filled in when the key is pressed.") {
            if (form.snippets.isEmpty()) {
                DeckText("This deck has no snippets yet.", style = DeckTheme.typography.caption, color = muted)
            } else {
                form.snippets.forEach { snippet ->
                    val chosen = snippet.id == form.snippet
                    DeckListRow(
                        title = snippet.name,
                        modifier = Modifier.semantics {
                            role = Role.RadioButton
                            selected = chosen
                        },
                        subtitle = snippet.id,
                        leadingIcon = deckSymbol("snippet"),
                        onClick = { actions.setSnippet(snippet.id) },
                        trailing = { if (chosen) DeckText("Selected", style = DeckTheme.typography.caption, color = DeckTheme.colors.accent) },
                    )
                }
            }
        }
        ActionForm.Clip -> FormField("Clipboard item", help = "1 is the newest. Needs clipboard history (1–${form.clipMax}).") {
            DeckTextField(form.clip, actions.setClip, modifier = Modifier.fillMaxWidth())
        }
        ActionForm.Peer -> DeckText(
            "Sends to the other computer your phone is connected to.",
            style = DeckTheme.typography.caption,
            color = muted,
        )
    }
}
