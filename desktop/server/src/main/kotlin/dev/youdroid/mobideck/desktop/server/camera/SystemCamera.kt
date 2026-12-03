package dev.youdroid.mobideck.desktop.server.camera

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.session.ServerLogger

/**
 * The real camera edges (main.ts: macOS only, also in a dry run): a loopback client to the Camera
 * Extension on [CameraPorts.extension] and the MJPEG server for OBS on [CameraPorts.mjpeg] with the
 * bundled placeholder. Null off macOS (no `camera` feature). Nothing connects or binds until the
 * companion starts them; neither side ever touches the Mac's camera.
 */
fun systemCameraEdges(platform: Platform, logger: ServerLogger, ports: CameraPorts = CameraPorts.fromEnv()): CameraEdges? {
    if (platform != Platform.Mac) return null
    return CameraEdges(
        ports = ports,
        extensionLink = { port -> SocketCameraExtensionLink(port, logger) },
        mjpeg = LoopbackMjpegServerStarter(LoopbackMjpegServerStarter::bundledPlaceholder, logger),
    )
}
