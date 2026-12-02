package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckScaffold
import dev.youdroid.mobideck.designsystem.component.DeckSpinner
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTopBar
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ConnectionFailure
import dev.youdroid.mobideck.domain.remote.PairingLink
import dev.youdroid.mobideck.domain.remote.PairingLinkResult
import dev.youdroid.mobideck.domain.remote.PairingProblem

enum class PairingLinkStep { Confirm, Pairing }

/** A scanned pairing link: waiting for the user's "Pair", or pairing. [error] = the last attempt. */
@Immutable
data class PairingLinkUi(
    val link: PairingLink,
    val step: PairingLinkStep,
    val error: PairingLinkResult? = null,
)

/**
 * "Pair with this computer?" after a QR scan. Shows who the link claims to be and where it
 * points, and pairs only on the user's tap: a QR code can come from anyone.
 */
@Composable
internal fun PairingLinkScreen(pending: PairingLinkUi, onConfirm: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val spacing = DeckTheme.spacing
    val link = pending.link
    DeckScaffold(modifier = modifier, topBar = { DeckTopBar(title = stringResource(Res.string.app_name)) }) {
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = DeckTheme.sizes.contentMaxWidth).fillMaxWidth().padding(spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(spacing.md),
            ) {
                deckSymbol("qr-code")?.let { DeckIcon(it, contentDescription = null, size = DeckTheme.sizes.spinner) }
                DeckText(stringResource(Res.string.pair_link_title), style = DeckTheme.typography.heading, textAlign = TextAlign.Center)
                DeckSurface(color = DeckTheme.colors.surfaceRaised, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                        DeckText(link.serverName, style = DeckTheme.typography.title)
                        DeckText(
                            stringResource(Res.string.pair_link_addresses, link.hosts.joinToString(", "), link.port),
                            style = DeckTheme.typography.caption,
                            color = DeckTheme.colors.textSecondary,
                        )
                    }
                }
                DeckText(stringResource(Res.string.pair_link_warning), color = DeckTheme.colors.textSecondary, textAlign = TextAlign.Center)
                pending.error?.let { DeckBanner(it.message(link.serverName), tone = DeckBannerTone.Error) }
                if (pending.step == PairingLinkStep.Pairing) {
                    DeckSpinner(contentDescription = stringResource(Res.string.pair_link_pairing, link.serverName))
                    DeckText(stringResource(Res.string.pair_link_pairing, link.serverName), textAlign = TextAlign.Center)
                    DeckButton(stringResource(Res.string.remote_cancel), onClick = onDismiss, variant = DeckButtonVariant.Ghost)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
                        DeckButton(stringResource(Res.string.remote_cancel), onClick = onDismiss, variant = DeckButtonVariant.Ghost)
                        DeckButton(stringResource(if (pending.error == null) Res.string.remote_pair_button else Res.string.remote_try_again), onClick = onConfirm)
                    }
                }
            }
        }
    }
}

@Composable
private fun PairingLinkResult.message(name: String): String = when (this) {
    PairingLinkResult.Paired -> ""
    PairingLinkResult.ServerMismatch -> stringResource(Res.string.pair_link_mismatch, name)
    PairingLinkResult.Unreachable -> stringResource(Res.string.remote_failed_unreachable, name)
    PairingLinkResult.TooManyComputers -> stringResource(Res.string.computers_limit_reached)
    is PairingLinkResult.Refused -> when (problem) {
        PairingProblem.WrongCode -> stringResource(Res.string.pair_link_code_used)
        PairingProblem.TooManyAttempts -> stringResource(Res.string.remote_pair_too_many)
        PairingProblem.PairingRevoked -> stringResource(Res.string.pair_link_code_used)
    }
    is PairingLinkResult.Failed -> when (failure) {
        ConnectionFailure.Unreachable -> stringResource(Res.string.remote_failed_unreachable, name)
        ConnectionFailure.UnsupportedVersion -> stringResource(Res.string.remote_failed_version, name)
        ConnectionFailure.ProtocolError -> stringResource(Res.string.remote_failed_protocol, name)
    }
}

private val PreviewLink = PairingLink(
    hosts = listOf("192.168.1.20", "10.0.0.5"),
    port = 7710,
    serverId = "8f1c2d3e-1111-4222-8333-944455556666",
    serverName = "Studio Mac",
    code = "123456",
)

@Preview(widthDp = 400, heightDp = 800)
@Composable
private fun PairingLinkConfirmPreview() = DeckTheme {
    PairingLinkScreen(PairingLinkUi(PreviewLink, PairingLinkStep.Confirm), onConfirm = {}, onDismiss = {})
}

@Preview(widthDp = 400, heightDp = 800)
@Composable
private fun PairingLinkMismatchPreview() = DeckTheme {
    PairingLinkScreen(PairingLinkUi(PreviewLink, PairingLinkStep.Confirm, PairingLinkResult.ServerMismatch), onConfirm = {}, onDismiss = {})
}
