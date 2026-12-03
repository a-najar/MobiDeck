package dev.youdroid.mobideck.desktop.app.webcam

import dev.youdroid.mobideck.desktop.server.camera.CameraStatus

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
