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
 * Local network: a refused Local Network prompt cannot be read back directly. The Bonjour browse
 * detects it (nw_browser waiting/failed with kDNSServiceErr_PolicyDenied / NoAuth) and the route
 * shows the local-network explainer; "Couldn't reach" still adds a Settings hint
 * ([PlatformCapabilities.silentLocalNetworkDenial]) for when no browse ran. TODO(F4): confirm the
 * reported error codes on a real iPhone.
 */
val IosPlatformCapabilities = PlatformCapabilities(
    webcam = true,
    relayFileTransfer = true,
    silentLocalNetworkDenial = true,
)
