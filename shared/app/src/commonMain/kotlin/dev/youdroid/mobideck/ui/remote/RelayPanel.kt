package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckProgressBar
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ClipboardStatus
import dev.youdroid.mobideck.domain.remote.RelayReasons
import dev.youdroid.mobideck.domain.remote.RelayTransfer
import dev.youdroid.mobideck.domain.remote.TransferLabel
import dev.youdroid.mobideck.domain.remote.TransferPhase
import dev.youdroid.mobideck.domain.remote.TransferPurpose

/**
 * Clipboard and files between computers (v1.6), over the deck. One row per ordered pair of
 * connected relay computers ("Copy from A → paste on B"), each with its last result, then the
 * transfers with progress and cancel. Nothing moves unless the user presses a row.
 */
@Composable
internal fun RelayPanel(state: RelayUiState, actions: RelayActions, onDismiss: () -> Unit) {
    OverlayPanel(onDismiss) {
        DeckText(stringResource(Res.string.relay_panel_title), style = DeckTheme.typography.title)
        DeckSectionHeader(stringResource(Res.string.relay_section_clipboard))
        if (state.routes.isEmpty()) {
            Hint(stringResource(Res.string.relay_clipboard_none))
        } else {
            DeckSurface(color = DeckTheme.colors.surface, modifier = Modifier.fillMaxWidth()) {
                Column {
                    state.routes.forEachIndexed { index, route ->
                        if (index > 0) DeckDivider()
                        DeckListRow(
                            title = stringResource(Res.string.relay_copy_route, route.fromName, route.toName),
                            subtitle = route.status?.let { clipboardStatusText(it, route) },
                            leadingIcon = deckSymbol("clipboard"),
                            onClick = { actions.onCopy(route) },
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
        DeckSectionHeader(stringResource(Res.string.relay_section_transfers))
        if (state.transfers.isEmpty()) {
            Hint(stringResource(Res.string.relay_transfers_none))
        } else {
            DeckSurface(color = DeckTheme.colors.surface, modifier = Modifier.fillMaxWidth()) {
                Column {
                    state.transfers.forEachIndexed { index, transfer ->
                        if (index > 0) DeckDivider()
                        TransferRow(transfer, onCancel = { actions.onCancelTransfer(transfer.id) })
                    }
                }
            }
        }
        DeckButton(stringResource(Res.string.settings_done), onClick = onDismiss, variant = DeckButtonVariant.Ghost, modifier = Modifier.align(Alignment.End))
    }
}

@Composable
private fun Hint(text: String) {
    DeckText(text, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary)
}

@Composable
private fun TransferRow(transfer: RelayTransfer, onCancel: () -> Unit) {
    val spacing = DeckTheme.spacing
    Column(Modifier.fillMaxWidth().padding(horizontal = spacing.md, vertical = spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
        TransferHeadline(transfer, onCancel)
        if (transfer.isRunning) DeckProgressBar(transfer.progress)
    }
}

/** Name, "A → B · status", and a cancel button while it runs. Shared by the banner and the list. */
@Composable
private fun TransferHeadline(transfer: RelayTransfer, onCancel: () -> Unit, extra: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            DeckText(transferTitle(transfer.label), style = DeckTheme.typography.bodyStrong, maxLines = 1)
            val details = listOfNotNull(stringResource(Res.string.relay_route, transfer.fromName, transfer.toName), transferStatusText(transfer), extra)
            DeckText(details.joinToString(" · "), style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary, maxLines = 1)
        }
        val close = deckSymbol("close")
        if (transfer.isRunning && close != null) DeckIconButton(close, stringResource(Res.string.relay_cancel_transfer), onClick = onCancel)
    }
}

/**
 * The compact banner over the deck while something runs: the first running transfer, its
 * progress and a cancel button; "+N more" when there are several. Tapping it opens the panel.
 */
@Composable
internal fun TransferBanner(state: RelayUiState, actions: RelayActions, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val running = state.running
    val first = running.firstOrNull() ?: return
    val more = (running.size - 1).takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.relay_banner_more, it, it) }
    DeckSurface(
        modifier.widthIn(max = DeckTheme.sizes.contentMaxWidth).fillMaxWidth().clickable(role = Role.Button, onClick = onOpen),
        color = DeckTheme.colors.surfaceRaised,
        shape = DeckTheme.shapes.medium,
    ) {
        Column(Modifier.padding(start = DeckTheme.spacing.md, bottom = DeckTheme.spacing.sm, end = DeckTheme.spacing.xs)) {
            TransferHeadline(first, onCancel = { actions.onCancelTransfer(first.id) }, extra = more)
            DeckProgressBar(first.progress, Modifier.padding(end = DeckTheme.spacing.sm))
        }
    }
}

@Composable
private fun transferTitle(label: TransferLabel): String = when (label) {
    is TransferLabel.File -> label.name
    is TransferLabel.Files -> pluralStringResource(Res.plurals.relay_file_count, label.count, label.count)
    TransferLabel.Clipboard -> stringResource(Res.string.relay_clipboard_label)
}

@Composable
private fun transferStatusText(transfer: RelayTransfer): String = when (transfer.phase) {
    TransferPhase.Offered -> stringResource(Res.string.relay_phase_offered, transfer.toName)
    TransferPhase.Sending -> stringResource(Res.string.relay_percent, (transfer.progress * PERCENT).toInt())
    TransferPhase.Paused -> stringResource(Res.string.relay_phase_paused)
    TransferPhase.Verifying -> stringResource(Res.string.relay_phase_verifying)
    TransferPhase.Done -> stringResource(
        if (transfer.purpose == TransferPurpose.Clipboard) Res.string.relay_phase_pasted else Res.string.relay_phase_saved,
        transfer.toName,
    )
    TransferPhase.Cancelled -> stringResource(Res.string.relay_phase_cancelled)
    TransferPhase.Failed -> reasonText(transfer.reason ?: RelayReasons.ERROR, byName = null)
}

@Composable
private fun clipboardStatusText(status: ClipboardStatus, route: ClipboardRoute): String = when (status) {
    ClipboardStatus.Sending -> stringResource(Res.string.relay_clip_sending)
    ClipboardStatus.Pasted -> stringResource(Res.string.relay_clip_pasted, route.toName)
    is ClipboardStatus.Failed -> reasonText(status.reason, status.byName ?: route.fromName.takeIf { status.reason == RelayReasons.EMPTY_CLIPBOARD })
}

/** A protocol reason code in plain words; [byName] is the computer that answered, when known. */
@Composable
internal fun reasonText(reason: String, byName: String?): String = when (reason) {
    RelayReasons.EMPTY_CLIPBOARD -> stringResource(Res.string.relay_reason_empty_clipboard, byName.orEmpty())
    RelayReasons.DISABLED ->
        if (byName != null) stringResource(Res.string.relay_reason_disabled, byName) else stringResource(Res.string.relay_reason_disabled_unnamed)
    RelayReasons.UNSUPPORTED -> stringResource(Res.string.relay_reason_unsupported, byName.orEmpty())
    RelayReasons.PEER_GONE -> stringResource(Res.string.relay_reason_peer_gone)
    RelayReasons.CANCELLED -> stringResource(Res.string.relay_phase_cancelled)
    RelayReasons.TOO_LARGE -> stringResource(Res.string.relay_reason_too_large)
    RelayReasons.NO_SPACE -> stringResource(Res.string.relay_reason_no_space)
    RelayReasons.BAD_PATH -> stringResource(Res.string.relay_reason_bad_path)
    RelayReasons.HASH_MISMATCH -> stringResource(Res.string.relay_reason_hash_mismatch)
    RelayReasons.TIMEOUT -> stringResource(Res.string.relay_reason_timeout)
    else -> stringResource(Res.string.relay_reason_other)
}

private const val PERCENT = 100

private val PreviewRelay = RelayUiState(
    routes = listOf(
        ClipboardRoute("s1", "Studio Mac", "s2", "Gaming PC", ClipboardStatus.Pasted),
        ClipboardRoute("s2", "Gaming PC", "s1", "Studio Mac", ClipboardStatus.Failed(RelayReasons.EMPTY_CLIPBOARD, "Gaming PC")),
    ),
    transfers = listOf(
        RelayTransfer("t1", TransferPurpose.Files, TransferLabel.Files(3), "Studio Mac", "Gaming PC", 1_000, 420, TransferPhase.Sending),
        RelayTransfer("t0", TransferPurpose.Files, TransferLabel.File("report.pdf"), "Gaming PC", "Studio Mac", 10, 10, TransferPhase.Done),
    ),
)

@Preview(widthDp = 420, heightDp = 800)
@Composable
private fun RelayPanelPreview() = DeckTheme {
    RelayPanel(PreviewRelay, RelayActions.None, onDismiss = {})
}

@Preview(widthDp = 420, heightDp = 120)
@Composable
private fun TransferBannerPreview() = DeckTheme {
    TransferBanner(PreviewRelay, RelayActions.None, onOpen = {}, modifier = Modifier.padding(DeckTheme.spacing.sm))
}
