package dev.youdroid.mobideck.desktop.app.relay

import dev.youdroid.mobideck.desktop.server.relay.PeerView
import dev.youdroid.mobideck.desktop.server.relay.TransferDirection
import dev.youdroid.mobideck.desktop.server.relay.TransferState
import dev.youdroid.mobideck.desktop.server.relay.TransferView
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Ports desktop-companion/app/relay-model.test.ts ("formats rows and the blocked state"). */
class TransfersModelTest {
    private val peer = PeerView("b0000000-0000-4000-8000-00000000000b", "Gaming PC")

    private fun view(
        direction: TransferDirection = TransferDirection.Send,
        purpose: XferPurpose = XferPurpose.Files,
        state: TransferState = TransferState.Active,
        total: Long = 4L * 1024 * 1024,
        done: Long = 1024L * 1024,
        status: String = "Sending",
    ) = TransferView("0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b", direction, purpose, peer, "Photos (3 files)", 3, total, done, state, status, true, 0)

    @Test
    fun `formats bytes`() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("300 MB", formatBytes(300L * 1024 * 1024))
        assertEquals("4.0 MB", formatBytes(4L * 1024 * 1024))
        assertEquals("2.0 GB", formatBytes(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun `formats rows`() {
        assertEquals(
            TransferRow(
                id = "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b",
                direction = TransferDirection.Send,
                peer = "To Gaming PC",
                name = "Photos (3 files)",
                size = "4.0 MB · 3 files",
                percent = 25,
                status = "Sending · 25%",
                active = true,
                canCancel = true,
                canReveal = true,
                tone = TransferTone.Idle,
            ),
            transferRow(view()),
        )
        val done = transferRow(view(direction = TransferDirection.Receive, state = TransferState.Done, done = 4L * 1024 * 1024, status = "Saved"))
        assertEquals("From Gaming PC", done.peer)
        assertEquals(TransferTone.Ok, done.tone)
        assertFalse(done.canCancel)
        assertEquals("Saved", done.status)
        assertFalse(transferRow(view(purpose = XferPurpose.Clipboard, state = TransferState.Failed)).canReveal)
        assertEquals(TransferTone.Error, transferRow(view(state = TransferState.Failed)).tone)
        assertEquals(100, transferRow(view(total = 0, done = 0, state = TransferState.Done)).percent)
        assertEquals(0, transferRow(view(total = 0, done = 0, state = TransferState.Waiting)).percent)
        assertEquals("Paused: waiting for the phone", transferRow(view(state = TransferState.Paused, status = "Paused: waiting for the phone")).status)
    }
}
