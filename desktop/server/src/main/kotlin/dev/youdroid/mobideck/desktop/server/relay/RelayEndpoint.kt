package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.clipboard.ClipContent
import dev.youdroid.mobideck.desktop.server.clipboard.Clipboard
import dev.youdroid.mobideck.desktop.server.clipboard.NoClipboard
import dev.youdroid.mobideck.desktop.server.files.DownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.FilePicker
import dev.youdroid.mobideck.desktop.server.files.PickRequest
import dev.youdroid.mobideck.desktop.server.files.Reveal
import dev.youdroid.mobideck.desktop.server.files.RevealResult
import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
import dev.youdroid.mobideck.desktop.server.storage.exclusively
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.desktop.server.storage.isValidDownloadDir
import dev.youdroid.mobideck.desktop.server.storage.loadSettings
import dev.youdroid.mobideck.desktop.server.storage.saveSettings
import dev.youdroid.mobideck.protocol.relay.ClipKind
import dev.youdroid.mobideck.protocol.relay.Mdx1
import dev.youdroid.mobideck.protocol.relay.Mdx1Decode
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import dev.youdroid.mobideck.protocol.relay.RelayWire
import dev.youdroid.mobideck.protocol.relay.WirePeer
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.io.IOException
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The v1.6 relay endpoint: everything one computer does for "clipboard and files between computers"
 * (port of desktop-companion/src/relay/service.ts). The phone is the router; this computer only ever
 * talks to phones ([PhoneRelayLink]s). It keeps the peers each relay-capable phone reported and the
 * transfers it sends ([RelaySender]) and receives ([RelayReceiver]) by transfer id, so a transfer
 * survives its phone connection dropping and resumes on a new one.
 *
 * The session layer feeds it ([RelaySessions]); the window reads and drives it ([RelayApi]). All OS
 * access (files, clipboard, picker, reveal, notifications, clock) is injected. State is confined to
 * one serial dispatcher (see RelayEngine.kt); every entry point posts onto it or hops to it.
 *
 * Long-lived (one per companion): [open] at each server start (this computer's id, receive settings,
 * the 24 h partial cleanup), [close] at each stop (transfers are dropped, as the reference's service is).
 */
class RelayEndpoint(
    private val platform: Platform,
    private val settingsStore: SettingsStore,
    private val downloads: DownloadsFolder,
    clipboard: Clipboard?,
    private val filePicker: FilePicker? = null,
    private val revealer: Reveal? = null,
    private val logger: ServerLogger = ServerLogger.SILENT,
    private val notifier: RelayNotifier = RelayNotifier { logger.info("${it.title}: ${it.body}") },
    private val fs: RelayFs = NioRelayFs,
    private val clock: Clock = SystemClock,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val serial: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    timers: RelayTimers? = null,
    private val randomId: () -> String = { UUID.randomUUID().toString() },
    tuning: RelayTuning = RelayTuning(),
) : RelaySessions, RelayApi {
    /** The stand-in clipboard counts as none: clipboard transfers answer UNSUPPORTED. */
    private val clipboard: Clipboard? = clipboard?.takeIf { it !== NoClipboard }

    private val env = RelayEnvironment(
        serial = serial,
        io = io,
        scope = scope,
        fs = fs,
        timers = timers ?: CoroutineRelayTimers(scope, serial),
        logger = logger,
        tuning = tuning,
        onChange = ::publish,
    )

    override val available: Boolean get() = true

    // ---- state (serial dispatcher only) ----

    private var selfId: String = ""
    private var closed = true
    private val links = LinkedHashSet<PhoneRelayLink>()
    private val peersByLink = LinkedHashMap<PhoneRelayLink, List<WirePeer>>()
    private val senders = LinkedHashMap<String, Started<RelaySender>>()
    private val receivers = LinkedHashMap<String, Started<RelayReceiver>>()

    /**
     * Offers being checked (they suspend), so a duplicate offer can't start a second receiver; the
     * value is the reason an xferCancel for it gave meanwhile (then it is never accepted).
     */
    private val pendingOffers = HashMap<String, String?>()

    private class Started<T>(val transfer: T, val startedAt: Long)

    private val mutablePeers = MutableStateFlow<List<PeerView>>(emptyList())
    override val peers: StateFlow<List<PeerView>> = mutablePeers.asStateFlow()

    private val mutableTransfers = MutableStateFlow<List<TransferView>>(emptyList())
    override val transfers: StateFlow<List<TransferView>> = mutableTransfers.asStateFlow()

    private val mutableReceive = MutableStateFlow(RelaySettings())
    override val receiveSettings: StateFlow<RelaySettings> = mutableReceive.asStateFlow()

    // ---- lifecycle ----

    /** A server start: this computer's serverId (a transfer to itself is refused), settings, cleanup. */
    fun open(selfId: String) {
        post {
            this.selfId = selfId.lowercase()
            closed = false
            val settings = currentSettings()
            try {
                val removed = withContext(io) { cleanupPartials(fs, settings.downloadDir, clock.nowMillis()) }
                if (removed > 0) logger.info("Deleted $removed unfinished transfer${if (removed == 1) "" else "s"} older than 24 hours.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Could not clean up unfinished transfers: ${e.message}")
            }
        }
    }

    override fun close() {
        post {
            closed = true
            senders.values.forEach { it.transfer.dispose() }
            receivers.values.forEach { it.transfer.dispose() }
            senders.clear()
            receivers.clear()
            links.clear()
            peersByLink.clear()
            pendingOffers.clear()
            publish()
        }
    }

    private fun post(block: suspend () -> Unit) {
        scope.launch(serial) { block() }
    }

    // ---- RelaySessions (the session layer) ----

    override fun attach(link: PhoneRelayLink) = post { if (!closed) links += link }

    override fun detach(link: PhoneRelayLink) = post {
        links -= link
        val hadPeers = peersByLink.remove(link) != null
        senders.values.forEach { it.transfer.linkLost(link) }
        receivers.values.forEach { it.transfer.linkLost(link) }
        if (hadPeers) publish()
    }

    override fun onMessage(link: PhoneRelayLink, message: RelayMessage) = post {
        if (closed || link !in links) return@post
        when (message) {
            is RelayMessage.Peers -> {
                peersByLink[link] = message.peers
                publish()
            }
            is RelayMessage.ClipRequest -> scope.launch(serial) {
                val outcome = sendClipboardNow(RelayTarget.of(message.to), link, message.requestId)
                if (outcome is RelayOutcome.Failed) logger.warn("Clipboard request from the phone: ${outcome.message}")
            }
            is RelayMessage.XferOfferIn -> scope.launch(serial) {
                try {
                    handleOffer(link, message)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Relay offer failed: ${e.message}")
                }
            }
            is RelayMessage.XferOfferOut -> Unit // a computer never receives the sender's form
            is RelayMessage.XferAccept -> {
                val sender = senders[message.id]?.transfer ?: return@post run { link.send(RelayMessage.XferCancel(message.id, RelayWire.ERROR)) }
                sender.onAccept(link, message.resume)
            }
            is RelayMessage.XferProgress -> senders[message.id]?.transfer?.onProgress(link, message.received)
            is RelayMessage.XferEnd -> receivers[message.id]?.transfer?.onEnd(link, message.sha256)
            is RelayMessage.XferDone -> {
                val sender = senders[message.id]?.transfer ?: return@post
                sender.onDone(message)
                when (message) {
                    is RelayMessage.XferDone.Saved -> logger.info("${if (sender.purpose == XferPurpose.Clipboard) "The clipboard" else "Files"} arrived on ${sender.to.name}.")
                    is RelayMessage.XferDone.Failed -> logger.warn("Sending to ${sender.to.name} failed: ${describeReason(message.reason)}.")
                }
            }
            is RelayMessage.XferCancel -> {
                if (message.id in pendingOffers) pendingOffers[message.id] = message.reason
                senders[message.id]?.transfer?.onCancel(message.reason)
                receivers[message.id]?.transfer?.onCancel(message.reason)
            }
        }
    }

    override fun onFrame(link: PhoneRelayLink, frame: ByteArray) = post {
        if (closed || link !in links) return@post
        when (val decoded = Mdx1.decode(frame)) {
            is Mdx1Decode.Invalid -> {
                val receiver = decoded.transferId?.let { receivers[it]?.transfer }
                if (receiver != null && !receiver.isFinished) {
                    logger.warn("Transfer ${decoded.transferId}: ${decoded.reason}.")
                    receiver.cancel() // tells the sender (ERROR is implied by a broken frame)
                }
            }
            is Mdx1Decode.Ok -> {
                val receiver = receivers[decoded.header.transferId]?.transfer
                if (receiver == null || receiver.isFinished) return@post // not an active transfer: dropped
                receiver.onChunk(link, RelayChunk.of(decoded.header, frame))
            }
        }
    }

    override suspend fun runAction(action: RelayAction, link: PhoneRelayLink?): RelayOutcome = withContext(serial) {
        when (action) {
            is RelayAction.SendClipboard -> sendClipboardNow(action.to, link, requestId = null)
            is RelayAction.SendFiles -> {
                val picker = filePicker ?: return@withContext RelayOutcome.Failed(NEEDS_APP)
                when (val target = resolveTarget(action.to, link)) {
                    is Resolved.No -> RelayOutcome.Failed(target.message)
                    is Resolved.Yes -> {
                        // The press answers right away; the picker stays open as long as the user needs.
                        scope.launch { pickAndSend(picker, target.peer, link) }
                        RelayOutcome.Ok("Choose what to send to ${target.peer.name} on the computer")
                    }
                }
            }
        }
    }

    private suspend fun pickAndSend(picker: FilePicker, peer: WirePeer, link: PhoneRelayLink?) {
        try {
            val paths = picker.pick(PickRequest(title = "Send to ${peer.name}"))
            if (paths.isNullOrEmpty()) return
            val outcome = withContext(serial) { sendPathsNow(paths, RelayTarget.Computer(peer.id), link?.takeIf { it in links }) }
            if (outcome is RelayOutcome.Failed) {
                logger.warn("Send files: ${outcome.message}")
                notifier.notify(RelayNotice(RelayReceiver.NOTICE_TITLE, "Could not send: ${outcome.message}"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Send files failed: ${e.message}")
        }
    }

    // ---- RelayApi (the window) ----

    override suspend fun sendPaths(paths: List<Path>, to: RelayTarget): RelayOutcome = withContext(serial) { sendPathsNow(paths, to, via = null) }

    override suspend fun sendClipboard(to: RelayTarget): RelayOutcome = withContext(serial) { sendClipboardNow(to, via = null, requestId = null) }

    override fun cancel(transferId: String): Boolean {
        val running = transfers.value.any { it.id == transferId && !it.state.isFinished }
        if (running) post { cancelNow(transferId) }
        return running
    }

    override suspend fun reveal(transferId: String): RevealResult {
        val revealer = revealer ?: return RevealResult.Failed("Showing files is not available here.")
        val path = withContext(serial) { revealPath(transferId) } ?: return RevealResult.Failed("There is nothing to show for this transfer.")
        return withContext(io) { revealer.reveal(path) }
    }

    override suspend fun setReceiveSettings(settings: RelaySettings): SettingsResult {
        settings.downloadDir?.let { if (!isValidDownloadDir(it)) return SettingsResult.Failed("That is not a folder MobiDeck can save to.") }
        return withContext(io) {
            settingsStore.exclusively {
                val loaded = loadSettings(settingsStore)
                // Never overwrite a file the user broke by hand: that would silently drop their edit.
                if (loaded.errors.isNotEmpty()) return@exclusively SettingsResult.Failed("settings.json has errors; fix it first:\n${formatErrors(loaded.errors)}")
                try {
                    saveSettings(settingsStore, loaded.settings.copy(relay = settings))
                } catch (e: IOException) {
                    return@exclusively SettingsResult.Failed("Cannot save settings.json: ${e.message}")
                }
                mutableReceive.value = settings
                SettingsResult.Saved
            }
        }
    }

    override fun downloadFolder(settings: RelaySettings): String = downloads.folder(settings).toString()

    override suspend fun refresh() {
        currentSettings()
    }

    // ---- peers ----

    private fun allPeers(): List<Pair<WirePeer, PhoneRelayLink>> {
        val out = LinkedHashMap<String, Pair<WirePeer, PhoneRelayLink>>()
        for ((link, peers) in peersByLink) for (peer in peers) if (peer.id != selfId) out[peer.id] = peer to link
        return out.values.toList()
    }

    private sealed interface Resolved {
        data class Yes(val peer: WirePeer, val link: PhoneRelayLink) : Resolved

        data class No(val message: String) : Resolved
    }

    private fun resolveTarget(to: RelayTarget, via: PhoneRelayLink?, allowUnlisted: Boolean = false): Resolved {
        val candidates = if (via != null) peersByLink[via].orEmpty().filter { it.id != selfId }.map { it to via } else allPeers()
        val id = when (to) {
            RelayTarget.Other -> {
                return candidates.singleOrNull()?.let { (peer, link) -> Resolved.Yes(peer, link) }
                    ?: Resolved.No(if (candidates.isEmpty()) NO_PEERS else SEVERAL_PEERS)
            }
            is RelayTarget.Computer -> to.serverId.lowercase()
        }
        if (id == selfId) return Resolved.No("That is this computer.")
        candidates.firstOrNull { it.first.id == id }?.let { (peer, link) -> return Resolved.Yes(peer, link) }
        // A phone's own clipRequest names a computer it is connected to, even if its peers list lags.
        if (allowUnlisted && via != null) return Resolved.Yes(WirePeer(id, "Other computer"), via)
        return Resolved.No("That computer is not connected to your phone right now.")
    }

    // ---- sending ----

    private fun startSender(sender: RelaySender) {
        senders[sender.id] = Started(sender, clock.nowMillis())
        prune()
        sender.start()
    }

    private suspend fun sendClipboardNow(to: RelayTarget, via: PhoneRelayLink?, requestId: String?): RelayOutcome {
        fun no(reason: String, message: String): RelayOutcome {
            // A phone's clipRequest gets a cancel it can match by requestId.
            if (requestId != null && via != null) via.send(RelayMessage.XferCancel(randomId(), reason, requestId))
            return RelayOutcome.Failed(message, reason)
        }
        val target = when (val resolved = resolveTarget(to, via, allowUnlisted = requestId != null)) {
            is Resolved.No -> return no(RelayWire.PEER_GONE, resolved.message)
            is Resolved.Yes -> resolved
        }
        val source = clipboard ?: return no(RelayWire.UNSUPPORTED, "This computer cannot read its clipboard.")
        val content = try {
            source.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Could not read the clipboard: ${e.message}")
            return no(RelayWire.ERROR, "Could not read the clipboard.")
        }
        val (kind, data) = when (content) {
            ClipContent.Empty -> return no(RelayWire.EMPTY_CLIPBOARD, "The clipboard is empty.")
            ClipContent.Unsupported -> return no(RelayWire.UNSUPPORTED, "Only text can be sent from the clipboard here; images need the MobiDeck app.")
            is ClipContent.Files -> return no(RelayWire.UNSUPPORTED, "Copied files can't be sent as the clipboard; use Send files instead.")
            is ClipContent.Text -> ClipKind.Text to content.text.encodeToByteArray()
            is ClipContent.Image -> ClipKind.Image to content.png
        }
        if (data.size > (if (kind == ClipKind.Text) RelayWire.MAX_CLIP_TEXT_BYTES else RelayWire.MAX_CLIP_IMAGE_BYTES)) {
            return no(RelayWire.TOO_LARGE, if (kind == ClipKind.Text) "The copied text is larger than 16 MB." else "The copied image is larger than 64 MB.")
        }
        val sender = RelaySender(
            id = randomId(),
            to = target.peer,
            purpose = XferPurpose.Clipboard,
            sources = listOf(bufferSource(if (kind == ClipKind.Text) RelayWire.CLIP_TEXT_NAME else RelayWire.CLIP_IMAGE_NAME, data)),
            env = env,
            link = target.link,
            clip = kind,
            requestId = requestId,
        )
        startSender(sender)
        logger.info("Sending the clipboard (${kind.wire}) to ${target.peer.name}.")
        return RelayOutcome.Ok("Sending the clipboard to ${target.peer.name}", sender.id)
    }

    private suspend fun sendPathsNow(paths: List<Path>, to: RelayTarget, via: PhoneRelayLink?): RelayOutcome {
        val target = when (val resolved = resolveTarget(to, via)) {
            is Resolved.No -> return RelayOutcome.Failed(resolved.message)
            is Resolved.Yes -> resolved
        }
        val collected = withContext(io) { collectFiles(fs, paths) }
        collected.warnings.forEach(logger::warn)
        val files = when (collected) {
            is CollectResult.Failed -> return RelayOutcome.Failed(collected.message)
            is CollectResult.Ok -> collected.files
        }
        // The target may have gone while we were reading folders.
        val still = when (val resolved = resolveTarget(RelayTarget.Computer(target.peer.id), via ?: target.link)) {
            is Resolved.No -> return RelayOutcome.Failed(resolved.message)
            is Resolved.Yes -> resolved
        }
        val sender = RelaySender(
            id = randomId(),
            to = still.peer,
            purpose = XferPurpose.Files,
            sources = files.map { fileSource(fs, it.localPath, it.path, it.size) },
            env = env,
            link = still.link,
        )
        startSender(sender)
        logger.info("Sending ${if (files.size == 1) "1 file" else "${files.size} files"} to ${still.peer.name}.")
        val skipped = collected.warnings.size
        return RelayOutcome.Ok("Sending to ${still.peer.name}${if (skipped > 0) " ($skipped skipped)" else ""}", sender.id)
    }

    // ---- receiving ----

    private suspend fun handleOffer(link: PhoneRelayLink, offer: RelayMessage.XferOfferIn) {
        receivers[offer.id]?.transfer?.let { existing ->
            if (!existing.sameOffer(offer)) return run { link.send(RelayMessage.XferCancel(offer.id, RelayWire.ERROR)) }
            // A resume, or a re-offer after we already finished: answer with the outcome again.
            when (existing.state) {
                ReceiverState.Done -> link.send(RelayMessage.XferDone.Saved(offer.id, existing.saved ?: ""))
                ReceiverState.Failed, ReceiverState.Cancelled -> link.send(RelayMessage.XferCancel(offer.id, existing.reason ?: RelayWire.ERROR))
                else -> existing.reoffer(link)
            }
            return
        }
        if (offer.id in pendingOffers) return
        if (offer.id in senders) return run { link.send(RelayMessage.XferCancel(offer.id, RelayWire.ERROR)) }
        pendingOffers[offer.id] = null
        try {
            val settings = currentSettings()
            val verdict = withContext(io) { checkIncomingOffer(offer, settings, fs, downloads::freeBytes, clipboard) }
            if (closed) return
            pendingOffers[offer.id]?.let { why ->
                // Cancelled by the sender while we were checking: nothing was created; never accept.
                logger.info("A transfer from ${offer.from.name} was cancelled before it started (${describeReason(why)}).")
                return
            }
            if (verdict is OfferCheck.Refused) {
                logger.warn("Refused a transfer from ${offer.from.name}: ${verdict.message}.")
                link.send(RelayMessage.XferCancel(offer.id, verdict.reason))
                return
            }
            val receiver = RelayReceiver(offer, link, env, settings.downloadDir, platform, clipboard, notifier, now)
            receivers[offer.id] = Started(receiver, clock.nowMillis())
            prune()
            try {
                receiver.begin()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Cannot start receiving from ${offer.from.name}: ${e.message}")
                receiver.cancel()
                link.send(RelayMessage.XferCancel(offer.id, RelayWire.ERROR))
            }
        } finally {
            pendingOffers -= offer.id
            publish()
        }
    }

    /** settings.json `relay` now (defaults when absent or invalid), with the folder resolved. */
    private suspend fun currentSettings(): ReceiveSettings {
        // Read and publish under the store's lock, as setReceiveSettings saves and publishes: a read that
        // started before a save must not publish the old settings after it (seen first on Windows CI).
        val relay = withContext(io) {
            settingsStore.exclusively {
                val loaded = runCatching { loadSettings(settingsStore).settings.relay }.getOrNull() ?: RelaySettings()
                loaded.also { mutableReceive.value = it }
            }
        }
        return ReceiveSettings(relay.receiveFiles, relay.receiveClipboard, downloads.folder(relay))
    }

    private fun cancelNow(id: String) {
        senders[id]?.transfer?.takeIf { !it.isFinished }?.let { return it.cancel() }
        receivers[id]?.transfer?.takeIf { !it.isFinished }?.cancel()
    }

    private fun revealPath(id: String): Path? {
        senders[id]?.let { return it.transfer.sources.firstOrNull()?.localPath }
        return receivers[id]?.transfer?.savedPath
    }

    /** Keeps the newest finished transfers only. */
    private fun prune() {
        val finished = senders.filterValues { it.transfer.isFinished }.map { Triple(it.key, it.value.startedAt, senders as MutableMap<String, *>) } +
            receivers.filterValues { it.transfer.isFinished }.map { Triple(it.key, it.value.startedAt, receivers as MutableMap<String, *>) }
        // Disposed as they go: a receiver's work queue (and anything it holds) must not outlive it.
        finished.sortedByDescending { it.second }.drop(MAX_KEPT_FINISHED).forEach { (id, _, map) ->
            when (val gone = map.remove(id)) {
                is Started<*> -> when (val transfer = gone.transfer) {
                    is RelayReceiver -> transfer.dispose()
                    is RelaySender -> transfer.dispose()
                }
            }
        }
    }

    // ---- views ----

    private fun publish() {
        mutablePeers.value = allPeers().map { (peer) -> PeerView(peer.id, peer.name) }
        val views = senders.values.map { it.startedAt to senderView(it) } + receivers.values.map { it.startedAt to receiverView(it) }
        mutableTransfers.value = views.sortedByDescending { it.first }.map { it.second }
    }

    private fun senderView(entry: Started<RelaySender>): TransferView {
        val sender = entry.transfer
        val state = when (sender.state) {
            SenderState.Offered -> TransferState.Waiting
            SenderState.Sending -> TransferState.Active
            SenderState.Finishing -> TransferState.Checking
            SenderState.Paused -> TransferState.Paused
            SenderState.Done -> TransferState.Done
            SenderState.Failed -> TransferState.Failed
            SenderState.Cancelled -> TransferState.Cancelled
        }
        return TransferView(
            id = sender.id,
            direction = TransferDirection.Send,
            purpose = sender.purpose,
            peer = PeerView(sender.to.id, sender.to.name),
            name = displayName(sender.purpose, sender.sources.map { it.path }),
            files = sender.sources.size,
            total = sender.total,
            done = sender.received,
            state = state,
            status = sender.status(),
            canReveal = sender.sources.firstOrNull()?.localPath != null,
            startedAtMillis = entry.startedAt,
        )
    }

    private fun receiverView(entry: Started<RelayReceiver>): TransferView {
        val receiver = entry.transfer
        val state = when (receiver.state) {
            ReceiverState.Preparing -> TransferState.Waiting
            ReceiverState.Receiving -> TransferState.Active
            ReceiverState.Verifying -> TransferState.Checking
            ReceiverState.Paused -> TransferState.Paused
            ReceiverState.Done -> TransferState.Done
            ReceiverState.Failed -> TransferState.Failed
            ReceiverState.Cancelled -> TransferState.Cancelled
        }
        val name = if (receiver.state == ReceiverState.Done && receiver.purpose == XferPurpose.Files) {
            receiver.saved.orEmpty()
        } else {
            displayName(receiver.purpose, receiver.files.map { it.path })
        }
        return TransferView(
            id = receiver.id,
            direction = TransferDirection.Receive,
            purpose = receiver.purpose,
            peer = PeerView(receiver.from.id, receiver.from.name),
            name = name,
            files = receiver.files.size,
            total = receiver.total,
            done = receiver.received,
            state = state,
            status = receiver.status(),
            canReveal = receiver.savedPath != null,
            startedAtMillis = entry.startedAt,
        )
    }

    companion object {
        const val MAX_KEPT_FINISHED = 50
        const val NO_PEERS = "No other computer is connected to your phone. Connect the phone to both computers first."
        const val SEVERAL_PEERS = "Your phone is connected to several computers: choose which one in the key’s settings."
        const val NEEDS_APP = "Sending files needs the MobiDeck app on this computer."

        /** "report.pdf", "Photos (3 files)", "3 files", "Clipboard (text)". Never clipboard contents. */
        fun displayName(purpose: XferPurpose, paths: List<String>): String {
            if (purpose == XferPurpose.Clipboard) return if (paths.firstOrNull() == RelayWire.CLIP_IMAGE_NAME) "Clipboard (image)" else "Clipboard (text)"
            if (paths.size == 1) return paths[0].substringAfterLast('/')
            val tops = paths.map { it.substringBefore('/') }.toSet()
            val top = tops.singleOrNull()?.takeIf { paths.all { p -> '/' in p } }
            return if (top != null) "$top (${paths.size} files)" else "${paths.size} files"
        }
    }
}
