package dev.youdroid.mobideck.desktop.app.shell

import dev.youdroid.mobideck.desktop.app.AppServices
import dev.youdroid.mobideck.desktop.app.actions.KeyActions
import dev.youdroid.mobideck.desktop.app.decks.DecksViewModel
import dev.youdroid.mobideck.desktop.app.editor.DeckEditorViewModel
import dev.youdroid.mobideck.desktop.app.phones.PhonesViewModel
import dev.youdroid.mobideck.desktop.app.settings.SettingsViewModel
import dev.youdroid.mobideck.desktop.app.status.StatusViewModel
import kotlinx.coroutines.CoroutineScope

/**
 * One view model per screen, created once for the app's lifetime over [AppServices]. Shared file:
 * each agent edits only its own constructor line (append arguments, never reorder).
 */
class AppViewModels(services: AppServices, scope: CoroutineScope) {
    val navigator = AppNavigator(services.companion, scope)
    val status = StatusViewModel(services.companion, scope, services.qr, services.settings.accessibility, services.lanAddresses)
    val phones = PhonesViewModel(services.companion, scope)
    val editor = DeckEditorViewModel(services.editor, services.catalog, services.apps, services.images, services.platform, scope)
    val settings = SettingsViewModel(services.settings, scope)
    val decks = DecksViewModel(services.profiles, scope)

    /** First loads, off the UI thread inside each port. */
    fun start() {
        status.start()
        editor.load()
        settings.load()
        decks.load()
    }

    /** ACTIONS: the action picker and multi-step editor the deck editor opens (`keyActions.onPickAction(…)`). */
    val keyActions = KeyActions(services.editor, services.catalog, services.apps, services.platform, scope)
}
