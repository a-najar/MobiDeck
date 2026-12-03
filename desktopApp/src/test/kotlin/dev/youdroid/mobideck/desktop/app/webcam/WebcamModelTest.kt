package dev.youdroid.mobideck.desktop.app.webcam

import dev.youdroid.mobideck.desktop.server.camera.CameraDemand
import dev.youdroid.mobideck.desktop.server.camera.CameraFacing
import dev.youdroid.mobideck.desktop.server.camera.CameraSource
import dev.youdroid.mobideck.desktop.server.camera.CameraStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of desktop-companion/app/webcam-model.test.ts ("webcam card"). */
class WebcamModelTest {
    private fun demand(want: Boolean) = CameraDemand(want, 1280, 720, 30)

    private fun status(
        extensionConnected: Boolean = false,
        extensionWants: Boolean = false,
        demand: CameraDemand = demand(false),
        windowOpen: Boolean = false,
        streamViewers: Int = 0,
        streamUrl: String? = null,
        streaming: CameraSource? = null,
        fps: Int = 0,
    ) = CameraStatus(extensionConnected, demand, extensionWants, windowOpen, streamViewers, streamUrl, streaming, fps)

    private fun values(s: CameraStatus) = webcamView(s)!!.rows.associate { it.label to it.value }

    @Test
    fun `is hidden when the camera is off`() {
        assertNull(webcamView(null))
    }

    @Test
    fun `says the extension is off without treating it as an error`() {
        val view = webcamView(status())!!
        assertEquals("Extension off" to WebcamTone.Idle, view.pill to view.tone)
        assertEquals(
            linkedMapOf(
                "Camera extension" to "Not running",
                "Mac apps" to "—",
                "Webcam window" to "Closed",
                "Stream viewers" to "Off",
                "Phone" to "None",
                "Frame rate" to "—",
            ).toList(),
            view.rows.map { it.label to it.value },
        )
    }

    @Test
    fun `is idle (not extension off) while the local stream for OBS runs`() {
        val view = webcamView(status(streamUrl = URL))!!
        assertEquals("Idle", view.pill)
        assertEquals(URL, view.streamUrl)
        assertEquals("0", values(status(streamUrl = URL))["Stream viewers"])
    }

    @Test
    fun `shows when a Mac app is waiting for a phone`() {
        val s = status(extensionConnected = true, extensionWants = true, demand = demand(true))
        assertEquals("Waiting for phone", webcamView(s)!!.pill)
        assertEquals("Using the camera (1280×720 @ 30 fps)", values(s)["Mac apps"])
    }

    @Test
    fun `shows the Webcam window and stream viewers as demand, apart from the extension`() {
        val s = status(extensionConnected = true, demand = demand(true), windowOpen = true, streamViewers = 2, streamUrl = URL)
        val view = webcamView(s)!!
        assertEquals("Waiting for phone", view.pill)
        assertTrue(view.windowOpen)
        assertEquals("Not using the camera", values(s)["Mac apps"])
        assertEquals("Open", values(s)["Webcam window"])
        assertEquals("2", values(s)["Stream viewers"])
    }

    @Test
    fun `shows the streaming phone, its camera and the frame rate`() {
        val s = status(
            extensionConnected = true,
            extensionWants = true,
            demand = demand(true),
            streaming = CameraSource("Pixel 9", CameraFacing.Front),
            fps = 29,
        )
        val view = webcamView(s)!!
        assertEquals("Streaming" to WebcamTone.Ok, view.pill to view.tone)
        assertEquals("Pixel 9 (front camera)" to "29 fps", values(s)["Phone"] to values(s)["Frame rate"])
    }

    @Test
    fun `is idle when connected and nobody uses the camera`() {
        assertEquals("Idle", webcamView(status(extensionConnected = true))!!.pill)
    }

    // Beyond the reference: a phone still marked streaming while nothing wants video shows no rate.
    @Test
    fun `a streaming phone without demand is idle and shows no frame rate`() {
        val s = status(extensionConnected = true, streaming = CameraSource("iPhone", CameraFacing.Back), fps = 12)
        assertEquals("Idle", webcamView(s)!!.pill)
        assertEquals("iPhone (back camera)" to "—", values(s)["Phone"] to values(s)["Frame rate"])
    }

    private companion object {
        const val URL = "http://127.0.0.1:7720/webcam"
    }
}
