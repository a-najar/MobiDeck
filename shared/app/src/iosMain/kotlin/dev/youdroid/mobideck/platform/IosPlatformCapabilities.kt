package dev.youdroid.mobideck.platform

/**
 * What the iOS app can do. Screens hide what is off.
 *
 * - Webcam: AVFoundation behind the common frame pacer (`IosWebcamCamera`); backpressure comes from
 *   `deckHttpClient`'s bounded outgoing frame channels.
 * - Relay: clipboard/file routing between computers while the app is open; a UIKit background task
 *   lets an in-flight transfer finish and cancels it on expiry (`RelayBackgroundKeeper`).
 */
/*
 * TODO(iOS local network): a refused Local Network prompt cannot be read back, so "Couldn't reach"
 *  adds a Settings hint ([PlatformCapabilities.silentLocalNetworkDenial]). Detecting the denial
 *  (nw_browser waiting state with kDNSServiceErr_PolicyDenied) needs a device to verify against.
 */
val IosPlatformCapabilities = PlatformCapabilities(
    webcam = true,
    relayFileTransfer = true,
    silentLocalNetworkDenial = true,
)
