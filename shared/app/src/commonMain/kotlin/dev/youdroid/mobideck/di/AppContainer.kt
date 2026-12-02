package dev.youdroid.mobideck.di

import dev.youdroid.mobideck.data.remote.DeckSocketFactory
import dev.youdroid.mobideck.data.remote.WebSocketDeckRemote
import dev.youdroid.mobideck.data.remote.relay.RelayHub
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.KeyImageCache
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.platform.PlatformServices
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual DI, process lifetime. The remote links live here so they survive screen recreation.
 *
 * Platform code builds it from the platform's implementations of the ports (Android:
 * `AppContainer(context, onRelayReady)` in androidMain; iOS: `IosAppContainer`), so the wiring of
 * the connections and the relay is written once.
 *
 * @param sockets the WebSocket transport (Android: OkHttp, iOS: Ktor Darwin).
 * @param deviceName shown on the desktop; cut to [MAX_DEVICE_NAME] (the companion rejects longer names).
 * @param ioDispatcher key-image cache I/O (Android: `Dispatchers.IO`).
 * @param onRelayReady lets the host attach background work to the relay (Android: the dataSync
 *   foreground service in :androidApp) without this module depending on the app.
 */
class AppContainer(
    sockets: DeckSocketFactory,
    val pairingStore: PairingStore,
    keyImageCache: KeyImageCache,
    val desktopDiscovery: DesktopDiscovery,
    val deckPreferences: DeckPreferences,
    deviceName: String,
    val platform: PlatformServices,
    ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    onRelayReady: (relay: ComputerRelay, scope: CoroutineScope) -> Unit = { _, _ -> },
) {

    /** Single-threaded on purpose — see [WebSocketDeckRemote]'s threading note. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** v1.6: up to three computers at once, each with its own socket and reconnect. */
    val connections = ComputerConnections(
        newRemote = {
            WebSocketDeckRemote(
                sockets = sockets,
                store = pairingStore,
                deviceName = deviceName.take(MAX_DEVICE_NAME),
                scope = appScope,
                imageCache = keyImageCache,
                ioDispatcher = ioDispatcher,
                clientFeatures = platform.capabilities.clientFeatures(),
            )
        },
        store = pairingStore,
    )

    /** The active computer's link: the deck, strip, trackpad, webcam and profiles all act on it. */
    val deckRemote: DeckRemote get() = connections.active

    /** v1.6: clipboard and file transfers routed between the connected computers. */
    val relay: ComputerRelay = RelayHub(connections, appScope)

    init {
        onRelayReady(relay, appScope)
    }

    companion object {
        const val MAX_DEVICE_NAME = 64
    }
}
