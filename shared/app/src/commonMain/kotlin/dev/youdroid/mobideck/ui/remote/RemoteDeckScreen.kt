package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.ui.platform.DeckBackHandler
import androidx.compose.runtime.CompositionLocalProvider
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.domain.remote.Computer
import dev.youdroid.mobideck.domain.remote.ComputerStatus
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckHaptics
import dev.youdroid.mobideck.designsystem.foundation.LocalDeckHaptics
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.HapticStrength
import dev.youdroid.mobideck.domain.remote.StripPosition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.tooling.preview.Preview
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckScaffold
import dev.youdroid.mobideck.designsystem.component.DeckTopBar
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.DesktopEndpoint
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile

/** User intents of the remote deck, grouped so the screen signature stays readable. */
@Immutable
class RemoteDeckActions(
    val onConnect: (DesktopEndpoint) -> Unit,
    val onRefresh: () -> Unit,
    val onManualAddressChange: (String) -> Unit,
    val onConnectManual: () -> Unit,
    val onPairingCodeChange: (String) -> Unit,
    val onSubmitPairing: () -> Unit,
    val onDisconnect: () -> Unit,
    val onPageSelected: (Int) -> Unit,
    val onKeyPressed: (String) -> Unit,
    /** A touch-strip slider moved (id, 0..1). */
    val onSlide: (String, Float) -> Unit,
    /** The user picked where the touch strip goes. */
    val onStripPositionChange: (StripPosition) -> Unit,
    val onHapticStrengthChange: (HapticStrength) -> Unit,
    val onReleaseClickChange: (Boolean) -> Unit,
    /** v1.4 (T2): a hold / double-tap on a key that advertises it (tap stays [onKeyPressed]). */
    val onKeyGesture: (String, KeyGesture) -> Unit = { _, _ -> },
    // ---- v1.4 (T3): folders and follow-the-frontmost-app ----
    /** Leave the innermost folder (folder bar back button, system Back). */
    val onFolderBack: () -> Unit = {},
    /** A finger went down on / came off the deck; follow-app hints wait while one is down. */
    val onDeckTouchChange: (Boolean) -> Unit = {},
    val onFollowFrontmostAppChange: (Boolean) -> Unit = {},
    /** v1.4 trackpad & keyboard mode (T5). */
    val trackpad: TrackpadActions = TrackpadActions.None,
    /** v1.4 (T6): switch the desktop's active deck. */
    val onSelectProfile: (String) -> Unit = {},
    /** v1.4 (T6): the user confirmed / dismissed a scanned pairing link. */
    val onConfirmPairingLink: () -> Unit = {},
    val onDismissPairingLink: () -> Unit = {},
    /** A pairing link read by the in-app QR scanner → the same confirmation screen. */
    val onPairingLink: (String) -> Unit = {},
    /** v1.6: computer tabs (switch, add, disconnect, forget). */
    val computers: ComputerActions = ComputerActions.None,
    /** v1.6: clipboard between computers and transfer cancel. */
    val relay: RelayActions = RelayActions.None,
)

/** Stateless: everything comes from [state] (and [relay]), everything goes out through [actions]. */
@Composable
fun RemoteDeckScreen(
    state: RemoteDeckUiState,
    actions: RemoteDeckActions,
    modifier: Modifier = Modifier,
    relay: RelayUiState = RelayUiState(),
) {
    state.pairingLink?.let { return PairingLinkScreen(it, actions.onConfirmPairingLink, actions.onDismissPairingLink, modifier) }
    val connection = state.connection
    // v1.6: once any computer has a deck, the deck (rail + tabs) stays, whatever the active tab is doing.
    if (state.showsDeck) {
        // Deck mode: no app chrome at all — the keys are the UI. System bars are hidden while
        // the deck shows (so this padding is usually zero); KeyGridPane handles the camera cutout.
        Box(
            modifier
                .fillMaxSize()
                .background(DeckTheme.colors.background)
                .windowInsetsPadding(WindowInsets.systemBars),
        ) {
            // The mechanical feel: every key, strip button and slider reads this.
            val haptics = rememberDeckHaptics(state.hapticStrength.intensity, state.releaseClick)
            CompositionLocalProvider(LocalDeckHaptics provides haptics) { KeyGridPane(state, actions, relay) }
        }
        if (state.addingComputer) AddComputerOverlay(state, actions)
        return
    }
    DeckScaffold(
        modifier = modifier,
        topBar = { DeckTopBar(title = stringResource(Res.string.app_name)) },
    ) {
        when (connection) {
            is ConnectionState.Connecting -> ConnectingPane(connection.endpoint.name, actions.onDisconnect)
            is ConnectionState.NeedsPairing -> PairingPane(connection, state.pairingCode, actions)
            else -> ConnectPane(state, actions)
        }
    }
}

/** The rail's "+": the connect screen over the deck. Every connection stays up; Back returns to the deck. */
@Composable
private fun AddComputerOverlay(state: RemoteDeckUiState, actions: RemoteDeckActions) {
    DeckBackHandler(onBack = actions.computers.onCloseAdd)
    DeckScaffold(
        topBar = {
            DeckTopBar(title = stringResource(Res.string.computers_add_title)) {
                deckSymbol("close")?.let { DeckIconButton(it, stringResource(Res.string.computers_back_to_deck), onClick = actions.computers.onCloseAdd) }
            }
        },
    ) {
        ConnectPane(state, actions)
    }
}

private val PreviewProfile = RemoteProfile(
    name = "Streaming",
    columns = 5,
    rows = 3,
    pages = listOf(
        RemotePage(
            id = "main",
            name = "Main",
            keys = listOf(
                RemoteKey("play", 0, "Play / Pause", "⏯", null, null),
                RemoteKey("next", 1, "Next", "⏭", null, null),
                RemoteKey("mute", 2, "Mute", "🔇", 0xC9303A, null),
                RemoteKey("shot", 5, "Screenshot", "📸", 0x1A93EE, null),
                RemoteKey("hello", 7, "Say hi", null, 0xF2B33D, null),
            ),
        ),
        RemotePage(id = "apps", name = "Apps", keys = emptyList()),
    ),
)

private val PreviewActions = RemoteDeckActions({}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {})
private val PreviewDesktop = DesktopEndpoint("192.168.1.20", 7710, "Studio Mac")

@Preview(widthDp = 900, heightDp = 420)
@Composable
private fun KeyGridPreview() = DeckTheme {
    RemoteDeckScreen(
        RemoteDeckUiState(
            connection = ConnectionState.Connected(PreviewDesktop, "Studio Mac", PreviewProfile),
            keyFeedback = mapOf("mute" to KeyFeedback.Success),
            computers = PreviewOneComputer,
        ),
        PreviewActions,
    )
}

@Preview(widthDp = 420, heightDp = 900)
@Composable
private fun KeyGridPortraitPreview() = DeckTheme {
    RemoteDeckScreen(
        RemoteDeckUiState(connection = ConnectionState.Connected(PreviewDesktop, "Studio Mac", PreviewProfile), pageIndex = 0, computers = PreviewOneComputer),
        PreviewActions,
    )
}

private val PreviewOneComputer = listOf(Computer("c1", "Studio Mac", "s1", ComputerStatus.Connected, hasDeck = true, canRelay = true))
private val PreviewThreeComputers = PreviewOneComputer + listOf(
    Computer("c2", "Gaming PC", "s2", ComputerStatus.Connected, hasDeck = true, canRelay = true),
    Computer("c3", "Laptop", "s3", ComputerStatus.Offline, hasDeck = false, canRelay = false),
)

/** v1.6: three computer tabs — check the rail still fits in portrait. */
@Preview(widthDp = 400, heightDp = 860)
@Composable
private fun ThreeComputersPortraitPreview() = DeckTheme {
    RemoteDeckScreen(
        RemoteDeckUiState(
            connection = ConnectionState.Connected(PreviewDesktop, "Studio Mac", PreviewProfile),
            computers = PreviewThreeComputers,
            activeComputerId = "c1",
            serverFeatures = setOf("pointer", "camera", "relay"),
        ),
        PreviewActions,
    )
}

/** v1.6: three computer tabs in landscape (phone height). */
@Preview(widthDp = 860, heightDp = 400)
@Composable
private fun ThreeComputersLandscapePreview() = DeckTheme {
    RemoteDeckScreen(
        RemoteDeckUiState(
            connection = ConnectionState.Connected(PreviewDesktop, "Studio Mac", PreviewProfile.copy(pages = PreviewProfile.pages + PreviewProfile.pages.map { it.copy(id = it.id + "2") })),
            computers = PreviewThreeComputers,
            activeComputerId = "c2",
            serverFeatures = setOf("pointer", "camera", "relay"),
        ),
        PreviewActions,
    )
}

@Preview(widthDp = 400, heightDp = 800)
@Composable
private fun ConnectPreview() = DeckTheme {
    RemoteDeckScreen(RemoteDeckUiState(discovered = listOf(PreviewDesktop), isSearching = true), PreviewActions)
}

@Preview(widthDp = 400, heightDp = 800)
@Composable
private fun PairingPreview() = DeckTheme {
    RemoteDeckScreen(
        RemoteDeckUiState(connection = ConnectionState.NeedsPairing(PreviewDesktop, null), pairingCode = "123"),
        PreviewActions,
    )
}
