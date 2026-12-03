package dev.youdroid.mobideck.desktop.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import dev.youdroid.mobideck.designsystem.component.DeckNavItem
import dev.youdroid.mobideck.designsystem.component.DeckNavRail
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.desktop.app.actions.ActionPickerActions
import dev.youdroid.mobideck.desktop.app.actions.MultiStepActions
import dev.youdroid.mobideck.desktop.app.clipboard.ClipboardActions
import dev.youdroid.mobideck.desktop.app.clipboard.ClipboardScreen
import dev.youdroid.mobideck.desktop.app.decks.DecksActions
import dev.youdroid.mobideck.desktop.app.decks.DecksSection
import dev.youdroid.mobideck.desktop.app.editor.FollowActions
import dev.youdroid.mobideck.desktop.app.editor.FollowPanel
import dev.youdroid.mobideck.desktop.app.strip.StripActions
import dev.youdroid.mobideck.desktop.app.strip.StripScreen
import dev.youdroid.mobideck.desktop.app.phones.PhonesScreen
import dev.youdroid.mobideck.desktop.app.relay.TransfersScreen
import dev.youdroid.mobideck.desktop.app.settings.SettingsActions
import dev.youdroid.mobideck.desktop.app.settings.SettingsScreen
import dev.youdroid.mobideck.desktop.app.status.StatusActions
import dev.youdroid.mobideck.desktop.app.status.StatusScreen

/** The main window: the section rail and the selected screen. */
@Composable
fun AppShell(viewModels: AppViewModels, modifier: Modifier = Modifier) {
    val destination by viewModels.navigator.destination.collectAsState()
    AppFrame(destination, viewModels.navigator::navigate, modifier) {
        // LOGIN-SWITCH (phase 6): the first-run note sits above every screen until "Got it".
        Column(Modifier.fillMaxSize()) {
            dev.youdroid.mobideck.desktop.app.migration.MigrationNoteHost(viewModels.migration)
            dev.youdroid.mobideck.desktop.app.firewall.FirewallPromptHost(viewModels.firewall) // WIN-PACKAGING
            Box(Modifier.weight(1f).fillMaxSize()) { ShellScreen(destination, viewModels) }
        }
    }
}

/** The selected screen. */
@Composable
private fun ShellScreen(destination: AppDestination, viewModels: AppViewModels) {
    when (destination) {
        AppDestination.Status -> {
            val state by viewModels.status.state.collectAsState()
            StatusScreen(state, StatusActions.of(viewModels.status), webcam = { dev.youdroid.mobideck.desktop.app.webcam.WebcamCardHost(viewModels.webcam) })
        }
        AppDestination.Phones -> {
            val state by viewModels.phones.state.collectAsState()
            PhonesScreen(state, viewModels.phones::requestRevoke)
        }
        AppDestination.Deck -> {
            val state by viewModels.editor.state.collectAsState()
            val picker by viewModels.keyActions.picker.state.collectAsState()
            val steps by viewModels.keyActions.steps.state.collectAsState()
            val follow by viewModels.follow.state.collectAsState()
            DeckWorkspace(
                state, viewModels.editor,
                picker, ActionPickerActions.of(viewModels.keyActions.picker),
                steps, MultiStepActions.of(viewModels.keyActions.steps),
                follow = { FollowPanel(follow, FollowActions.of(viewModels.follow)) },
            )
        }
        AppDestination.Strip -> {
            val state by viewModels.strip.state.collectAsState()
            StripScreen(state, StripActions.of(viewModels.strip))
        }
        // -- CLIPBOARD (phase 4) --
        AppDestination.Clipboard -> {
            val state by viewModels.clipboard.state.collectAsState()
            ClipboardScreen(state, ClipboardActions.of(viewModels.clipboard))
        }
        // -- RELAY-ENDPOINT (phase 4) --
        AppDestination.Transfers -> {
            val state by viewModels.transfers.state.collectAsState()
            LaunchedEffect(Unit) { viewModels.transfers.load() }
            TransfersScreen(state, dev.youdroid.mobideck.desktop.app.relay.TransfersActions.of(viewModels.transfers))
        }
        AppDestination.Settings -> {
            val state by viewModels.settings.state.collectAsState()
            val decks by viewModels.decks.state.collectAsState()
            // Access may have been granted in System Settings meanwhile (the reference re-checks on focus).
            LaunchedEffect(Unit) {
                viewModels.settings.refreshAccessibility()
                viewModels.settings.refreshLoginItem() // LOGIN-SWITCH: it may have been allowed in System Settings
                viewModels.firewall.refresh() // WIN-PACKAGING: the rule may have changed outside the app
            }
            val firewall by viewModels.firewall.state.collectAsState() // WIN-PACKAGING
            SettingsScreen(
                state, SettingsActions.of(viewModels.settings), decks = { DecksSection(decks, DecksActions.of(viewModels.decks)) },
                firewall = firewall, firewallActions = dev.youdroid.mobideck.desktop.app.firewall.FirewallActions.of(viewModels.firewall),
            )
        }
    }
}

/** The rail plus [content]; stateless (also used by the screenshot tests). */
@Composable
fun AppFrame(
    destination: AppDestination,
    onNavigate: (AppDestination) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val destinations = AppDestination.entries
    Row(modifier.fillMaxSize()) {
        DeckNavRail(
            items = destinations.map { DeckNavItem(it.label, deckSymbol(it.icon) ?: DeckIcons.Home) },
            selectedIndex = destinations.indexOf(destination),
            onSelect = { onNavigate(destinations[it]) },
        )
        Box(Modifier.weight(1f).fillMaxSize()) { content() }
    }
}
