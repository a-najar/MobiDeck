package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.protocol.relay.ClipKind
import dev.youdroid.mobideck.protocol.relay.Mdx1
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.ResumeOffset
import dev.youdroid.mobideck.protocol.relay.WirePeer
import dev.youdroid.mobideck.protocol.relay.XferFile
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

// v1.6 sending side of one transfer: offer → (accept) → stream chunks from the resume offsets within
// the 4 MiB window → xferEnd with SHA-256 → done / cancel. Survives a dropped phone connection for
// the resume window: the phone re-offers to the receiver, whose xferAccept (with the offsets it
// holds) arrives here again, possibly on a new connection. Port of desktop-companion/src/relay/sender.ts.
// State machine only: confined to the environment's serial dispatcher (see RelayEngine.kt).

/** One file to send: where its bytes come from. */
interface SendSource {
    /** Wire path (relative, checked). */
    val path: String
    val size: Long

    /** Absolute local path, for "Show in Finder" (null for clipboard data). */
    val localPath: Path?

    /** Reads up to [length] bytes at [position]; blocking (called on IO). */
    fun open(): SourceReader

    /** SHA-256 hex of the whole source; blocking (called on IO). */
    fun sha256(): String
}

interface SourceReader : AutoCloseable {
    fun read(length: Int, position: Long): ByteArray

    override fun close()
}

/** A local file (sender.ts `fileSource`); its hash is computed once. */
fun fileSource(fs: RelayFs, localPath: Path, wirePath: String, size: Long): SendSource = object : SendSource {
    @Volatile private var hash: String? = null
    override val path = wirePath
    override val size = size
    override val localPath: Path = localPath

    override fun open(): SourceReader {
        val handle = fs.openRead(localPath)
        return object : SourceReader {
            override fun read(length: Int, position: Long) = handle.read(length, position)

            override fun close() = handle.close()
        }
    }

    override fun sha256(): String = hash ?: fs.sha256(localPath).also { hash = it }
}

/** Bytes in memory (clipboard data) (sender.ts `bufferSource`). */
fun bufferSource(wirePath: String, data: ByteArray): SendSource = object : SendSource {
    private val digest = sha256Hex(data)
    override val path = wirePath
    override val size = data.size.toLong()
    override val localPath: Path? = null

    override fun open(): SourceReader = object : SourceReader {
        override fun read(length: Int, position: Long): ByteArray {
            val from = position.coerceAtMost(data.size.toLong()).toInt()
            return data.copyOfRange(from, (from + length).coerceAtMost(data.size))
        }

        override fun close() = Unit
    }

    override fun sha256(): String = digest
}

enum class SenderState { Offered, Sending, Finishing, Paused, Done, Failed, Cancelled }

private val SenderState.isTerminal get() = this == SenderState.Done || this == SenderState.Failed || this == SenderState.Cancelled

class RelaySender(
    val id: String,
    val to: WirePeer,
    val purpose: XferPurpose,
    val sources: List<SendSource>,
    private val env: RelayEnvironment,
    link: SendLink,
    private val clip: ClipKind? = null,
    private val requestId: String? = null,
) {
    val total: Long = sources.sumOf { it.size }
    private val windowBytes = env.tuning.windowBytes.toLong()
    private val chunkBytes = env.tuning.chunkBytes.coerceAtMost(RelayWire.MAX_PAYLOAD_BYTES)

    private var link: SendLink? = link
    var state: SenderState = SenderState.Offered
        private set
    var reason: String? = null
        private set
    var saved: String? = null
        private set

    /** Next byte to send, per file. */
    private var positions = LongArray(sources.size)

    /** Bytes the receiver confirmed (its latest xferProgress). */
    var received: Long = 0
        private set

    /** Bumped on every (re-)accept, so a pump from an older accept stops. */
    private var epoch = 0
    private var pumping = false

    /** Something (progress, a re-accept) happened while a pump was running: run it again. */
    private var again = false
    private var reader: Pair<Int, SourceReader>? = null
    private var timer: RelayTimer? = null

    fun boundTo(link: SendLink): Boolean = this.link === link

    private fun sentTotal(): Long = positions.sum()

    private fun armTimer(onExpire: () -> Unit) {
        timer?.cancel()
        timer = env.timers.schedule(env.tuning.resumeWindowMs, onExpire)
    }

    private fun clearTimer() {
        timer?.cancel()
        timer = null
    }

    private fun closeReader() {
        val r = reader
        reader = null
        r?.let { (_, open) -> env.post { withContext(env.io) { runCatching { open.close() } } } }
    }

    private fun finish(next: SenderState, why: String? = null) {
        if (state.isTerminal) return
        state = next
        if (why != null) reason = why
        clearTimer()
        closeReader()
        epoch++
        env.onChange()
    }

    private fun fail(why: String, tell: Boolean) {
        if (tell) link?.send(RelayMessage.XferCancel(id, why))
        finish(if (why == RelayWire.CANCELLED) SenderState.Cancelled else SenderState.Failed, why)
    }

    private suspend fun readerFor(index: Int): SourceReader {
        reader?.let { (at, open) -> if (at == index) return open }
        closeReader()
        val opened = withContext(env.io) { sources[index].open() }
        reader = index to opened
        return opened
    }

    private fun pump() {
        if (pumping) {
            again = true
            return
        }
        pumping = true
        again = false
        env.post {
            try {
                runPump()
            } finally {
                pumping = false
                if (again && state == SenderState.Sending) pump()
            }
        }
    }

    private suspend fun runPump() {
        val myEpoch = epoch
        try {
            while (state == SenderState.Sending && epoch == myEpoch) {
                val index = positions.indices.firstOrNull { positions[it] < sources[it].size }
                if (index == null) {
                    sendEnd(myEpoch)
                    return
                }
                val source = sources[index]
                val position = positions[index]
                val length = minOf(chunkBytes.toLong(), source.size - position).toInt()
                if (sentTotal() - received + length > windowBytes) return // wait for xferProgress
                val open = readerFor(index)
                val data = withContext(env.io) { open.read(length, position) }
                if (state != SenderState.Sending || epoch != myEpoch) return
                if (data.size != length) {
                    env.logger.warn("Transfer $id: a file changed or shrank while it was being sent.")
                    return fail(RelayWire.ERROR, tell = true)
                }
                val current = link
                if (current == null || !current.sendFrame(Mdx1.encode(id, index.toLong(), position, data))) {
                    // The connection is gone; linkLost() pauses us.
                    return
                }
                positions[index] = position + length
                if (positions[index] == source.size) closeReader()
                env.onChange()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (state == SenderState.Sending && epoch == myEpoch) {
                env.logger.warn("Transfer $id: cannot read a file (${e.message}).")
                fail(RelayWire.ERROR, tell = true)
            }
        }
    }

    private suspend fun sendEnd(myEpoch: Int) {
        val hashes = withContext(env.io) { sources.map { it.sha256() } }
        if (state != SenderState.Sending || epoch != myEpoch) return
        state = SenderState.Finishing
        link?.send(RelayMessage.XferEnd(id, hashes))
        env.onChange()
    }

    fun start() {
        val offer = RelayMessage.XferOfferOut(
            id = id,
            to = to.id,
            purpose = purpose,
            files = sources.map { XferFile(it.path, it.size) },
            total = total,
            clip = clip,
            requestId = requestId,
        )
        link?.send(offer)
        // Nobody accepted within the resume window: give up.
        armTimer { fail(RelayWire.TIMEOUT, tell = true) }
        env.onChange()
    }

    fun onAccept(from: SendLink, resume: List<ResumeOffset>) {
        if (state.isTerminal) return
        val next = LongArray(sources.size)
        for (entry in resume) {
            val source = sources.getOrNull(entry.index)
            if (source == null || entry.offset > source.size) return fail(RelayWire.ERROR, tell = true)
            next[entry.index] = entry.offset
        }
        link = from
        clearTimer()
        closeReader()
        positions = next
        received = next.sum()
        epoch++
        state = SenderState.Sending
        env.onChange()
        pump()
    }

    fun onProgress(from: SendLink, value: Long) {
        if (state != SenderState.Sending && state != SenderState.Finishing) return
        link = from
        received = minOf(value, total)
        env.onChange()
        if (state == SenderState.Sending) pump()
    }

    fun onDone(done: RelayMessage.XferDone) {
        when (done) {
            is RelayMessage.XferDone.Saved -> {
                saved = done.saved
                received = total
                finish(SenderState.Done)
            }
            is RelayMessage.XferDone.Failed -> finish(SenderState.Failed, done.reason)
        }
    }

    fun onCancel(why: String) {
        finish(if (why == RelayWire.CANCELLED) SenderState.Cancelled else SenderState.Failed, why)
    }

    /** The connection this transfer ran on went away: pause and wait for a resume. */
    fun linkLost(lost: SendLink) {
        if (link !== lost) return
        link = null
        if (state.isTerminal) return
        state = SenderState.Paused
        epoch++
        closeReader()
        // The offer is kept for the resume window; after that nobody will resume it.
        armTimer { finish(SenderState.Failed, RelayWire.PEER_GONE) }
        env.onChange()
    }

    /** The user cancelled here. */
    fun cancel() = fail(RelayWire.CANCELLED, tell = true)

    /** Stops timers and reading (endpoint shutdown). */
    fun dispose() {
        clearTimer()
        closeReader()
        epoch++
    }

    val isFinished: Boolean get() = state.isTerminal

    /** Short status text (window, logs) (sender.ts `senderStatus`). */
    fun status(): String = when (state) {
        SenderState.Offered -> "Waiting for the other computer"
        SenderState.Sending -> "Sending"
        SenderState.Finishing -> "Checking"
        SenderState.Paused -> "Paused: waiting for the phone"
        SenderState.Done -> "Sent"
        SenderState.Cancelled -> "Cancelled"
        SenderState.Failed -> describeReason(reason ?: RelayWire.ERROR)
    }
}
