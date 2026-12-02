package dev.youdroid.mobideck

import androidx.compose.ui.window.ComposeUIViewController
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.di.IosAppContainer
import dev.youdroid.mobideck.platform.deeplink.PendingDeepLinkEffect
import dev.youdroid.mobideck.ui.remote.RelayViewModel
import dev.youdroid.mobideck.ui.remote.RemoteDeckRoute
import dev.youdroid.mobideck.ui.remote.RemoteDeckViewModel
import platform.UIKit.UIViewController

/**
 * iOS entry point, called from the SwiftUI host (iosApp/iosApp/ContentView.swift) through the
 * "MobiDeckShared" framework as `MainViewControllerKt.MainViewController()`.
 *
 * The container is process-wide ([IosAppContainer]), the iOS counterpart of the Android
 * `Application`'s container. `mobideck://` links arrive through [handleDeepLink] and only open the
 * pairing confirmation screen.
 *
 * Info.plist sets `CADisableMinimumFrameDurationOnPhone`, which Compose's strict plist check requires.
 */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController = ComposeUIViewController {
    DeckTheme {
        val container = IosAppContainer.instance
        val viewModel: RemoteDeckViewModel = viewModel(factory = RemoteDeckViewModel.factory(container))
        val relayViewModel: RelayViewModel = viewModel(factory = RelayViewModel.factory(container))
        PendingDeepLinkEffect(iosDeepLinks, viewModel::onPairingLink)
        RemoteDeckRoute(viewModel, relayViewModel, container.platform)
    }
}
