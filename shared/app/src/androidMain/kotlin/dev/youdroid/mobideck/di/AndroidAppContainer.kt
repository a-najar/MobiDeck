package dev.youdroid.mobideck.di

import android.content.Context
import android.os.Build
import dev.youdroid.mobideck.data.remote.DiskKeyImageCache
import dev.youdroid.mobideck.data.remote.NsdDesktopDiscovery
import dev.youdroid.mobideck.data.remote.OkHttpDeckSocketFactory
import dev.youdroid.mobideck.data.remote.SharedPrefsDeckPreferences
import dev.youdroid.mobideck.data.remote.SharedPrefsPairingStore
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.platform.AndroidDisplayControl
import dev.youdroid.mobideck.platform.AndroidPlatformPermissions
import dev.youdroid.mobideck.platform.PlatformCapabilities
import dev.youdroid.mobideck.platform.PlatformServices
import dev.youdroid.mobideck.platform.camera.AndroidQrScanner
import dev.youdroid.mobideck.platform.camera.AndroidWebcamCamera
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient

/**
 * The Android [AppContainer]: OkHttp sockets, SharedPreferences stores, the disk key-image cache,
 * NSD discovery and every platform capability on. Built once by the `Application` (:androidApp).
 *
 * [onRelayReady] lets the app attach background work to the relay (the dataSync foreground service).
 */
fun AppContainer(
    context: Context,
    onRelayReady: (context: Context, relay: ComputerRelay, scope: CoroutineScope) -> Unit = { _, _, _ -> },
): AppContainer {
    val appContext = context.applicationContext
    return AppContainer(
        sockets = OkHttpDeckSocketFactory(deckOkHttpClient()),
        pairingStore = SharedPrefsPairingStore(appContext),
        keyImageCache = DiskKeyImageCache(File(appContext.cacheDir, KEY_IMAGES_DIR)),
        desktopDiscovery = NsdDesktopDiscovery(appContext),
        deckPreferences = SharedPrefsDeckPreferences(appContext),
        deviceName = Build.MODEL,
        platform = androidPlatformServices(appContext),
        ioDispatcher = Dispatchers.IO,
        onRelayReady = { relay, scope -> onRelayReady(appContext, relay, scope) },
    )
}

/** Everything on: Android has the camera pipeline and the relay foreground service. */
fun androidPlatformServices(context: Context): PlatformServices = PlatformServices(
    capabilities = PlatformCapabilities.Full,
    permissions = AndroidPlatformPermissions(context),
    display = AndroidDisplayControl,
    qrScanner = AndroidQrScanner(context),
    webcamCamera = AndroidWebcamCamera,
)

private fun deckOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.SECONDS) // long-lived socket; liveness comes from pings
    .pingInterval(PING_INTERVAL_S, TimeUnit.SECONDS)
    .build()

private const val CONNECT_TIMEOUT_S = 5L
private const val PING_INTERVAL_S = 10L
private const val KEY_IMAGES_DIR = "key-images"
