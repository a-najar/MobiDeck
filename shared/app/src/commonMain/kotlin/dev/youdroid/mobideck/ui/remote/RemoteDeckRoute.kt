package dev.youdroid.mobideck.ui.remote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.youdroid.mobideck.di.currentAppContainer
import dev.youdroid.mobideck.platform.LocalPlatformServices
import dev.youdroid.mobideck.platform.PlatformPermission
import dev.youdroid.mobideck.platform.PlatformPermissions
import dev.youdroid.mobideck.platform.PlatformServices

/**
 * Entry point for the remote deck: owns the platform concerns (local-network permission,
 * keep-screen-on, system bars, the Settings page) through [platform], so [RemoteDeckScreen] stays a
 * pure function of state. Provides [platform] to the screens below as [LocalPlatformServices].
 */
@Composable
fun RemoteDeckRoute(
    viewModel: RemoteDeckViewModel = viewModel(factory = RemoteDeckViewModel.Factory),
    relayViewModel: RelayViewModel = viewModel(factory = RelayViewModel.Factory),
    platform: PlatformServices = currentAppContainer().platform,
) {
    CompositionLocalProvider(LocalPlatformServices provides platform) {
        RemoteDeckContent(viewModel, relayViewModel, platform)
    }
}

@Composable
private fun RemoteDeckContent(viewModel: RemoteDeckViewModel, relayViewModel: RelayViewModel, platform: PlatformServices) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val relay by relayViewModel.state.collectAsStateWithLifecycle()
    val permissions = platform.permissions
    var granted by remember(permissions) { mutableStateOf(permissions.isGranted(PlatformPermission.LocalNetwork)) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val pairAfterPermission = remember { PairAfterPermission() }
    val requestLocalNetwork = permissions.rememberRequest(PlatformPermission.LocalNetwork) { ok ->
        granted = ok
        denied = !ok
        pairAfterPermission.onPermissionResult(ok, ready = viewModel::onLocalNetworkReady, confirm = viewModel::onConfirmPairingLink)
    }
    // The user may grant it in Settings and come back.
    LifecycleResumeEffect(permissions) {
        granted = permissions.isGranted(PlatformPermission.LocalNetwork)
        viewModel.onRetryLocalNetwork()
        onPauseOrDispose { }
    }
    LaunchedEffect(granted) { if (granted) viewModel.onLocalNetworkReady() }

    val problem = localNetworkProblem(granted, denied, blockedBySystem = state.explainsLocalNetworkBlock, pairingLinkPending = state.pairingLink != null)
    if (problem != null) {
        LocalNetworkPermissionScreen(
            problem = problem,
            onRequest = requestLocalNetwork,
            onRetry = viewModel::onRetryLocalNetwork,
            onOpenSettings = permissions::openAppSettings,
            onEnterAddress = viewModel::onDismissLocalNetworkBlock,
        )
        return
    }

    if (state.showsDeck) platform.display.ImmersiveMode()
    // A relayed transfer must not stall because the screen went to sleep.
    if (state.showsDeck || relay.isTransferring) platform.display.KeepScreenOn()
    AskForNotificationsOnTransfer(relay.isTransferring, permissions)

    RemoteDeckScreen(
        state = state,
        actions = RemoteDeckActions(
            onConnect = viewModel::onConnect,
            onRefresh = viewModel::onRefreshDiscovery,
            onManualAddressChange = viewModel::onManualAddressChange,
            onConnectManual = viewModel::onConnectManual,
            onPairingCodeChange = viewModel::onPairingCodeChange,
            onSubmitPairing = viewModel::onSubmitPairing,
            onDisconnect = viewModel::onDisconnect,
            onPageSelected = viewModel::onPageSelected,
            onKeyPressed = viewModel::onKeyPressed,
            onSlide = viewModel::onSlide,
            onStripPositionChange = viewModel::onStripPositionChange,
            onHapticStrengthChange = viewModel::onHapticStrengthChange,
            onReleaseClickChange = viewModel::onReleaseClickChange,
            onKeyGesture = viewModel::onKeyGesture,
            onFolderBack = viewModel::onFolderBack,
            onDeckTouchChange = viewModel::onDeckTouchChange,
            onFollowFrontmostAppChange = viewModel::onFollowFrontmostAppChange,
            trackpad = TrackpadActions(
                onPointerMove = viewModel::onPointerMove,
                onScroll = viewModel::onScroll,
                onClick = viewModel::onClick,
                onTypeText = viewModel::onTypeText,
                onTypeKey = viewModel::onTypeKey,
            ),
            onSelectProfile = viewModel::onSelectProfile,
            onConfirmPairingLink = { pairAfterPermission.onConfirm(granted, requestLocalNetwork, viewModel::onConfirmPairingLink) },
            onDismissPairingLink = viewModel::onDismissPairingLink,
            onPairingLink = viewModel::onPairingLink,
            computers = ComputerActions(
                onSwitch = viewModel::onSwitchComputer,
                onAdd = viewModel::onAddComputer,
                onCloseAdd = viewModel::onCloseAddComputer,
                onDisconnect = viewModel::onDisconnectComputer,
                onForget = viewModel::onForgetComputer,
            ),
            relay = RelayActions(onCopy = relayViewModel::onCopy, onCancelTransfer = relayViewModel::onCancelTransfer),
        ),
        relay = relay,
    )
}

/**
 * The transfer notification needs a permission on some platforms (Android 13+ POST_NOTIFICATIONS).
 * It's asked once, when a transfer starts (never at launch); declining only hides the notification,
 * routing goes on.
 */
@Composable
private fun AskForNotificationsOnTransfer(transferring: Boolean, permissions: PlatformPermissions) {
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = permissions.rememberRequest(PlatformPermission.Notifications) { }
    LaunchedEffect(transferring) {
        if (!transferring || asked) return@LaunchedEffect
        asked = true
        if (!permissions.isGranted(PlatformPermission.Notifications)) request()
    }
}
