package dev.youdroid.mobideck.di

import android.content.Context
import android.os.Build
import dev.youdroid.mobideck.data.remote.DiskKeyImageCache
import dev.youdroid.mobideck.data.remote.NsdDesktopDiscovery
import dev.youdroid.mobideck.data.remote.SharedPrefsDeckPreferences
import dev.youdroid.mobideck.data.remote.SharedPrefsPairingStore
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.data.remote.WebSocketDeckRemote
import dev.youdroid.mobideck.data.remote.relay.RelayHub
import dev.youdroid.mobideck.domain.remote.ComputerConnections
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.PairingStore
import dev.youdroid.mobideck.platform.relay.startRelayServiceOnTransfers
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

/** Manual DI, process lifetime. The remote link lives here so it survives Activity recreation. */
class AppContainer(context: Context) {

    /** Single-threaded on purpose — see [WebSocketDeckRemote]'s threading note. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // long-lived socket; liveness comes from pings
        .pingInterval(PING_INTERVAL_S, TimeUnit.SECONDS)
        .build()

    val pairingStore: PairingStore = SharedPrefsPairingStore(context)

    private val keyImageCache = DiskKeyImageCache(File(context.cacheDir, "key-images"))

    /** v1.6: up to three computers at once, each with its own socket and reconnect. */
    val connections = ComputerConnections(
        newRemote = {
            WebSocketDeckRemote(
                client = httpClient,
                store = pairingStore,
                deviceName = Build.MODEL.take(MAX_DEVICE_NAME), // the companion rejects longer names
                scope = appScope,
                imageCache = keyImageCache,
            )
        },
        store = pairingStore,
    )

    /** The active computer's link: the deck, strip, trackpad, webcam and profiles all act on it. */
    val deckRemote: DeckRemote get() = connections.active

    /** v1.6: clipboard and file transfers routed between the connected computers. */
    val relay: ComputerRelay = RelayHub(connections, appScope)

    val desktopDiscovery: DesktopDiscovery = NsdDesktopDiscovery(context)

    val deckPreferences: DeckPreferences = SharedPrefsDeckPreferences(context)

    init {
        startRelayServiceOnTransfers(context, relay, appScope)
    }

    private companion object {
        const val CONNECT_TIMEOUT_S = 5L
        const val PING_INTERVAL_S = 10L
        const val MAX_DEVICE_NAME = 64
    }
}
