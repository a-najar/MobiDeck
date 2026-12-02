package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.style.TextAlign
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ConnectionState

/**
 * v1.6: the deck area for a computer tab that has no deck right now — dialling, waiting for its
 * pairing code, or offline. The rail and the other tabs stay, so the user can switch away.
 */
@Composable
internal fun ComputerStatusPane(state: RemoteDeckUiState, actions: RemoteDeckActions) {
    when (val connection = state.connection) {
        is ConnectionState.Connecting -> ConnectingPane(connection.endpoint.name, actions.onDisconnect)
        is ConnectionState.NeedsPairing -> PairingPane(connection, state.pairingCode, actions)
        is ConnectionState.Failed -> OfflinePane(connection.endpoint.name, onRetry = { actions.onConnect(connection.endpoint) }, actions)
        else -> Unit // no computer selected (a QR pairing is starting): the pairing screen covers this
    }
}

@Composable
private fun OfflinePane(name: String, onRetry: () -> Unit, actions: RemoteDeckActions) {
    CenteredColumn(alignCenter = true, scrollable = true) {
        DeckIcon(DeckIcons.Computer, contentDescription = null, size = DeckTheme.sizes.spinner, tint = DeckTheme.colors.textMuted)
        DeckText(stringResource(Res.string.computers_offline_title, name), style = DeckTheme.typography.heading, textAlign = TextAlign.Center)
        DeckText(stringResource(Res.string.computers_offline_body), color = DeckTheme.colors.textSecondary, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
            DeckButton(stringResource(Res.string.computers_menu_disconnect), onClick = actions.onDisconnect, variant = DeckButtonVariant.Ghost)
            DeckButton(stringResource(Res.string.remote_try_again), onClick = onRetry)
        }
    }
}
