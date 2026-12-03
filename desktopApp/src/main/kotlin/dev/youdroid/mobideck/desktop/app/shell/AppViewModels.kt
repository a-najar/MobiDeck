package dev.youdroid.mobideck.desktop.app.shell

import dev.youdroid.mobideck.desktop.app.AppServices
import dev.youdroid.mobideck.desktop.app.actions.KeyActions
import dev.youdroid.mobideck.desktop.app.actions.KeyActionsEvent
import dev.youdroid.mobideck.desktop.app.decks.DecksViewModel
import dev.youdroid.mobideck.desktop.app.editor.ActionPickTarget
import dev.youdroid.mobideck.desktop.app.editor.ActionPickerHost
import dev.youdroid.mobideck.desktop.app.editor.DeckEditorViewModel
import dev.youdroid.mobideck.desktop.app.editor.FollowPanelViewModel
import dev.youdroid.mobideck.desktop.app.strip.StripViewModel
import dev.youdroid.mobideck.desktop.app.editor.NoticeTone
import dev.youdroid.mobideck.desktop.app.phones.PhonesViewModel
import dev.youdroid.mobideck.desktop.app.settings.SettingsViewModel
import dev.youdroid.mobideck.desktop.app.status.StatusViewModel
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * One view model per screen, created once for the app's lifetime over [AppServices]. The deck
 * editor and the action picker / steps editor ([keyActions]) are wired to each other here.
 */
class AppViewModels(services: AppServices, private val scope: CoroutineScope) {
    val navigator = AppNavigator(services.companion, scope)
    val status = StatusViewModel(services.companion, scope, services.qr, services.settings.accessibility, services.lanAddresses)
    val phones = PhonesViewModel(services.companion, scope)

    /** The action picker and multi-step editor the deck editor opens; saved edits come back to [editor]. */
    val keyActions: KeyActions = KeyActions(services.editor, services.catalog, services.apps, services.platform, scope, onEvent = ::onKeyActionsEvent)

    val editor: DeckEditorViewModel = DeckEditorViewModel(
        services.editor, services.catalog, services.apps, services.images, services.platform, scope, KeyActionsPickerHost(keyActions),
    )
    val settings = SettingsViewModel(services.settings, scope, accessibilityBlocks = services.accessibilityBlocks)

    // STRIP-FOLLOW: the Touch strip screen, and the deck editor's Follow panel for its open page.
    val strip = StripViewModel(services.strip, services.editor, scope)
    val follow = FollowPanelViewModel(services.editor, services.apps, editor.state.map { it.selectedPageId }.distinctUntilChanged(), scope)

    val decks = DecksViewModel(services.profiles, scope)

    // RELAY-ENDPOINT: clipboard and files between computers.
    val transfers = dev.youdroid.mobideck.desktop.app.relay.TransfersViewModel(services.relay, services.filePicker, services.platform, scope)
    // CLIPBOARD (phase 4): the history switch and the snippet library.
    val clipboard = dev.youdroid.mobideck.desktop.app.clipboard.ClipboardViewModel(services.clipboardHistory, services.editor, scope)
    // WEBCAM-UI (phase 5): the Status screen's Webcam card and the "MobiDeck Webcam" window.
    val webcam = dev.youdroid.mobideck.desktop.app.webcam.WebcamViewModel(services.webcam, services.copyText, scope, systemExtension = services.systemExtension)
    // LOGIN-SWITCH (phase 6): the first-run note (the Electron app's files found in the shared data folder).
    val migration = dev.youdroid.mobideck.desktop.app.migration.MigrationNoteViewModel(services.migration, services.build.channel, scope)
    // WIN-PACKAGING (phase 7): the first-run firewall prompt and the Settings row (Windows only).
    val firewall = dev.youdroid.mobideck.desktop.app.firewall.FirewallViewModel(services.firewall, services.firewallRule, services.firewallPrompts, scope)

    /** First loads, off the UI thread inside each port. */
    fun start() {
        status.start()
        editor.load()
        settings.load()
        decks.load()
        clipboard.load()
        migration.load() // LOGIN-SWITCH: recorded by Main before this start (MigrationNotes.recordFirstRun)
        firewall.check() // WIN-PACKAGING: read-only; a no-op without a rule (macOS, dev runs)
        // The steps editor's load / remove failures show in the deck editor's banner.
        keyActions.steps.state.map { it.notice }.distinctUntilChanged().filterNotNull()
            .onEach { editor.showNotice(it, NoticeTone.Warning) }
            .launchIn(scope)
    }

    private fun onKeyActionsEvent(event: KeyActionsEvent): Unit = when (event) {
        is KeyActionsEvent.Saved -> editor.showSaved(event.pageId, event.keyId, event.message)
        is KeyActionsEvent.Conflict -> editor.showNotice(event.message, NoticeTone.Error)
    }
}

/** The deck editor's picker hooks, answered by the ACTIONS picker and steps editor. */
internal class KeyActionsPickerHost(private val keyActions: KeyActions) : ActionPickerHost {
    override fun pick(target: ActionPickTarget, keyLabel: String, isApp: Boolean) = when (target) {
        is ActionPickTarget.AddKey -> keyActions.pickForNewKey(target.pageId, target.slot)
        is ActionPickTarget.KeyAction ->
            if (target.gesture == KeyGesture.Tap) keyActions.pickForKey(target.keyId, keyLabel, isApp)
            else keyActions.onPickAction(target.keyId, keyLabel, target.gesture)
    }

    override fun editSteps(keyId: String, gesture: KeyGesture) = keyActions.editSteps(keyId, gesture)
}
