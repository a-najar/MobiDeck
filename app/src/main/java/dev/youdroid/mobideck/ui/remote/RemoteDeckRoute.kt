package dev.youdroid.mobideck.ui.remote

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Entry point for the remote deck: owns the platform concerns (local-network permission,
 * keep-screen-on, Settings intent) so [RemoteDeckScreen] stays a pure function of state.
 */
@Composable
fun RemoteDeckRoute(
    viewModel: RemoteDeckViewModel = viewModel(factory = RemoteDeckViewModel.Factory),
    relayViewModel: RelayViewModel = viewModel(factory = RelayViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val relay by relayViewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasLocalNetworkAccess(context)) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        denied = !ok
    }
    // The user may grant it in Settings and come back.
    LifecycleResumeEffect(Unit) {
        granted = hasLocalNetworkAccess(context)
        onPauseOrDispose { }
    }
    LaunchedEffect(granted) { if (granted) viewModel.onLocalNetworkReady() }

    if (!granted) {
        LocalNetworkPermissionScreen(
            denied = denied,
            onRequest = { launcher.launch(LOCAL_NETWORK_PERMISSION) },
            onOpenSettings = { context.openAppSettings() },
        )
        return
    }

    if (state.showsDeck) ImmersiveDeck()
    // A relayed transfer must not stall because the screen went to sleep.
    if (state.showsDeck || relay.isTransferring) KeepScreenOn()
    AskForNotificationsOnTransfer(relay.isTransferring)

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
            onConfirmPairingLink = viewModel::onConfirmPairingLink,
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
 * Android 13+: the transfer notification needs POST_NOTIFICATIONS. It's asked once, when a transfer
 * starts (never at launch); declining only hides the notification, routing goes on.
 */
@Composable
private fun AskForNotificationsOnTransfer(transferring: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(transferring) {
        if (!transferring || asked) return@LaunchedEffect
        asked = true
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/**
 * While the deck is showing, hide the status and navigation bars so keys get the whole
 * screen; a swipe from the edge shows them briefly. Restored as soon as the deck goes away.
 */
@Composable
private fun ImmersiveDeck() {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    DisposableEffect(window, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** A control surface you glance at — the screen must not sleep mid-stream. */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** Android 17 (API 37): first release that enforces local-network protection for target-37 apps. */
private const val LOCAL_NETWORK_ENFORCED_SDK = 37
private const val LOCAL_NETWORK_PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

private fun hasLocalNetworkAccess(context: Context): Boolean =
    Build.VERSION.SDK_INT < LOCAL_NETWORK_ENFORCED_SDK ||
        ContextCompat.checkSelfPermission(context, LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

private fun Context.openAppSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}
