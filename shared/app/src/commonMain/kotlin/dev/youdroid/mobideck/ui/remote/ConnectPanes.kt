package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.platform.LocalPlatformServices
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckCodeField
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckScaffold
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSpinner
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTextField
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ConnectionFailure
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.PairingProblem

/** Pick a nearby computer or type its address. Also shows why the last attempt failed. */
@Composable
internal fun ConnectPane(state: RemoteDeckUiState, actions: RemoteDeckActions) {
    val spacing = DeckTheme.spacing
    var scanning by rememberSaveable { mutableStateOf(false) }
    if (scanning) {
        QrScanPane(
            onLink = { link ->
                scanning = false
                actions.onPairingLink(link)
            },
            onCancel = { scanning = false },
        )
        return
    }
    CenteredColumn(scrollable = true) {
        DeckText(stringResource(Res.string.remote_connect_title), style = DeckTheme.typography.heading)
        DeckText(stringResource(Res.string.remote_connect_intro), color = DeckTheme.colors.textSecondary)
        DeckButton(
            stringResource(Res.string.qr_scan_button),
            onClick = { scanning = true },
            leadingIcon = deckSymbol("qr-code"),
            variant = DeckButtonVariant.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.computerLimitReached) DeckBanner(stringResource(Res.string.computers_limit_reached), tone = DeckBannerTone.Warning)
        (state.connection as? ConnectionState.Failed)?.let { failed ->
            DeckBanner(
                message = failed.failure.message(failed.endpoint.name),
                tone = DeckBannerTone.Error,
                action = {
                    DeckButton(
                        stringResource(Res.string.remote_try_again),
                        onClick = { actions.onConnect(failed.endpoint) },
                        variant = DeckButtonVariant.Ghost,
                    )
                },
            )
            if (failed.failure == ConnectionFailure.Unreachable) LocalNetworkHint()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeckSectionHeader(stringResource(Res.string.remote_section_nearby), Modifier.weight(1f))
            if (state.isSearching) DeckSpinner(stringResource(Res.string.remote_searching), size = DeckTheme.sizes.iconSmall)
            DeckIconButton(DeckIcons.Refresh, stringResource(Res.string.remote_refresh), onClick = actions.onRefresh)
        }
        NearbyList(state, actions)
        DeckSectionHeader(stringResource(Res.string.remote_section_manual), Modifier.padding(top = spacing.sm))
        DeckTextField(
            value = state.manualAddress,
            onValueChange = actions.onManualAddressChange,
            placeholder = stringResource(Res.string.remote_manual_placeholder),
            errorText = if (state.manualAddressInvalid) stringResource(Res.string.remote_manual_invalid) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { actions.onConnectManual() }),
            modifier = Modifier.fillMaxWidth(),
        )
        DeckButton(stringResource(Res.string.remote_connect), onClick = actions.onConnectManual, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun NearbyList(state: RemoteDeckUiState, actions: RemoteDeckActions) {
    if (state.discovered.isEmpty()) {
        DeckText(
            stringResource(if (state.isSearching) Res.string.remote_searching else Res.string.remote_none_found),
            style = DeckTheme.typography.caption,
            color = DeckTheme.colors.textSecondary,
        )
        return
    }
    DeckSurface(color = DeckTheme.colors.surfaceRaised, modifier = Modifier.fillMaxWidth()) {
        Column {
            state.discovered.forEachIndexed { index, desktop ->
                if (index > 0) DeckDivider()
                DeckListRow(
                    title = desktop.name,
                    subtitle = desktop.address,
                    leadingIcon = DeckIcons.Computer,
                    onClick = { actions.onConnect(desktop) },
                ) {
                    DeckIcon(DeckIcons.ChevronRight, contentDescription = null, tint = DeckTheme.colors.textMuted)
                }
            }
        }
    }
}

@Composable
internal fun ConnectingPane(desktopName: String, onCancel: () -> Unit) {
    CenteredColumn(alignCenter = true) {
        DeckSpinner(contentDescription = stringResource(Res.string.remote_connecting, desktopName))
        DeckText(stringResource(Res.string.remote_connecting, desktopName), textAlign = TextAlign.Center)
        DeckButton(stringResource(Res.string.remote_cancel), onClick = onCancel, variant = DeckButtonVariant.Ghost)
    }
}

/** Code entry. The code auto-submits at 6 digits; the button is there for discoverability. */
@Composable
internal fun PairingPane(state: ConnectionState.NeedsPairing, code: String, actions: RemoteDeckActions) {
    CenteredColumn(alignCenter = true, scrollable = true) {
        DeckText(
            stringResource(Res.string.remote_pair_title, state.endpoint.name),
            style = DeckTheme.typography.heading,
            textAlign = TextAlign.Center,
        )
        DeckText(
            stringResource(Res.string.remote_pair_intro),
            color = DeckTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        DeckCodeField(
            value = code,
            onValueChange = actions.onPairingCodeChange,
            length = RemoteDeckViewModel.PAIRING_CODE_LENGTH,
            contentDescription = stringResource(Res.string.remote_pair_code_description),
            isError = state.problem != null && code.isEmpty(),
            onDone = actions.onSubmitPairing,
        )
        state.problem?.let { problem -> DeckBanner(problem.message(), tone = DeckBannerTone.Error) }
        Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md)) {
            DeckButton(stringResource(Res.string.remote_cancel), onClick = actions.onDisconnect, variant = DeckButtonVariant.Ghost)
            DeckButton(
                stringResource(Res.string.remote_pair_button),
                onClick = actions.onSubmitPairing,
                enabled = code.length == RemoteDeckViewModel.PAIRING_CODE_LENGTH,
            )
        }
    }
}

/**
 * Explains why we need local-network access: before the system prompt appears, after it was
 * refused, or when the OS blocks it (iOS Local Network switch, see [LocalNetworkProblem]).
 */
@Composable
internal fun LocalNetworkPermissionScreen(
    problem: LocalNetworkProblem,
    onRequest: () -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onEnterAddress: () -> Unit = {},
) {
    val blocked = problem == LocalNetworkProblem.BlockedBySystem
    DeckScaffold {
        CenteredColumn(alignCenter = true, scrollable = true) {
            DeckIcon(DeckIcons.Computer, contentDescription = null, size = DeckTheme.sizes.spinner)
            DeckText(
                stringResource(Res.string.remote_permission_title),
                style = DeckTheme.typography.heading,
                textAlign = TextAlign.Center,
            )
            DeckText(
                stringResource(if (blocked) Res.string.remote_permission_body_blocked else Res.string.remote_permission_body),
                color = DeckTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            when (problem) {
                LocalNetworkProblem.NotAsked -> PermissionPromptButtons(denied = false, onRequest, onOpenSettings)
                LocalNetworkProblem.Denied -> PermissionPromptButtons(denied = true, onRequest, onOpenSettings)
                LocalNetworkProblem.BlockedBySystem -> BlockedBySystemButtons(onRetry, onOpenSettings, onEnterAddress)
            }
        }
    }
}

/** Android: the runtime permission can be asked again; Settings once it was refused. */
@Composable
private fun PermissionPromptButtons(denied: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    if (denied) DeckBanner(stringResource(Res.string.remote_permission_denied), tone = DeckBannerTone.Warning)
    DeckButton(stringResource(Res.string.remote_permission_grant), onClick = onRequest)
    if (denied) {
        DeckButton(
            stringResource(Res.string.remote_permission_settings),
            onClick = onOpenSettings,
            variant = DeckButtonVariant.Secondary,
        )
    }
}

/** iOS: there is no prompt to show again; only the Settings switch helps. Returning re-checks by itself. */
@Composable
private fun BlockedBySystemButtons(onRetry: () -> Unit, onOpenSettings: () -> Unit, onEnterAddress: () -> Unit) {
    DeckBanner(stringResource(Res.string.remote_permission_blocked), tone = DeckBannerTone.Warning)
    DeckButton(stringResource(Res.string.remote_permission_settings), onClick = onOpenSettings)
    DeckButton(stringResource(Res.string.remote_try_again), onClick = onRetry, variant = DeckButtonVariant.Secondary)
    // Manual entry still works for addresses Local Network privacy doesn't cover (VPN, Tailscale).
    DeckButton(stringResource(Res.string.remote_permission_enter_address), onClick = onEnterAddress, variant = DeckButtonVariant.Secondary)
}

/** Readable-width column, centred on wide screens. */
@Composable
internal fun CenteredColumn(
    alignCenter: Boolean = false,
    scrollable: Boolean = false,
    content: @Composable () -> Unit,
) {
    // Scroll gives children unbounded height, so pin a minimum of the viewport to keep centring.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scroll = if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Box(
            Modifier.fillMaxWidth().then(scroll).heightIn(min = maxHeight),
            contentAlignment = if (alignCenter) Alignment.Center else Alignment.TopCenter,
        ) {
            Column(
            modifier = Modifier
                .widthIn(max = DeckTheme.sizes.contentMaxWidth)
                .fillMaxWidth()
                .padding(DeckTheme.spacing.lg),
            horizontalAlignment = if (alignCenter) Alignment.CenterHorizontally else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.md),
            ) { content() }
        }
    }
}

/** Where a refused Local Network prompt is silent (iOS), "couldn't reach" may really mean that. */
@Composable
private fun LocalNetworkHint() {
    val platform = LocalPlatformServices.current
    if (!platform.capabilities.silentLocalNetworkDenial) return
    DeckBanner(
        message = stringResource(Res.string.remote_failed_local_network_hint),
        tone = DeckBannerTone.Info,
        action = {
            DeckButton(
                stringResource(Res.string.remote_permission_settings),
                onClick = platform.permissions::openAppSettings,
                variant = DeckButtonVariant.Ghost,
            )
        },
    )
}

@Composable
private fun ConnectionFailure.message(name: String): String = when (this) {
    ConnectionFailure.Unreachable -> stringResource(Res.string.remote_failed_unreachable, name)
    ConnectionFailure.UnsupportedVersion -> stringResource(Res.string.remote_failed_version, name)
    ConnectionFailure.ProtocolError -> stringResource(Res.string.remote_failed_protocol, name)
}

@Composable
private fun PairingProblem.message(): String = when (this) {
    PairingProblem.WrongCode -> stringResource(Res.string.remote_pair_wrong_code)
    PairingProblem.TooManyAttempts -> stringResource(Res.string.remote_pair_too_many)
    PairingProblem.PairingRevoked -> stringResource(Res.string.remote_pair_revoked)
}
