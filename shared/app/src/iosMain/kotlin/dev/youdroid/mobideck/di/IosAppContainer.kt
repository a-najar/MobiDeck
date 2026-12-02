package dev.youdroid.mobideck.di

import dev.youdroid.mobideck.data.remote.IosDataStores
import dev.youdroid.mobideck.data.remote.KtorDeckSocketFactory
import dev.youdroid.mobideck.data.remote.deckHttpClient
import dev.youdroid.mobideck.platform.iosPlatformServices
import dev.youdroid.mobideck.platform.relay.UIKitBackgroundTime
import dev.youdroid.mobideck.platform.relay.keepRelayAliveInBackground
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.UIKit.UIDevice

/**
 * The iOS [AppContainer], process lifetime (the iOS counterpart of the Android `Application`'s
 * container): Ktor Darwin sockets, Keychain / UserDefaults stores, the Caches key-image cache,
 * Bonjour discovery and the iOS platform services. Relay transfers run while the app is open; a
 * UIKit background task lets an in-flight one finish (`RelayBackgroundKeeper`).
 */
object IosAppContainer {
    val instance: AppContainer by lazy {
        AppContainer(
            sockets = KtorDeckSocketFactory(deckHttpClient(Darwin)),
            pairingStore = IosDataStores.pairingStore(),
            keyImageCache = IosDataStores.keyImageCache(),
            desktopDiscovery = IosDataStores.desktopDiscovery(),
            deckPreferences = IosDataStores.deckPreferences(),
            deviceName = UIDevice.currentDevice.name,
            platform = iosPlatformServices(),
            ioDispatcher = Dispatchers.IO,
            onRelayReady = { relay, scope -> keepRelayAliveInBackground(relay, scope, UIKitBackgroundTime) },
        )
    }
}
