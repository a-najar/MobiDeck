package dev.youdroid.mobideck.desktop.app.relay

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckProgressBar
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.server.relay.TransferDirection

/** Intents of [TransfersScreen], bound to [TransfersViewModel]. */
class TransfersActions(
    val selectPeer: (String) -> Unit = {},
    val sendFiles: () -> Unit = {},
    val sendFolder: () -> Unit = {},
    val sendClipboard: () -> Unit = {},
    val cancel: (String) -> Unit = {},
    val reveal: (String) -> Unit = {},
    val setReceiveFiles: (Boolean) -> Unit = {},
    val setReceiveClipboard: (Boolean) -> Unit = {},
    val changeDownloadFolder: () -> Unit = {},
) {
    companion object {
        fun of(viewModel: TransfersViewModel) = TransfersActions(
            viewModel::selectPeer,
            viewModel::sendFiles,
            viewModel::sendFolder,
            viewModel::sendClipboard,
            viewModel::cancel,
            viewModel::reveal,
            viewModel::setReceiveFiles,
            viewModel::setReceiveClipboard,
            viewModel::changeDownloadFolder,
        )
    }
}

/**
 * Clipboard and files between computers (v1.6 relay), as the Electron window's Transfer tab
 * (index.html `#transfer-view`, renderer/relay.ts): "Send to another computer", "Receive from other
 * computers" and the transfers list. Stateless.
 */
@Composable
fun TransfersScreen(state: TransfersUiState, actions: TransfersActions, modifier: Modifier = Modifier) {
    ScreenFrame("Transfer", modifier, subtitle = "Clipboard and files between your computers, through your phone") {
        SendCard(state, actions)
        ReceiveCard(state, actions)
        TransfersCard(state, actions)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SendCard(state: TransfersUiState, actions: TransfersActions) {
    Card {
        CardHead("Send to another computer", "Through your phone, to another computer it is connected to.")
        val spacing = DeckTheme.spacing
        Column(Modifier.padding(horizontal = spacing.lg, vertical = spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.md)) {
            if (state.peers.isEmpty()) {
                DeckText(state.sendBlocked.orEmpty(), style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
            } else {
                DeckText("To", style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    for (peer in state.peers) {
                        DeckButton(
                            text = peer.name,
                            onClick = { actions.selectPeer(peer.id) },
                            variant = if (peer.id == state.selectedPeer?.id) DeckButtonVariant.Primary else DeckButtonVariant.Secondary,
                        )
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                if (state.canPick) {
                    DeckButton("Send files…", onClick = actions.sendFiles, enabled = state.canSend)
                    DeckButton("Send folder…", onClick = actions.sendFolder, variant = DeckButtonVariant.Secondary, enabled = state.canSend)
                }
                DeckButton("Send clipboard", onClick = actions.sendClipboard, variant = DeckButtonVariant.Secondary, enabled = state.canSend)
            }
            state.message?.let { DeckBanner(it.text, tone = if (it.isError) DeckBannerTone.Error else DeckBannerTone.Info) }
        }
    }
}

@Composable
private fun ReceiveCard(state: TransfersUiState, actions: TransfersActions) {
    Card {
        CardHead("Receive from other computers", null)
        DeckToggleRow(title = "Files", checked = state.receive.receiveFiles, onCheckedChange = actions.setReceiveFiles)
        DeckToggleRow(title = "Clipboard", subtitle = "Paste right away", checked = state.receive.receiveClipboard, onCheckedChange = actions.setReceiveClipboard)
        DeckDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xxs)) {
                DeckText("Save files to", style = DeckTheme.typography.label, color = DeckTheme.colors.textSecondary)
                DeckText(state.downloadFolder, style = DeckTheme.typography.body, maxLines = 2)
            }
            if (state.canPick) DeckButton("Change…", onClick = actions.changeDownloadFolder, variant = DeckButtonVariant.Ghost)
        }
        CardFoot("Only from computers your phone is paired with. Files never overwrite: a second copy gets “(2)”.")
    }
}

@Composable
private fun TransfersCard(state: TransfersUiState, actions: TransfersActions) {
    Card {
        CardHead("Transfers", null)
        if (state.rows.isEmpty()) {
            CardFoot("Nothing sent or received yet.")
        }
        state.rows.forEachIndexed { index, row ->
            if (index > 0) DeckDivider()
            TransferRowView(row, state.revealLabel, actions)
        }
    }
}

@Composable
private fun TransferRowView(row: TransferRow, revealLabel: String, actions: TransfersActions) {
    val spacing = DeckTheme.spacing
    val colors = DeckTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = spacing.lg, vertical = spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
            DeckText(if (row.direction == TransferDirection.Send) "↑" else "↓", style = DeckTheme.typography.bodyStrong, color = colors.accent)
            Column(Modifier.weight(1f)) {
                DeckText(row.name, style = DeckTheme.typography.bodyStrong, maxLines = 1)
                DeckText("${row.peer} · ${row.size}", style = DeckTheme.typography.caption, color = colors.textSecondary, maxLines = 1)
            }
            if (row.canCancel) DeckButton("Cancel", onClick = { actions.cancel(row.id) }, variant = DeckButtonVariant.Ghost)
            if (row.canReveal) DeckButton(revealLabel, onClick = { actions.reveal(row.id) }, variant = DeckButtonVariant.Ghost)
        }
        if (row.active) DeckProgressBar(row.percent / 100f)
        DeckText(
            row.status,
            style = DeckTheme.typography.caption,
            color = when (row.tone) {
                TransferTone.Ok -> colors.success
                TransferTone.Error -> colors.danger
                TransferTone.Idle -> colors.textSecondary
            },
        )
    }
}

/** A card of the window (styles.css `.card`). */
@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    DeckSurface(Modifier.fillMaxWidth(), shape = DeckTheme.shapes.medium) {
        Column(Modifier.padding(vertical = DeckTheme.spacing.sm), content = content)
    }
}

@Composable
private fun CardHead(title: String, description: String?) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = DeckTheme.spacing.lg, vertical = DeckTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xxs),
    ) {
        DeckText(title, style = DeckTheme.typography.bodyStrong, modifier = Modifier.semantics { heading() })
        description?.let { DeckText(it, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary) }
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
