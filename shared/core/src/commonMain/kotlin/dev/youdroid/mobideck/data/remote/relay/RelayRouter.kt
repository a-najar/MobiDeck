package dev.youdroid.mobideck.data.remote.relay

import dev.youdroid.mobideck.domain.remote.ClipboardRequest
import dev.youdroid.mobideck.domain.remote.ClipboardStatus
import dev.youdroid.mobideck.domain.remote.RelayFrame
import dev.youdroid.mobideck.domain.remote.RelayReasons
import dev.youdroid.mobideck.domain.remote.RelayTransfer
import dev.youdroid.mobideck.domain.remote.TransferLabel
import dev.youdroid.mobideck.domain.remote.TransferPhase
import dev.youdroid.mobideck.domain.remote.TransferPurpose
import dev.youdroid.mobideck.protocol.relay.RelayWire
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Where the router's output goes: one relay-capable computer, named by its server id. */
internal interface RelayOutbound {
    fun sendText(serverId: String, json: String): Boolean
    fun sendFrame(serverId: String, frame: RelayFrame): Boolean
    fun queuedBytes(serverId: String): Long
}

/** A connected computer that advertises `relay`. */
internal data class RelayPeer(val serverId: String, val name: String)

/**
 * The phone's half of protocol v1.6: routes clipboard and file transfers between connected
 * computers. Pure and synchronous: every input is a method call, every output goes to [out], and
 * time comes from [nowMs], so it runs on the JVM with fakes. Call it from one thread.
 *
 * It never stores relayed data. A chunk is forwarded as the same [RelayFrame] it arrived as, and
 * only its 32-byte header is read.
 */
internal class RelayRouter(
    private val out: RelayOutbound,
    private val nowMs: () -> Long,
    private val newRequestId: () -> String = { Uuid.random().toString() },
    private val resumeWindowMs: Long = RESUME_WINDOW_MS,
    private val maxReceiverQueueBytes: Long = MAX_RECEIVER_QUEUE_BYTES,
) {
    private var peers: Map<String, RelayPeer> = emptyMap()
    private val sentPeers = HashMap<String, List<Pair<String, String>>>()
    private val running = LinkedHashMap<String, Transfer>()
    private val finished = ArrayDeque<RelayTransfer>()
    private val clips = ArrayDeque<Clip>()

    var transfers: List<RelayTransfer> = emptyList()
        private set
    var clipboardRequests: List<ClipboardRequest> = emptyList()
        private set

    /** Called after every change to [transfers] / [clipboardRequests]. */
    var onChange: () -> Unit = {}

    /** The set of connected relay computers changed (connect, drop, `features`, rename). */
    fun updatePeers(current: List<RelayPeer>) {
        peers = current.associateBy { it.serverId }
        sendPeerLists(current)
        val now = nowMs()
        for (transfer in running.values) {
            val bothHere = transfer.senderId in peers && transfer.receiverId in peers
            when {
                !bothHere && transfer.phase != TransferPhase.Paused -> {
                    transfer.phase = TransferPhase.Paused
                    transfer.pausedAtMs = now
                }
                bothHere && transfer.phase == TransferPhase.Paused -> resume(transfer)
            }
        }
        clips.filter { it.status == ClipboardStatus.Sending && it.transferId == null && (it.fromId !in peers || it.toId !in peers) }
            .forEach { it.status = ClipboardStatus.Failed(RelayReasons.PEER_GONE, null) }
        publish()
    }

    fun onText(fromServerId: String, text: String) {
        val from = peers[fromServerId] ?: return // only routed between connected relay computers
        val message = RelayWire.parse(text) ?: return
        when (message.string("type")) {
            RelayWire.OFFER -> onOffer(from, message)
            RelayWire.ACCEPT, RelayWire.PROGRESS, RelayWire.DONE -> onFromReceiver(from, message, text)
            RelayWire.END -> onFromSender(from, message, text)
            RelayWire.CANCEL -> onCancel(from, message, text)
            else -> return
        }
        publish()
    }

    /** A data chunk: forwarded unchanged to the receiver of its transfer, or dropped. */
    fun onFrame(fromServerId: String, frame: RelayFrame) {
        if (fromServerId !in peers) return
        val header = frame.mdx1Header() ?: return
        val transfer = running[header.transferId] ?: return
        if (transfer.senderId != fromServerId || transfer.phase != TransferPhase.Sending) return
        if (transfer.receiverId !in peers) return
        // A well-behaved sender keeps ≤ 4 MiB in flight, so a queue this long means the receiver
        // stopped reading: buffering more would only grow the phone's memory.
        if (out.queuedBytes(transfer.receiverId) + frame.size > maxReceiverQueueBytes) {
            cancelBothSides(transfer, RelayReasons.ERROR)
            publish()
            return
        }
        out.sendFrame(transfer.receiverId, frame)
    }

    /** The user pressed cancel on the phone. */
    fun cancelTransfer(transferId: String) {
        val transfer = running[transferId] ?: return
        cancelBothSides(transfer, RelayReasons.CANCELLED)
        publish()
    }

    /** "Copy from A → paste on B": asks A for its clipboard, addressed to B. */
    fun requestClipboard(fromServerId: String, toServerId: String) {
        val from = peers[fromServerId]
        val to = peers[toServerId]
        val requestId = newRequestId()
        val clip = Clip(requestId, fromServerId, toServerId, from?.name.orEmpty(), to?.name.orEmpty())
        clips.addFirst(clip)
        while (clips.size > MAX_CLIPS) clips.removeLast()
        if (from == null || to == null || from == to || !out.sendText(from.serverId, RelayWire.clipRequest(requestId, to.serverId))) {
            clip.status = ClipboardStatus.Failed(RelayReasons.PEER_GONE, null)
        }
        publish()
    }

    /** The earliest moment a paused transfer runs out of time, or null when none is paused. */
    fun nextDeadlineMs(): Long? = running.values.mapNotNull { it.pausedAtMs?.plus(resumeWindowMs) }.minOrNull()

    /** Cancels paused transfers whose resume window has passed, telling whoever is still connected. */
    fun expire() {
        val now = nowMs()
        val expired = running.values.filter { t -> t.pausedAtMs?.let { now - it >= resumeWindowMs } == true }
        for (transfer in expired) {
            val cancel = RelayWire.cancel(transfer.id, RelayReasons.PEER_GONE)
            listOf(transfer.senderId, transfer.receiverId).filter { it in peers }.forEach { out.sendText(it, cancel) }
            finish(transfer, TransferPhase.Failed, RelayReasons.PEER_GONE, byName = null)
        }
        if (expired.isNotEmpty()) publish()
    }

    private fun sendPeerLists(current: List<RelayPeer>) {
        for (peer in current) {
            val others = current.filter { it.serverId != peer.serverId }.map { it.serverId to it.name }
            if (sentPeers[peer.serverId] == others) continue
            if (out.sendText(peer.serverId, RelayWire.peers(others))) sentPeers[peer.serverId] = others
        }
        sentPeers.keys.retainAll(peers.keys) // a computer that comes back gets its list again
    }

    private fun onOffer(from: RelayPeer, offer: JsonObject) {
        val id = offer.string("id")?.takeIf(RelayWire::isTransferId) ?: return
        val existing = running[id]
        if (existing != null && existing.senderId != from.serverId) {
            out.sendText(from.serverId, RelayWire.cancel(id, RelayReasons.ERROR)) // someone else's id
            return
        }
        val target = offer.string("to")?.let(peers::get)?.takeIf { it != from }
        val requestId = offer.string("requestId")
        if (target == null) {
            out.sendText(from.serverId, RelayWire.cancel(id, RelayReasons.PEER_GONE))
            existing?.let { finish(it, TransferPhase.Failed, RelayReasons.PEER_GONE, byName = null) }
            clipFor(requestId, from)?.status = ClipboardStatus.Failed(RelayReasons.PEER_GONE, null)
            return
        }
        val forwarded = RelayWire.forwardedOffer(offer, from.serverId, from.name)
        val transfer = Transfer(id, from.serverId, target.serverId, offer.describe(), from.name, target.name, requestId, forwarded)
        running[id] = transfer
        out.sendText(target.serverId, forwarded)
        clipFor(requestId, from)?.let { clip ->
            clip.transferId = id
            clip.status = ClipboardStatus.Sending
        }
    }

    private fun onFromReceiver(from: RelayPeer, message: JsonObject, text: String) {
        val transfer = message.string("id")?.let(running::get) ?: return
        if (transfer.receiverId != from.serverId) return
        if (transfer.senderId in peers) out.sendText(transfer.senderId, text)
        when (message.string("type")) {
            RelayWire.ACCEPT -> if (transfer.phase == TransferPhase.Offered) transfer.phase = TransferPhase.Sending
            RelayWire.PROGRESS -> {
                message.long("received")?.let { transfer.receivedBytes = it.coerceIn(0, transfer.description.totalBytes) }
                if (transfer.phase == TransferPhase.Offered) transfer.phase = TransferPhase.Sending
            }
            RelayWire.DONE -> {
                val ok = (message["ok"] as? JsonPrimitive)?.booleanOrNull == true
                if (ok) {
                    transfer.receivedBytes = transfer.description.totalBytes
                    finish(transfer, TransferPhase.Done, reason = null, byName = null)
                } else {
                    finish(transfer, TransferPhase.Failed, message.string("reason") ?: RelayReasons.ERROR, from.name)
                }
            }
        }
    }

    private fun onFromSender(from: RelayPeer, message: JsonObject, text: String) {
        val transfer = message.string("id")?.let(running::get) ?: return
        if (transfer.senderId != from.serverId || transfer.receiverId !in peers) return
        out.sendText(transfer.receiverId, text)
        transfer.phase = TransferPhase.Verifying
    }

    private fun onCancel(from: RelayPeer, message: JsonObject, text: String) {
        val id = message.string("id")
        val reason = message.string("reason") ?: RelayReasons.ERROR
        val transfer = id?.let(running::get)
        if (transfer != null && (from.serverId == transfer.senderId || from.serverId == transfer.receiverId)) {
            val other = if (from.serverId == transfer.senderId) transfer.receiverId else transfer.senderId
            if (other in peers) out.sendText(other, text)
            finish(transfer, if (reason == RelayReasons.CANCELLED) TransferPhase.Cancelled else TransferPhase.Failed, reason, from.name)
            return
        }
        // A clipRequest the computer refused before any offer (empty clipboard, turned off, …).
        val clip = clipFor(message.string("requestId") ?: id, from)
        if (clip != null && clip.transferId == null) clip.status = ClipboardStatus.Failed(reason, from.name)
    }

    private fun resume(transfer: Transfer) {
        transfer.phase = TransferPhase.Offered
        transfer.pausedAtMs = null
        out.sendText(transfer.receiverId, transfer.offerForReceiver) // same id: the receiver answers with its offsets
    }

    private fun cancelBothSides(transfer: Transfer, reason: String) {
        val cancel = RelayWire.cancel(transfer.id, reason)
        listOf(transfer.senderId, transfer.receiverId).filter { it in peers }.forEach { out.sendText(it, cancel) }
        finish(transfer, if (reason == RelayReasons.CANCELLED) TransferPhase.Cancelled else TransferPhase.Failed, reason, byName = null)
    }

    private fun finish(transfer: Transfer, phase: TransferPhase, reason: String?, byName: String?) {
        running.remove(transfer.id)
        transfer.phase = phase
        finished.addFirst(transfer.snapshot(reason))
        while (finished.size > MAX_FINISHED) finished.removeLast()
        clips.firstOrNull { it.transferId == transfer.id }?.status =
            if (phase == TransferPhase.Done) ClipboardStatus.Pasted else ClipboardStatus.Failed(reason ?: RelayReasons.ERROR, byName)
    }

    /** The user's clip request this message answers, only if it came from the computer we asked. */
    private fun clipFor(requestId: String?, from: RelayPeer): Clip? =
        requestId?.let { id -> clips.firstOrNull { it.requestId == id && it.fromId == from.serverId } }

    private fun publish() {
        transfers = running.values.reversed().map { it.snapshot(reason = null) } + finished
        clipboardRequests = clips.map { ClipboardRequest(it.requestId, it.fromId, it.toId, it.fromName, it.toName, it.status) }
        onChange()
    }

    private class Transfer(
        val id: String,
        val senderId: String,
        val receiverId: String,
        val description: OfferDescription,
        val fromName: String,
        val toName: String,
        val requestId: String?,
        /** The offer exactly as the receiver got it, re-sent on resume. */
        val offerForReceiver: String,
    ) {
        var phase = TransferPhase.Offered
        var receivedBytes = 0L
        var pausedAtMs: Long? = null

        fun snapshot(reason: String?) = RelayTransfer(
            id = id,
            purpose = description.purpose,
            label = description.label,
            fromName = fromName,
            toName = toName,
            totalBytes = description.totalBytes,
            receivedBytes = receivedBytes,
            phase = phase,
            reason = reason,
        )
    }

    private class Clip(val requestId: String, val fromId: String, val toId: String, val fromName: String, val toName: String) {
        var status: ClipboardStatus = ClipboardStatus.Sending
        var transferId: String? = null
    }

    companion object {
        /** protocol/v1.6-plan.md "Resume": a dropped side has 10 minutes to come back. */
        const val RESUME_WINDOW_MS = 10 * 60 * 1000L

        /** Twice the sender's 4 MiB window: past this the receiver isn't reading. */
        const val MAX_RECEIVER_QUEUE_BYTES = 8L * 1024 * 1024

        private const val MAX_FINISHED = 10
        private const val MAX_CLIPS = 20
    }
}

/** What the UI shows about an offer. The receiver validates the real limits; this only labels. */
internal data class OfferDescription(val purpose: TransferPurpose, val label: TransferLabel, val totalBytes: Long)

private fun JsonObject.describe(): OfferDescription {
    val files = (this["files"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val purpose = if (string("purpose") == "clipboard") TransferPurpose.Clipboard else TransferPurpose.Files
    val label = when {
        purpose == TransferPurpose.Clipboard -> TransferLabel.Clipboard
        files.size == 1 -> TransferLabel.File(files.single().string("path").orEmpty().substringAfterLast('/'))
        else -> TransferLabel.Files(files.size)
    }
    val total = long("total") ?: files.sumOf { it.long("size") ?: 0L }
    return OfferDescription(purpose, label, total.coerceAtLeast(0))
}
