package dev.youdroid.mobideck.desktop.app.webcam

import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionStatus

// v1.5 webcam: the Status screen's "Webcam" card. Pure, ported from
// desktop-companion/app/webcam-model.ts (the texts are the reference's; TypeScript wins).

enum class WebcamTone { Ok, Idle }

data class WebcamRow(val label: String, val value: String)

data class WebcamView(
    /** Short state for the card's pill. */
    val pill: String,
    val tone: WebcamTone,
    val rows: List<WebcamRow>,
    /** The loopback page for OBS (Browser Source); null while the local stream isn't running. */
    val streamUrl: String?,
    val windowOpen: Boolean,
)

/** Null (no card) when the camera is off, i.e. not on macOS or the server isn't running. */
fun webcamView(status: CameraStatus?): WebcamView? {
    if (status == null) return null
    val demand = status.demand
    val streaming = status.streaming
    val size = "${demand.width}×${demand.height} @ ${demand.fps} fps"
    val rows = listOf(
        WebcamRow("Camera extension", if (status.extensionConnected) "Connected" else "Not running"),
        WebcamRow(
            "Mac apps",
            when {
                !status.extensionConnected -> NONE
                status.extensionWants -> "Using the camera ($size)"
                else -> "Not using the camera"
            },
        ),
        WebcamRow("Webcam window", if (status.windowOpen) "Open" else "Closed"),
        WebcamRow("Stream viewers", if (status.streamUrl == null) "Off" else status.streamViewers.toString()),
        WebcamRow("Phone", streaming?.let { "${it.deviceName} (${it.facing.wire} camera)" } ?: "None"),
        WebcamRow("Frame rate", if (streaming != null && demand.want) "${status.fps} fps" else NONE),
    )
    fun view(pill: String, tone: WebcamTone) = WebcamView(pill, tone, rows, status.streamUrl, status.windowOpen)
    return when {
        streaming != null && demand.want -> view("Streaming", WebcamTone.Ok)
        demand.want -> view("Waiting for phone", WebcamTone.Idle)
        // Not an error: the extension is optional, and the local stream for OBS works without it.
        !status.extensionConnected && status.streamUrl == null -> view("Extension off", WebcamTone.Idle)
        else -> view("Idle", WebcamTone.Idle)
    }
}

private const val NONE = "—"

// ---- Phase 6 SIGNING-EXTENSION: the embedded Camera Extension's install row ----
// Texts from mac-camera/MobiDeckCamera/ExtensionManager.swift (the separate camera app's status view).

/** What the install row's button does. */
enum class ExtensionAction(val label: String) {
    Install("Install camera"),
    OpenSettings("Open System Settings"),
    Retry("Try again"),
}

data class ExtensionRowView(
    /** Short state ("Needs approval"). */
    val value: String,
    /** One sentence under it: what to do, or why not. */
    val detail: String,
    val action: ExtensionAction?,
    val tone: WebcamTone,
)

/** Pure: the install row for [status]. Every state says something (an ad-hoc build explains itself). */
fun extensionRow(status: SystemExtensionStatus): ExtensionRowView = when (status) {
    SystemExtensionStatus.Unknown -> ExtensionRowView("Checking…", "Looking for the MobiDeck camera extension.", null, WebcamTone.Idle)
    SystemExtensionStatus.NotInstalled -> ExtensionRowView(
        "Not installed",
        "Click “Install camera” to add “MobiDeck Camera” to your Mac.",
        ExtensionAction.Install,
        WebcamTone.Idle,
    )
    SystemExtensionStatus.Activating -> ExtensionRowView("Installing…", "macOS is checking the camera extension.", null, WebcamTone.Idle)
    SystemExtensionStatus.NeedsApproval -> ExtensionRowView(
        "Needs approval",
        "Open System Settings → General → Login Items & Extensions → Camera Extensions and allow MobiDeck Camera.",
        ExtensionAction.OpenSettings,
        WebcamTone.Idle,
    )
    SystemExtensionStatus.Active -> ExtensionRowView(
        "Active",
        "“MobiDeck Camera” is available in FaceTime, Zoom, Meet, Photo Booth and other video apps.",
        null,
        WebcamTone.Ok,
    )
    SystemExtensionStatus.RestartRequired -> ExtensionRowView("Restart required", "Restart your Mac to finish the change.", null, WebcamTone.Idle)
    is SystemExtensionStatus.Failed -> ExtensionRowView("Error", status.message, ExtensionAction.Retry, WebcamTone.Idle)
    is SystemExtensionStatus.Unsupported -> ExtensionRowView("Not available", status.reason, null, WebcamTone.Idle)
}
