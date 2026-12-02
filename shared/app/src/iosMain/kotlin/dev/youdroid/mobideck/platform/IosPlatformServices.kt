package dev.youdroid.mobideck.platform

import dev.youdroid.mobideck.platform.camera.IosQrScanner
import dev.youdroid.mobideck.platform.camera.WebcamCamera

/**
 * The iOS [PlatformServices], for the iOS DI container. Webcam mode is off
 * ([IosPlatformCapabilities]), so its camera is [WebcamCamera.Unsupported] and never reached.
 */
fun iosPlatformServices(): PlatformServices = PlatformServices(
    capabilities = IosPlatformCapabilities,
    permissions = IosPlatformPermissions,
    display = IosDisplayControl,
    qrScanner = IosQrScanner(),
    webcamCamera = WebcamCamera.Unsupported,
)
