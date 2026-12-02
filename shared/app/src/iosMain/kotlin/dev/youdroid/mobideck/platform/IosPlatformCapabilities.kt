package dev.youdroid.mobideck.platform

/**
 * What the iOS app can do in this first cut. Screens hide what is off.
 *
 * TODO(iOS webcam): Webcam mode needs an AVCaptureVideoDataOutput → JPEG pipeline behind the same
 *  frame pacer as Android (domain/remote/Webcam.kt; its atomicfu locks already work on Kotlin/Native),
 *  plus an engine-level send-queue check (DeckSocket.queueSize() through Ktor Darwin only sees the
 *  session's queue). Until then it is off.
 * TODO(iOS relay): iOS has no foreground service; clipboard/file relay between computers would need a
 *  background-task strategy (BGProcessingTask / URLSession background transfers). Off for now.
 */
/*
 * TODO(iOS local network): a refused Local Network prompt cannot be read back, so "Couldn't reach"
 *  adds a Settings hint ([PlatformCapabilities.silentLocalNetworkDenial]). Detecting the denial
 *  (nw_browser waiting state with kDNSServiceErr_PolicyDenied) needs a device to verify against.
 */
val IosPlatformCapabilities = PlatformCapabilities(
    webcam = false,
    relayFileTransfer = false,
    silentLocalNetworkDenial = true,
)
