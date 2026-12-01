package dev.youdroid.mobideck.di

import android.content.Context
import android.os.Build
import dev.youdroid.mobideck.data.remote.DiskKeyImageCache
import dev.youdroid.mobideck.data.remote.NsdDesktopDiscovery
import dev.youdroid.mobideck.data.remote.SharedPrefsDeckPreferences
import dev.youdroid.mobideck.data.remote.SharedPrefsPairingStore
import dev.youdroid.mobideck.domain.remote.DeckPreferences
import dev.youdroid.mobideck.data.remote.WebSocketDeckRemote
import dev.youdroid.mobideck.domain.remote.DeckRemote
import dev.youdroid.mobideck.domain.remote.DesktopDiscovery
import dev.youdroid.mobideck.domain.remote.PairingStore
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

    val deckRemote: DeckRemote = WebSocketDeckRemote(
        client = httpClient,
        store = pairingStore,
        deviceName = Build.MODEL.take(MAX_DEVICE_NAME), // the companion rejects longer names
        scope = appScope,
        imageCache = DiskKeyImageCache(File(context.cacheDir, "key-images")),
    )

    val desktopDiscovery: DesktopDiscovery = NsdDesktopDiscovery(context)

    val deckPreferences: DeckPreferences = SharedPrefsDeckPreferences(context)

    private companion object {
        const val CONNECT_TIMEOUT_S = 5L
        const val PING_INTERVAL_S = 10L
        const val MAX_DEVICE_NAME = 64
    }
}
