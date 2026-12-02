package dev.youdroid.mobideck.platform

import dev.youdroid.mobideck.domain.remote.ClientFeatures

/**
 * What this platform build can do. Screens hide a feature that is off — they never show it and
 * then fail. Each platform's DI provides its value (Android: [Full], iOS: `IosPlatformCapabilities`).
 */
data class PlatformCapabilities(
    /** v1.5 Webcam mode: the phone's camera as the desktop's webcam. */
    val webcam: Boolean,
    /**
     * Clipboard and file relay between computers (Android: dataSync foreground service
     * `RelayTransferService`; iOS: while open, plus a UIKit background task to finish an in-flight
     * transfer).
     */
    val relayFileTransfer: Boolean,
    /**
     * True where the OS refuses local-network access without telling the app (iOS: no API reads
     * the Local Network answer). An unreachable desktop then also points at that Settings switch.
     */
    val silentLocalNetworkDenial: Boolean = false,
) {
    /**
     * The client features this build announces on hello/pair: `camera` and `relay` only when the
     * platform can actually serve them, so a desktop never starts a flow this phone would stall.
     */
    fun clientFeatures(): List<String> = ClientFeatures.ALL.filter { feature ->
        when (feature) {
            ClientFeatures.CAMERA -> webcam
            ClientFeatures.RELAY -> relayFileTransfer
            else -> true
        }
    }

    companion object {
        /** Everything on: the Android app. */
        val Full = PlatformCapabilities(webcam = true, relayFileTransfer = true)
    }
}
