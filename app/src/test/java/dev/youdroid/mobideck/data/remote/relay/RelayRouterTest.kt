package dev.youdroid.mobideck.data.remote.relay

import dev.youdroid.mobideck.domain.remote.ClipboardStatus
import dev.youdroid.mobideck.domain.remote.RelayFrame
import dev.youdroid.mobideck.domain.remote.RelayReasons
import dev.youdroid.mobideck.domain.remote.TransferLabel
import dev.youdroid.mobideck.domain.remote.TransferPhase
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayRouterTest {

    private val mac = RelayPeer("srv-mac", "Studio Mac")
    private val pc = RelayPeer("srv-pc", "Gaming PC")
    private val laptop = RelayPeer("srv-laptop", "Laptop")
    private val id = "0f8fad5b-d9cb-469f-a165-70867728950e"

    private val out = RecordingOutbound()
    private var now = 1_000L
    private val router = RelayRouter(out, nowMs = { now }, newRequestId = { "req-1" })

    private fun texts(to: RelayPeer) = out.texts.filter { it.first == to.serverId }.map { Json.parseToJsonElement(it.second).jsonObject }
    private fun JsonObject.type() = this["type"]?.jsonPrimitive?.content

    private fun offer(
        to: String = pc.serverId,
        files: String = """[{"path":"docs/report.pdf","size":1000}]""",
        total: Int = 1000,
        extra: String = "",
        purpose: String = "files",
    ) = """{"type":"xferOffer","id":"$id","to":"$to","purpose":"$purpose","files":$files,"total":$total$extra}"""

    private fun startTransfer() {
        router.updatePeers(listOf(mac, pc))
        router.onText(mac.serverId, offer())
        router.onText(pc.serverId, """{"type":"xferAccept","id":"$id","resume":[{"index":0,"offset":0}]}""")
        out.clear()
    }

    @Test
    fun `peers go to every relay computer, listing the others, and again whenever the set changes`() {
        router.updatePeers(listOf(mac, pc))
        assertEquals(listOf("""[{"id":"srv-pc","name":"Gaming PC"}]"""), texts(mac).map { it["peers"].toString() })
        assertEquals(listOf("""[{"id":"srv-mac","name":"Studio Mac"}]"""), texts(pc).map { it["peers"].toString() })

        out.clear()
        router.updatePeers(listOf(mac, pc)) // unchanged: nothing re-sent
        assertTrue(out.texts.isEmpty())

        router.updatePeers(listOf(mac, pc, laptop))
        assertEquals(2, texts(mac).single()["peers"]!!.jsonArray.size)
        assertEquals(1, texts(laptop).size)

        out.clear()
        router.updatePeers(listOf(mac))
        assertEquals("[]", texts(mac).single()["peers"].toString()) // empty list = no peers
        assertTrue(texts(pc).isEmpty())

        out.clear()
        router.updatePeers(listOf(mac, pc)) // pc came back: it gets its list again
        assertEquals(1, texts(pc).size)
    }

    @Test
    fun `an offer is forwarded with from instead of to`() {
        router.updatePeers(listOf(mac, pc))
        out.clear()
        router.onText(mac.serverId, offer(extra = ""","note":"kept""""))

        val forwarded = texts(pc).single()
        assertEquals("xferOffer", forwarded.type())
        assertNull(forwarded["to"])
        assertEquals("""{"id":"srv-mac","name":"Studio Mac"}""", forwarded["from"].toString())
        assertEquals("\"kept\"", forwarded["note"].toString()) // everything else unchanged
        assertTrue(texts(mac).isEmpty())

        val transfer = router.transfers.single()
        assertEquals(TransferLabel.File("report.pdf"), transfer.label)
        assertEquals("Studio Mac", transfer.fromName)
        assertEquals("Gaming PC", transfer.toName)
        assertEquals(TransferPhase.Offered, transfer.phase)
    }

    @Test
    fun `an offer to a computer that isn't connected is answered with PEER_GONE`() {
        router.updatePeers(listOf(mac, pc))
        out.clear()
        router.onText(mac.serverId, offer(to = "srv-elsewhere"))
        router.onText(mac.serverId, offer(to = mac.serverId)) // to itself

        assertEquals(listOf("xferCancel", "xferCancel"), texts(mac).map { it.type() })
        assertEquals(RelayReasons.PEER_GONE, texts(mac).first()["reason"]!!.jsonPrimitive.content)
        assertTrue(texts(pc).isEmpty())
        assertTrue(router.transfers.none { it.isRunning })
    }

    @Test
    fun `nothing is routed from or to a computer without relay`() {
        router.updatePeers(listOf(mac)) // pc is connected but doesn't advertise relay
        out.clear()
        router.onText(pc.serverId, offer(to = mac.serverId))
        assertTrue(out.texts.isEmpty())
    }

    @Test
    fun `accept, progress and done go back to the sender, end goes to the receiver`() {
        router.updatePeers(listOf(mac, pc))
        router.onText(mac.serverId, offer())
        out.clear()

        val accept = """{"type":"xferAccept","id":"$id","resume":[{"index":0,"offset":0}]}"""
        val progress = """{"type":"xferProgress","id":"$id","received":400}"""
        val end = """{"type":"xferEnd","id":"$id","sha256":["ab"]}"""
        val done = """{"type":"xferDone","id":"$id","ok":true,"saved":"report.pdf"}"""
        router.onText(pc.serverId, accept)
        router.onText(pc.serverId, progress)
        assertEquals(0.4f, router.transfers.single().progress)
        router.onText(mac.serverId, end)
        assertEquals(TransferPhase.Verifying, router.transfers.single().phase)
        router.onText(pc.serverId, done)

        assertEquals(listOf(accept, progress, done), out.texts.filter { it.first == mac.serverId }.map { it.second })
        assertEquals(listOf(end), out.texts.filter { it.first == pc.serverId }.map { it.second })
        assertEquals(TransferPhase.Done, router.transfers.single().phase)
    }

    @Test
    fun `messages from the wrong side of a transfer are dropped`() {
        router.updatePeers(listOf(mac, pc, laptop))
        router.onText(mac.serverId, offer())
        out.clear()
        router.onText(mac.serverId, """{"type":"xferAccept","id":"$id","resume":[]}""") // the sender can't accept
        router.onText(laptop.serverId, """{"type":"xferProgress","id":"$id","received":5}""") // not part of it
        router.onText(pc.serverId, """{"type":"xferEnd","id":"$id","sha256":[]}""") // the receiver can't end
        assertTrue(out.texts.isEmpty())
    }

    @Test
    fun `the binary header gives transfer id, file index and offset`() {
        val frame = chunk(UUID.fromString(id), index = 3, offset = 5_000_000_000L, payload = 10)
        val header = RelayWire.header(frame)!!
        assertEquals(ChunkHeader(id, 3, 5_000_000_000L, 10), header)

        assertNull(RelayWire.header(chunk(UUID.fromString(id), 0, 0, payload = 0))) // no payload
        assertNull(RelayWire.header(chunk(UUID.fromString(id), 0, 0, payload = RelayWire.MAX_PAYLOAD_BYTES + 1)))
        assertNull(RelayWire.header(BytesFrame(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(40)))) // a JPEG
    }

    @Test
    fun `chunks go to the receiver as the very same frame, in order`() {
        startTransfer()
        val frames = (0 until 3).map { chunk(UUID.fromString(id), 0, it * 10L, payload = 10) }
        frames.forEach { router.onFrame(mac.serverId, it) }

        assertEquals(3, out.frames.size)
        out.frames.forEachIndexed { i, (to, frame) ->
            assertEquals(pc.serverId, to)
            assertSame(frames[i], frame) // forwarded without a copy
        }
    }

    @Test
    fun `chunks are dropped before accept, from the receiver, and for unknown transfers`() {
        router.updatePeers(listOf(mac, pc))
        router.onText(mac.serverId, offer())
        router.onFrame(mac.serverId, chunk(UUID.fromString(id), 0, 0, 10)) // not accepted yet
        router.onText(pc.serverId, """{"type":"xferAccept","id":"$id","resume":[]}""")
        router.onFrame(pc.serverId, chunk(UUID.fromString(id), 0, 0, 10)) // wrong direction
        router.onFrame(mac.serverId, chunk(UUID.randomUUID(), 0, 0, 10)) // unknown id
        router.onFrame(mac.serverId, BytesFrame("not a chunk at all, just bytes".toByteArray()))
        assertTrue(out.frames.isEmpty())
    }

    @Test
    fun `a receiver queue past 8 MiB cancels the transfer on both sides`() {
        startTransfer()
        out.queued[pc.serverId] = RelayRouter.MAX_RECEIVER_QUEUE_BYTES - 10
        router.onFrame(mac.serverId, chunk(UUID.fromString(id), 0, 0, payload = 100))

        assertTrue(out.frames.isEmpty())
        listOf(mac, pc).forEach { peer ->
            val cancel = texts(peer).single()
            assertEquals("xferCancel", cancel.type())
            assertEquals(RelayReasons.ERROR, cancel["reason"]!!.jsonPrimitive.content)
        }
        assertEquals(TransferPhase.Failed, router.transfers.single().phase)
        router.onFrame(mac.serverId, chunk(UUID.fromString(id), 0, 0, payload = 1))
        assertTrue(out.frames.isEmpty())
    }

    @Test
    fun `a dropped side pauses the transfer and the offer is re-sent to the receiver when both are back`() {
        startTransfer()
        router.updatePeers(listOf(mac)) // pc dropped
        assertEquals(TransferPhase.Paused, router.transfers.single().phase)
        router.onFrame(mac.serverId, chunk(UUID.fromString(id), 0, 0, 10))
        assertTrue(out.frames.isEmpty())

        now += RelayRouter.RESUME_WINDOW_MS - 1
        router.expire()
        out.clear()
        router.updatePeers(listOf(mac, pc)) // back in time

        val resent = texts(pc).filter { it.type() == "xferOffer" }.single()
        assertEquals(id, resent["id"]!!.jsonPrimitive.content)
        assertEquals("""{"id":"srv-mac","name":"Studio Mac"}""", resent["from"].toString())
        assertEquals(TransferPhase.Offered, router.transfers.single().phase)
        assertNull(router.nextDeadlineMs())
    }

    @Test
    fun `after 10 minutes away the side that is still there gets PEER_GONE`() {
        startTransfer()
        router.updatePeers(listOf(pc)) // the sender dropped
        assertEquals(now + RelayRouter.RESUME_WINDOW_MS, router.nextDeadlineMs())

        now += RelayRouter.RESUME_WINDOW_MS
        out.clear()
        router.expire()

        val cancel = texts(pc).single()
        assertEquals("xferCancel", cancel.type())
        assertEquals(RelayReasons.PEER_GONE, cancel["reason"]!!.jsonPrimitive.content)
        assertTrue(texts(mac).isEmpty())
        assertEquals(TransferPhase.Failed, router.transfers.single().phase)
        assertNull(router.nextDeadlineMs())
    }

    @Test
    fun `the phone cancels with CANCELLED to both sides`() {
        startTransfer()
        router.cancelTransfer(id)
        listOf(mac, pc).forEach { peer ->
            assertEquals(RelayReasons.CANCELLED, texts(peer).single()["reason"]!!.jsonPrimitive.content)
        }
        assertEquals(TransferPhase.Cancelled, router.transfers.single().phase)
        assertFalse(router.transfers.single().isRunning)
    }

    @Test
    fun `a cancel from one side is forwarded to the other`() {
        startTransfer()
        val cancel = """{"type":"xferCancel","id":"$id","reason":"NO_SPACE"}"""
        router.onText(pc.serverId, cancel)
        assertEquals(listOf(mac.serverId to cancel), out.texts)
        assertEquals(RelayReasons.NO_SPACE, router.transfers.single().reason)
    }

    @Test
    fun `copy from A to B asks A, and the result shows when B pastes`() {
        router.updatePeers(listOf(mac, pc))
        out.clear()
        router.requestClipboard(mac.serverId, pc.serverId)

        val request = texts(mac).single()
        assertEquals("""{"type":"clipRequest","requestId":"req-1","to":"srv-pc"}""", request.toString())
        assertEquals(ClipboardStatus.Sending, router.clipboardRequests.single().status)

        router.onText(mac.serverId, offer(files = """[{"path":"clipboard.txt","size":5}]""", total = 5, purpose = "clipboard", extra = ""","clip":{"kind":"text"},"requestId":"req-1""""))
        assertEquals(TransferLabel.Clipboard, router.transfers.single().label)
        router.onText(pc.serverId, """{"type":"xferDone","id":"$id","ok":true,"saved":"clipboard"}""")
        assertEquals(ClipboardStatus.Pasted, router.clipboardRequests.single().status)
    }

    @Test
    fun `a refused clipboard request shows the reason and who refused`() {
        router.updatePeers(listOf(mac, pc))
        router.requestClipboard(mac.serverId, pc.serverId)
        router.onText(mac.serverId, """{"type":"xferCancel","id":"req-1","reason":"EMPTY_CLIPBOARD"}""")
        assertEquals(ClipboardStatus.Failed(RelayReasons.EMPTY_CLIPBOARD, "Studio Mac"), router.clipboardRequests.single().status)
    }

    @Test
    fun `a clipboard request to a computer that leaves fails with PEER_GONE`() {
        router.updatePeers(listOf(mac, pc))
        router.requestClipboard(mac.serverId, pc.serverId)
        router.updatePeers(listOf(mac))
        assertEquals(ClipboardStatus.Failed(RelayReasons.PEER_GONE, null), router.clipboardRequests.single().status)
    }

    /** An MDX1 frame: magic, 16 id bytes, u32 index, u64 offset, payload. */
    private fun chunk(transfer: UUID, index: Int, offset: Long, payload: Int): RelayFrame {
        val buffer = ByteBuffer.allocate(RelayWire.HEADER_BYTES + payload)
        buffer.put("MDX1".toByteArray())
        buffer.putLong(transfer.mostSignificantBits).putLong(transfer.leastSignificantBits)
        buffer.putInt(index).putLong(offset)
        repeat(payload) { buffer.put((it % 251).toByte()) }
        return SocketRelayFrame(buffer.array().toByteString())
    }
}

internal class BytesFrame(private val bytes: ByteArray) : RelayFrame {
    override val size: Int get() = bytes.size
    override fun get(index: Int): Byte = bytes[index]
}

internal class RecordingOutbound : RelayOutbound {
    val texts = mutableListOf<Pair<String, String>>()
    val frames = mutableListOf<Pair<String, RelayFrame>>()
    val queued = HashMap<String, Long>()

    fun clear() {
        texts.clear()
        frames.clear()
    }

    override fun sendText(serverId: String, json: String): Boolean {
        texts += serverId to json
        return true
    }

    override fun sendFrame(serverId: String, frame: RelayFrame): Boolean {
        frames += serverId to frame
        return true
    }

    override fun queuedBytes(serverId: String): Long = queued[serverId] ?: 0L
}
