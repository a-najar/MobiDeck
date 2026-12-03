package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.fakes.RecordingPhoneRelayLink
import dev.youdroid.mobideck.protocol.relay.Mdx1
import dev.youdroid.mobideck.protocol.relay.Mdx1Decode
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.ResumeOffset
import dev.youdroid.mobideck.protocol.relay.WirePeer
import dev.youdroid.mobideck.protocol.relay.XferFile
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ports desktop-companion/src/relay/sender.test.ts. */
class RelaySenderTest {
    private val id = "0f8e4a2c-1b3d-4e5f-8a9b-0c1d2e3f4a5b"
    private val peer = WirePeer("b1d0c0de-0000-4000-8000-000000000002", "PC")

    private fun data(size: Int, seed: Int) = bytes(size, seed, step = 31)

    private class Setup(val link: RecordingPhoneRelayLink, val sender: RelaySender)

    private fun RelayTestRig.setup(files: List<ByteArray>): Setup {
        val link = RecordingPhoneRelayLink()
        val sender = RelaySender(id, peer, XferPurpose.Files, files.mapIndexed { i, f -> bufferSource("f$i.bin", f) }, env(), link)
        return Setup(link, sender)
    }

    private fun RecordingPhoneRelayLink.sentBytes(): Long = synchronized(frames) { frames.sumOf { it.size - RelayWire.HEADER_BYTES.toLong() } }

    @Test
    fun `offers then streams only after xferAccept`() = RelayTestRig().run {
        val (link, sender) = setup(listOf(data(10, 1))).let { it.link to it.sender }
        sender.start()
        assertEquals(RelayMessage.XferOfferOut(id, peer.id, XferPurpose.Files, listOf(XferFile("f0.bin", 10)), 10), link.sent[0])
        settle()
        assertEquals(0, link.frames.size)
        assertEquals(SenderState.Offered, sender.state)
    }

    @Test
    fun `keeps at most 4 MiB beyond the last xferProgress (window flow control)`() = RelayTestRig().run {
        val file = data(10 * MiB + 123, 7)
        val (link, sender) = setup(listOf(file)).let { it.link to it.sender }
        sender.start()
        sender.onAccept(link, listOf(ResumeOffset(0, 0)))
        until(what = "a full window") { link.sentBytes() >= RelayWire.SEND_WINDOW_BYTES }
        settle()
        assertEquals(RelayWire.SEND_WINDOW_BYTES.toLong(), link.sentBytes(), "exactly one window, then it waits")
        assertTrue(link.frames.all { it.size - RelayWire.HEADER_BYTES <= RelayWire.MAX_PAYLOAD_BYTES })

        sender.onProgress(link, MiB.toLong())
        until(what = "one more MiB") { link.sentBytes() == 5L * MiB }
        settle()
        assertEquals(5L * MiB, link.sentBytes())

        // Progress up to the end lets the rest through, then xferEnd with the hash.
        var r = 2L * MiB
        while (r <= file.size) {
            sender.onProgress(link, r)
            r += MiB
        }
        sender.onProgress(link, file.size.toLong())
        until(what = "xferEnd") { link.last<RelayMessage.XferEnd>() != null }
        assertEquals(file.size.toLong(), link.sentBytes())
        assertEquals(RelayMessage.XferEnd(id, listOf(sha(file))), link.last<RelayMessage.XferEnd>())
        assertEquals(SenderState.Finishing, sender.state)
        // Chunks are contiguous and in order.
        var expected = 0L
        for (frame in link.frames) {
            val header = (Mdx1.decode(frame) as Mdx1Decode.Ok).header
            assertEquals(expected, header.offset)
            expected += header.payloadBytes
        }
        sender.onDone(RelayMessage.XferDone.Saved(id, "f0.bin"))
        assertEquals(SenderState.Done, sender.state)
        assertEquals("f0.bin", sender.saved)
    }

    @Test
    fun `resumes from the accept offsets - file by file - in order`() = RelayTestRig().run {
        val a = data(300_000, 1)
        val b = data(50_000, 2)
        val (link, sender) = setup(listOf(a, b)).let { it.link to it.sender }
        sender.start()
        sender.onAccept(link, listOf(ResumeOffset(0, 262_144), ResumeOffset(1, 0)))
        until { link.last<RelayMessage.XferEnd>() != null }
        val chunks = link.frames.map { (Mdx1.decode(it) as Mdx1Decode.Ok).header }.map { Triple(it.fileIndex, it.offset, it.payloadBytes) }
        assertEquals(listOf(Triple(0L, 262_144L, 300_000 - 262_144), Triple(1L, 0L, 50_000)), chunks)
        assertEquals(262_144L, sender.received, "what the receiver already held counts as received")
    }

    @Test
    fun `a re-accept on a new link (resume) restarts from the new offsets`() = RelayTestRig().run {
        val file = data(9 * MiB, 3)
        val (link, sender) = setup(listOf(file)).let { it.link to it.sender }
        sender.start()
        sender.onAccept(link, listOf(ResumeOffset(0, 0)))
        until { link.sentBytes() == RelayWire.SEND_WINDOW_BYTES.toLong() }
        sender.linkLost(link)
        assertEquals(SenderState.Paused, sender.state)
        val next = RecordingPhoneRelayLink()
        sender.onAccept(next, listOf(ResumeOffset(0, 3L * MiB)))
        // Held bytes count as received: one full window beyond 3 MiB goes out on the new link.
        until(what = "window on the new link") { next.sentBytes() == RelayWire.SEND_WINDOW_BYTES.toLong() }
        settle()
        assertEquals(RelayWire.SEND_WINDOW_BYTES.toLong(), next.sentBytes())
        assertEquals(3L * MiB, (Mdx1.decode(next.frames[0]) as Mdx1Decode.Ok).header.offset)
        assertTrue(sender.boundTo(next))
    }

    @Test
    fun `a dropped link pauses - after the resume window it fails PEER_GONE`() = RelayTestRig().run {
        val (link, sender) = setup(listOf(data(10, 1))).let { it.link to it.sender }
        sender.start()
        sender.linkLost(link)
        assertEquals(SenderState.Paused, sender.state)
        timers.fire()
        assertEquals(SenderState.Failed, sender.state)
        assertEquals(RelayWire.PEER_GONE, sender.reason)
        assertEquals("The other computer went away", sender.status())
    }

    @Test
    fun `an offer nobody accepts times out (TIMEOUT - told to the phone)`() = RelayTestRig().run {
        val (link, sender) = setup(listOf(data(10, 1))).let { it.link to it.sender }
        sender.start()
        timers.fire()
        assertEquals(SenderState.Failed, sender.state)
        assertEquals(RelayMessage.XferCancel(id, RelayWire.TIMEOUT), link.last<RelayMessage.XferCancel>())
    }

    @Test
    fun `cancel tells the other side - a cancel or a failed done from it ends the transfer`() = RelayTestRig().run {
        val one = setup(listOf(data(10, 1)))
        one.sender.start()
        one.sender.cancel()
        assertEquals(RelayMessage.XferCancel(id, RelayWire.CANCELLED), one.link.last<RelayMessage.XferCancel>())
        assertEquals(SenderState.Cancelled, one.sender.state)

        val two = setup(listOf(data(10, 1)))
        two.sender.start()
        two.sender.onCancel(RelayWire.NO_SPACE)
        assertEquals(SenderState.Failed, two.sender.state)
        assertEquals(RelayWire.NO_SPACE, two.sender.reason)

        val three = setup(listOf(data(10, 1)))
        three.sender.start()
        three.sender.onAccept(three.link, listOf(ResumeOffset(0, 0)))
        until { three.link.last<RelayMessage.XferEnd>() != null }
        three.sender.onDone(RelayMessage.XferDone.Failed(id, RelayWire.HASH_MISMATCH))
        assertEquals(SenderState.Failed, three.sender.state)
        assertEquals(0, timers.count, "no timer left running")
    }

    @Test
    fun `a resume offset past the end of a file is an error`() = RelayTestRig().run {
        val (link, sender) = setup(listOf(data(10, 1))).let { it.link to it.sender }
        sender.start()
        sender.onAccept(link, listOf(ResumeOffset(0, 11)))
        assertEquals(SenderState.Failed, sender.state)
        assertEquals(RelayWire.ERROR, link.last<RelayMessage.XferCancel>()?.reason)
    }

    @Test
    fun `empty files - accept then xferEnd right away`() = RelayTestRig().run {
        val (link, sender) = setup(listOf(ByteArray(0))).let { it.link to it.sender }
        sender.start()
        sender.onAccept(link, listOf(ResumeOffset(0, 0)))
        until { link.last<RelayMessage.XferEnd>() != null }
        assertEquals(0, link.frames.size)
    }

    @Test
    fun `a closed link stops the pump without failing (linkLost pauses it)`() = RelayTestRig().run {
        val (link, sender) = setup(listOf(data(600_000, 4))).let { it.link to it.sender }
        sender.start()
        link.open = false
        sender.onAccept(link, listOf(ResumeOffset(0, 0)))
        settle()
        assertEquals(SenderState.Sending, sender.state)
        sender.linkLost(link)
        assertEquals(SenderState.Paused, sender.state)
        assertEquals("Paused: waiting for the phone", sender.status())
    }

    @Test
    fun `reads files from disk and hashes them`() = RelayTestRig().run {
        val dir = tempDir()
        val file = dir.resolve("a.bin")
        val content = data(700_000, 9)
        java.nio.file.Files.write(file, content)
        val link = RecordingPhoneRelayLink()
        val sender = RelaySender(id, peer, XferPurpose.Files, listOf(fileSource(NioRelayFs, file, "a.bin", content.size.toLong())), env(), link)
        sender.start()
        sender.onAccept(link, listOf(ResumeOffset(0, 0)))
        until { link.last<RelayMessage.XferEnd>() != null }
        assertEquals(listOf(sha(content)), link.last<RelayMessage.XferEnd>()?.sha256)
        assertEquals(content.size.toLong(), link.sentBytes())
    }
}
