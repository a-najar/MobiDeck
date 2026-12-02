package dev.youdroid.mobideck.platform

import dev.youdroid.mobideck.iosSystemBars
import dev.youdroid.mobideck.platform.camera.IosQrScanner
import dev.youdroid.mobideck.platform.camera.IosWebcamCamera

/** The iOS [PlatformServices], for the iOS DI container. */
fun iosPlatformServices(): PlatformServices = PlatformServices(
    capabilities = IosPlatformCapabilities,
    permissions = IosPlatformPermissions,
    display = IosDisplayControl(iosSystemBars),
    qrScanner = IosQrScanner(),
    webcamCamera = IosWebcamCamera,
)
