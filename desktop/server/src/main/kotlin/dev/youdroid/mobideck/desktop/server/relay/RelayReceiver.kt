package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.ClipContent
import dev.youdroid.mobideck.desktop.server.clipboard.Clipboard
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardWrite
import dev.youdroid.mobideck.protocol.relay.ClipKind
import dev.youdroid.mobideck.protocol.relay.Mdx1Header
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.ResumeOffset
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Path
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

// v1.6 receiving side of one transfer. Validates the offer, writes chunks into
// `<downloadDir>/.partial/<id>/<index>` (clipboard data stays in memory), reports progress at least
// every 1 MiB, verifies every SHA-256 on xferEnd, then moves the files into place (never
// overwriting) or writes the clipboard. A transfer offered again with the same id resumes from what
// is held — in memory, or on disk after a restart (the offer is kept next to the data).
// Port of desktop-companion/src/relay/receiver.ts; confined to the serial dispatcher (RelayEngine.kt).

const val PARTIAL_DIR = ".partial"
private const val MANIFEST = "offer.json"
private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

/** What this computer accepts right now (settings.json `relay`, the folder resolved). */
data class ReceiveSettings(val receiveFiles: Boolean, val receiveClipboard: Boolean, val downloadDir: Path)

/** One MDX1 chunk, decoded (codec.ts `Chunk`). */
class RelayChunk(val id: String, val index: Long, val offset: Long, val frame: ByteArray, val payloadFrom: Int, val payloadLength: Int) {
    companion object {
        fun of(header: Mdx1Header, frame: ByteArray) =
            RelayChunk(header.transferId, header.fileIndex, header.offset, frame, RelayWire.HEADER_BYTES, header.payloadBytes)

        /** A chunk over a whole payload (tests). */
        fun of(id: String, index: Long, offset: Long, payload: ByteArray) = RelayChunk(id, index, offset, payload, 0, payload.size)
    }
}

/**
 * Everything the receiver checks before it accepts (settings, limits, paths, disk space). [clipboard]
 * null = this computer cannot write its clipboard. [freeBytes] blocks (called on IO by the endpoint).
 */
fun checkIncomingOffer(
    offer: RelayMessage.XferOfferIn,
    settings: ReceiveSettings,
    fs: RelayFs,
    freeBytes: (Path) -> Long,
    clipboard: Clipboard?,
): OfferCheck {
    fun no(reason: String, message: String) = OfferCheck.Refused(reason, message)
    if (offer.purpose == XferPurpose.Clipboard) {
        if (!settings.receiveClipboard) return no(RelayWire.DISABLED, "receiving the clipboard is off")
        val file = offer.files.singleOrNull()
        val image = offer.clip == ClipKind.Image
        if (file == null || file.size != offer.total) return no(RelayWire.ERROR, "a clipboard offer has exactly one file")
        if (file.path != (if (image) RelayWire.CLIP_IMAGE_NAME else RelayWire.CLIP_TEXT_NAME)) return no(RelayWire.BAD_PATH, "unexpected clipboard file name")
        if (file.size > (if (image) RelayWire.MAX_CLIP_IMAGE_BYTES else RelayWire.MAX_CLIP_TEXT_BYTES)) return no(RelayWire.TOO_LARGE, "clipboard data too large")
        if (clipboard == null) return no(RelayWire.UNSUPPORTED, "this computer can't put ${if (image) "images" else "text"} on its clipboard")
        return OfferCheck.Ok
    }
    if (!settings.receiveFiles) return no(RelayWire.DISABLED, "receiving files is off")
    val files = checkOfferFiles(offer.files, offer.total)
    if (files != OfferCheck.Ok) return files
    try {
        fs.mkdirs(settings.downloadDir)
        val free = freeBytes(settings.downloadDir)
        if (free < offer.total + RelayWire.DISK_HEADROOM_BYTES) return no(RelayWire.NO_SPACE, "not enough free disk space")
    } catch (e: Exception) {
        return no(RelayWire.ERROR, "cannot use the download folder: ${e.message}")
    }
    return OfferCheck.Ok
}

enum class ReceiverState { Preparing, Receiving, Verifying, Paused, Done, Failed, Cancelled }

private val ReceiverState.isTerminal get() = this == ReceiverState.Done || this == ReceiverState.Failed || this == ReceiverState.Cancelled

fun partialDirOf(downloadDir: Path, id: String): Path = downloadDir.resolve(PARTIAL_DIR).resolve(id)

/** Same JSON as receiver.ts `manifestOf` (an Electron-written partial resumes here, and back). */
internal fun manifestOf(offer: RelayMessage.XferOfferIn): String = buildString {
    append("{\"from\":").append(jsonString(offer.from.id))
    append(",\"purpose\":").append(jsonString(offer.purpose.wire))
    append(",\"total\":").append(offer.total)
    append(",\"files\":[")
    offer.files.forEachIndexed { i, f ->
        if (i > 0) append(',')
        append('[').append(jsonString(f.path)).append(',').append(f.size).append(']')
    }
    append("]}")
}

private fun jsonString(text: String): String = kotlinx.serialization.json.JsonPrimitive(text).toString()

class RelayReceiver(
    val offer: RelayMessage.XferOfferIn,
    link: SendLink,
    private val env: RelayEnvironment,
    private val downloadDir: Path,
    private val platform: Platform,
    private val clipboard: Clipboard? = null,
    private val notify: RelayNotifier? = null,
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    val id: String get() = offer.id
    val from get() = offer.from
    val purpose get() = offer.purpose
    val files get() = offer.files
    val total get() = offer.total

    private val fs = env.fs
    private val partialDir = partialDirOf(downloadDir, id)
    private fun partialPath(index: Int): Path = partialDir.resolve(index.toString())

    private val isClipboard = purpose == XferPurpose.Clipboard

    /** Clipboard data never touches the disk; dropped (zeroed, then released) once the transfer ends. */
    private var memory: ByteArray? = if (isClipboard) ByteArray(total.toInt()) else null

    private var link: SendLink? = link
    var state: ReceiverState = ReceiverState.Preparing
        private set
    var reason: String? = null
        private set

    /** File or folder name it was saved as (files), or "clipboard". */
    var saved: String? = null
        private set

    /** Absolute path of what was saved (for "Show in Finder"); files only. */
    var savedPath: Path? = null
        private set

    private val held = LongArray(files.size)
    private var reported = 0L
    private var queuedBytes = 0L
    private var handle: Pair<Int, RelayFileHandle>? = null
    private var timer: RelayTimer? = null

    /** The reference's promise chain: queued work runs one item at a time, in order. */
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        env.post {
            for (work in queue) work()
        }
    }

    val received: Long get() = held.sum()
    val isFinished: Boolean get() = state.isTerminal

    fun boundTo(link: SendLink): Boolean = this.link === link

    /** Same id, same files: an offer for this very transfer (a resume). */
    fun sameOffer(other: RelayMessage.XferOfferIn): Boolean = other.id == id && manifestOf(other) == manifestOf(offer)

    private suspend fun closeHandle() {
        val h = handle
        handle = null
        h?.let { (_, open) -> withContext(env.io) { runCatching { open.close() } } }
    }

    private suspend fun removePartial() {
        if (isClipboard) {
            memory?.fill(0)
            memory = null
        } else {
            withContext(env.io) { runCatching { fs.deleteRecursively(partialDir) } }
        }
    }

    private fun enqueue(work: suspend () -> Unit) {
        queue.trySend {
            if (!state.isTerminal) {
                try {
                    work()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    env.logger.warn("Transfer $id: ${e.message}")
                    abort(RelayWire.ERROR, tell = true)
                }
            }
        }
    }

    private fun finish(next: ReceiverState, why: String? = null) {
        if (state.isTerminal) return
        state = next
        if (why != null) reason = why
        timer?.cancel()
        timer = null
        env.onChange()
    }

    /** Stops the transfer now (tells the other side with xferCancel if asked); false when it had ended. */
    private fun stopNow(why: String, tell: Boolean): Boolean {
        if (state.isTerminal) return false
        if (tell) link?.send(RelayMessage.XferCancel(id, why))
        finish(if (why == RelayWire.CANCELLED) ReceiverState.Cancelled else ReceiverState.Failed, why)
        return true
    }

    /** Closes the file and deletes partial data after the work already queued. */
    private fun cleanUpAfterQueue() {
        queue.trySend {
            closeHandle()
            removePartial()
        }
    }

    /** Stops the transfer, deletes partial data; tells the other side with xferCancel if asked. */
    private suspend fun abort(why: String, tell: Boolean) {
        if (!stopNow(why, tell)) return
        closeHandle()
        removePartial()
    }

    private fun sendAccept() {
        val resume = held.mapIndexed { index, offset -> ResumeOffset(index, offset) }
        reported = received
        link?.send(RelayMessage.XferAccept(id, resume))
    }

    private suspend fun handleFor(index: Int): RelayFileHandle {
        handle?.let { (at, open) -> if (at == index) return open }
        closeHandle()
        val opened = withContext(env.io) { fs.openWrite(partialPath(index)) }
        handle = index to opened
        return opened
    }

    private suspend fun write(chunk: RelayChunk) {
        val index = chunk.index.toInt()
        val file = files.getOrNull(index).takeIf { chunk.index in 0..Int.MAX_VALUE.toLong() } ?: return abort(RelayWire.ERROR, tell = true)
        val end = chunk.offset + chunk.payloadLength
        if (end > file.size) return abort(RelayWire.ERROR, tell = true)
        val have = held[index]
        if (chunk.offset > have) return abort(RelayWire.ERROR, tell = true) // a gap
        // At or below what is held: a chunk resent after a resume (the same bytes). Skip the held part.
        if (end <= have) return
        val skip = (have - chunk.offset).toInt()
        val from = chunk.payloadFrom + skip
        val length = chunk.payloadLength - skip
        if (isClipboard) {
            val buffer = memory ?: return
            System.arraycopy(chunk.frame, from, buffer, have.toInt(), length)
        } else {
            val open = handleFor(index)
            withContext(env.io) { open.write(chunk.frame, from, length, have) }
        }
        held[index] = end
        val now = received
        if (now - reported >= env.tuning.progressEveryBytes || now == total) {
            reported = now
            link?.send(RelayMessage.XferProgress(id, now))
        }
        env.onChange()
        if (end == file.size) closeHandle()
    }

    private suspend fun verify(hashes: List<String>): Boolean {
        if (isClipboard) return memory?.let { hashes[0] == sha256Hex(it) } ?: false
        return withContext(env.io) {
            files.indices.all { i ->
                val path = partialPath(i)
                if (fs.stat(path) == null) fs.writeBytes(path, ByteArray(0)) // empty files never got a chunk
                fs.sha256(path) == hashes[i]
            }
        }
    }

    /**
     * Moves [from] into [dir] under [name], or the first free numbered name. Each candidate is claimed
     * atomically by the never-replace move itself (no check-then-act): two transfers finishing
     * together get `photo.jpg` and `photo (2).jpg` instead of one failing.
     */
    private suspend fun moveToFreeName(from: Path, dir: Path, name: String): String =
        firstFreeName(name) { candidate -> !withContext(env.io) { fs.moveIfAbsent(from, dir.resolve(candidate)) } }

    private suspend fun placeFiles() {
        withContext(env.io) { fs.mkdirs(downloadDir) }
        if (isSingleFile(files)) {
            val name = moveToFreeName(partialPath(0), downloadDir, localComponent(files[0].path, platform))
            saved = name
            savedPath = downloadDir.resolve(name)
        } else {
            // Created atomically too: two transfers in the same minute get "<name> … (2)", never one merged folder.
            val folder = firstFreeName(receivedFolderName(from.name, now()), isFolder = true) { candidate ->
                !withContext(env.io) { fs.createDirectory(downloadDir.resolve(candidate)) }
            }
            val root = downloadDir.resolve(folder)
            for (i in files.indices) {
                val target = safeJoin(root, files[i].path, platform) ?: throw java.io.IOException("a path escaped the download folder")
                val parent = target.parent
                withContext(env.io) { fs.mkdirs(parent) }
                // Windows-only renames (`?` → `_`) can make two names equal: number them.
                moveToFreeName(partialPath(i), parent, target.fileName.toString())
            }
            saved = folder
            savedPath = root
        }
        withContext(env.io) { fs.deleteRecursively(partialDir) }
        val count = files.size
        notify?.notify(RelayNotice(NOTICE_TITLE, if (count == 1) "$saved from ${from.name}" else "$count files from ${from.name}"))
    }

    /** Null when written; else the reason to answer. */
    private suspend fun placeClipboard(): String? {
        val target = clipboard ?: return RelayWire.UNSUPPORTED
        val data = memory ?: return RelayWire.ERROR
        val content = if (offer.clip == ClipKind.Image) {
            if (data.size < PNG_SIGNATURE.size || !data.copyOfRange(0, PNG_SIGNATURE.size).contentEquals(PNG_SIGNATURE)) return RelayWire.UNSUPPORTED
            ClipContent.Image(data.copyOf())
        } else {
            ClipContent.Text(decodeUtf8Strict(data) ?: return RelayWire.ERROR)
        }
        when (val written = target.write(content)) {
            ClipboardWrite.Written -> Unit
            ClipboardWrite.Unsupported -> return RelayWire.UNSUPPORTED
            is ClipboardWrite.Failed -> {
                env.logger.warn("Transfer $id: could not write the clipboard (${written.message}).")
                return RelayWire.ERROR
            }
        }
        data.fill(0)
        memory = null
        saved = CLIPBOARD_SAVED
        val paste = if (platform == Platform.Windows) "Ctrl+V" else "⌘V"
        notify?.notify(RelayNotice(NOTICE_TITLE, "Clipboard from ${from.name}: paste with $paste"))
        return null
    }

    private suspend fun end(hashes: List<String>) {
        if (state != ReceiverState.Receiving) return
        suspend fun doneFail(why: String) {
            link?.send(RelayMessage.XferDone.Failed(id, why))
            finish(ReceiverState.Failed, why)
            closeHandle()
            removePartial()
        }
        if (hashes.size != files.size || held.indices.any { held[it] != files[it].size }) return doneFail(RelayWire.ERROR)
        state = ReceiverState.Verifying
        env.onChange()
        closeHandle()
        if (!verify(hashes)) return doneFail(RelayWire.HASH_MISMATCH)
        try {
            if (isClipboard) {
                placeClipboard()?.let { return doneFail(it) }
            } else {
                placeFiles()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            env.logger.warn("Transfer $id: could not save (${e.message}).")
            return doneFail(RelayWire.ERROR)
        }
        link?.send(RelayMessage.XferDone.Saved(id, saved ?: ""))
        finish(ReceiverState.Done)
        env.logger.info("Received ${if (files.size == 1) "1 file" else "${files.size} files"} from ${from.name}.")
    }

    /** Prepares storage (resuming what is on disk) and answers xferAccept. */
    suspend fun begin() {
        if (!isClipboard) {
            withContext(env.io) {
                fs.mkdirs(partialDir)
                val manifestPath = partialDir.resolve(MANIFEST)
                val previous = runCatching { fs.readBytes(manifestPath)?.decodeToString() }.getOrNull()
                val manifest = manifestOf(offer)
                if (previous != manifest) {
                    // Different (or no) data under this id: start clean.
                    fs.deleteRecursively(partialDir)
                    fs.mkdirs(partialDir)
                    fs.writeBytes(manifestPath, manifest.encodeToByteArray())
                }
                for (i in files.indices) {
                    val info = fs.stat(partialPath(i))
                    if (info == null || !info.isFile) continue
                    if (info.size > files[i].size) fs.truncate(partialPath(i), 0) else held[i] = info.size
                }
            }
        }
        if (state.isTerminal) {
            // Cancelled while storage was being prepared: the queued cleanup may have run before the
            // manifest was written, so clean up again and never accept.
            removePartial()
            return
        }
        state = ReceiverState.Receiving
        sendAccept()
        env.onChange()
    }

    /** The phone offered it again (a resume): answer xferAccept with what is held now. */
    fun reoffer(next: SendLink) {
        if (state.isTerminal) return
        link = next
        // Still preparing: begin() answers (to this link) once it knows what is held on disk; an
        // accept now would say "from 0" and make the sender restart a mostly received transfer.
        if (state == ReceiverState.Preparing) return
        timer?.cancel()
        timer = null
        // After the queued writes, so the offsets are what is really held.
        enqueue {
            closeHandle()
            state = ReceiverState.Receiving
            sendAccept()
            env.onChange()
        }
    }

    fun onChunk(from: SendLink, chunk: RelayChunk) {
        if (state != ReceiverState.Receiving && state != ReceiverState.Preparing) return
        link = from
        queuedBytes += chunk.payloadLength
        if (queuedBytes > MAX_QUEUED_BYTES) {
            if (stopNow(RelayWire.ERROR, tell = true)) cleanUpAfterQueue()
            return
        }
        enqueue {
            queuedBytes -= chunk.payloadLength
            write(chunk)
        }
    }

    fun onEnd(from: SendLink, sha256: List<String>) {
        link = from
        enqueue { end(sha256) }
    }

    fun onCancel(why: String) {
        if (state.isTerminal) return
        // The state flips right away (queued writes are skipped); the cleanup runs after them.
        finish(if (why == RelayWire.CANCELLED) ReceiverState.Cancelled else ReceiverState.Failed, why)
        cleanUpAfterQueue()
    }

    fun linkLost(lost: SendLink) {
        if (link !== lost || state.isTerminal) return
        link = null
        state = ReceiverState.Paused
        timer?.cancel()
        // The phone gives up after the same window; then nobody will resume this.
        timer = env.timers.schedule(env.tuning.resumeWindowMs) { if (stopNow(RelayWire.PEER_GONE, tell = false)) cleanUpAfterQueue() }
        env.onChange()
    }

    fun cancel() {
        if (stopNow(RelayWire.CANCELLED, tell = true)) cleanUpAfterQueue()
    }

    fun dispose() {
        timer?.cancel()
        timer = null
        queue.trySend { closeHandle() }
        queue.close()
    }

    /** Short status text (window, logs) (receiver.ts `receiverStatus`). */
    fun status(): String = when (state) {
        ReceiverState.Preparing -> "Starting"
        ReceiverState.Receiving -> "Receiving"
        ReceiverState.Verifying -> "Checking"
        ReceiverState.Paused -> "Paused: waiting for the phone"
        ReceiverState.Done -> "Received"
        ReceiverState.Cancelled -> "Cancelled"
        ReceiverState.Failed -> describeReason(reason ?: RelayWire.ERROR)
    }

    companion object {
        const val NOTICE_TITLE = "MobiDeck"
        const val CLIPBOARD_SAVED = "clipboard"

        /** A misbehaving router can't make us queue unbounded data. */
        const val MAX_QUEUED_BYTES = 2L * RelayWire.SEND_WINDOW_BYTES
    }
}

private fun decodeUtf8Strict(data: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(data))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

/** Deletes partial transfers whose newest file is older than 24 h (run at start). Blocking. */
fun cleanupPartials(fs: RelayFs, downloadDir: Path, nowMillis: Long, maxAgeMs: Long = RelayWire.PARTIAL_MAX_AGE_MS): Int {
    val root = downloadDir.resolve(PARTIAL_DIR)
    val entries = try {
        fs.list(root)
    } catch (_: Exception) {
        return 0
    }
    var removed = 0
    for (entry in entries) {
        val dir = root.resolve(entry)
        val info = runCatching { fs.stat(dir) }.getOrNull() ?: continue
        var newest = info.mtimeMillis
        if (info.isDirectory) {
            for (name in runCatching { fs.list(dir) }.getOrDefault(emptyList())) {
                runCatching { fs.stat(dir.resolve(name)) }.getOrNull()?.let { newest = maxOf(newest, it.mtimeMillis) }
            }
        }
        if (nowMillis - newest > maxAgeMs) {
            runCatching { fs.deleteRecursively(dir) }
            removed++
        }
    }
    return removed
}
