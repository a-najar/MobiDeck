package dev.youdroid.mobideck.desktop.app.relay

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.files.FilePicker
import dev.youdroid.mobideck.desktop.server.files.PickRequest
import dev.youdroid.mobideck.desktop.server.files.RevealResult
import dev.youdroid.mobideck.desktop.server.relay.PeerView
import dev.youdroid.mobideck.desktop.server.relay.RelayApi
import dev.youdroid.mobideck.desktop.server.relay.RelayOutcome
import dev.youdroid.mobideck.desktop.server.relay.RelayTarget
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A line under the send card ("Sending to B", "The clipboard is empty."); it fades after a while. */
data class TransfersMessage(val text: String, val isError: Boolean)

data class TransfersUiState(
    val peers: List<PeerView> = emptyList(),
    /** The chosen peer's id; the first peer when the choice is gone. */
    val selectedPeerId: String? = null,
    val rows: List<TransferRow> = emptyList(),
    val receive: RelaySettings = RelaySettings(),
    /** Where received files go now ("Save files to"). */
    val downloadFolder: String = "",
    val message: TransfersMessage? = null,
    /** A picker is open or a send is being prepared: the send buttons wait. */
    val busy: Boolean = false,
    /** "Send files…" needs the native picker. */
    val canPick: Boolean = false,
    /** "Show in Finder" / "Show in Explorer". */
    val revealLabel: String = "Show in Finder",
) {
    /** Why nothing can be sent now (no other computer), or null (relay-model.ts `sendBlocked`). */
    val sendBlocked: String? get() = if (peers.isEmpty()) SEND_BLOCKED else null

    val canSend: Boolean get() = sendBlocked == null && !busy

    val selectedPeer: PeerView? get() = peers.firstOrNull { it.id == selectedPeerId } ?: peers.firstOrNull()

    /** A transfer is running (the nav badge). */
    val anyActive: Boolean get() = rows.any { it.active }
}

/**
 * The Transfers screen's state holder (app/renderer/relay.ts + relay-model.ts) over [RelayApi]:
 * peers to send to, "Send files… / Send folder… / Send clipboard", the transfers list with Cancel
 * and Show in Finder, and the receive switches + folder (written to settings.json by the API).
 * All I/O happens inside the ports (relay endpoint, picker); intents only launch them.
 */
class TransfersViewModel(
    private val relay: RelayApi,
    private val picker: FilePicker?,
    platform: Platform,
    private val scope: CoroutineScope,
    private val messageMs: Long = MESSAGE_MS,
) {
    private val selected = MutableStateFlow<String?>(null)
    private val message = MutableStateFlow<TransfersMessage?>(null)
    private val busy = MutableStateFlow(false)
    private var messageJob: Job? = null
    private val revealLabel = if (platform == Platform.Windows) "Show in Explorer" else "Show in Finder"

    private data class Local(val selected: String?, val message: TransfersMessage?, val busy: Boolean)

    private val local = combine(selected, message, busy, ::Local)

    val state: StateFlow<TransfersUiState> =
        combine(relay.peers, relay.transfers, relay.receiveSettings, local) { peers, transfers, receive, local ->
            TransfersUiState(
                peers = peers,
                selectedPeerId = local.selected?.takeIf { id -> peers.any { it.id == id } } ?: peers.firstOrNull()?.id,
                rows = transfers.take(MAX_SHOWN_TRANSFERS).map(::transferRow),
                receive = receive,
                downloadFolder = relay.downloadFolder(receive).orEmpty(),
                message = local.message,
                busy = local.busy,
                canPick = picker != null,
                revealLabel = revealLabel,
            )
        }.stateIn(scope, SharingStarted.Eagerly, initial())

    private fun initial() = TransfersUiState(
        peers = relay.peers.value,
        selectedPeerId = relay.peers.value.firstOrNull()?.id,
        rows = relay.transfers.value.take(MAX_SHOWN_TRANSFERS).map(::transferRow),
        receive = relay.receiveSettings.value,
        downloadFolder = relay.downloadFolder(relay.receiveSettings.value).orEmpty(),
        canPick = picker != null,
        revealLabel = revealLabel,
    )

    /** Re-reads the receive settings (each time the screen is shown). */
    fun load() {
        scope.launch { relay.refresh() }
    }

    fun selectPeer(id: String) {
        selected.value = id
    }

    /** "Send files…": the native picker, then the chosen files. */
    fun sendFiles() = pickAndSend(PickRequest(title = "Send to ${target()?.name ?: "another computer"}", directories = false))

    /** "Send folder…": a folder goes with its relative paths. */
    fun sendFolder() = pickAndSend(PickRequest(title = "Send a folder to ${target()?.name ?: "another computer"}", multiple = false, foldersOnly = true))

    /** Files or folders from elsewhere (e.g. dropped on the window). */
    fun sendPaths(paths: List<Path>) = whileBusy {
        val peer = target() ?: return@whileBusy show(SEND_BLOCKED, true)
        report(relay.sendPaths(paths, RelayTarget.Computer(peer.id)))
    }

    fun sendClipboard() = whileBusy {
        val peer = target() ?: return@whileBusy show(SEND_BLOCKED, true)
        report(relay.sendClipboard(RelayTarget.Computer(peer.id)))
    }

    fun cancel(id: String) {
        relay.cancel(id)
    }

    fun reveal(id: String) {
        scope.launch {
            (relay.reveal(id) as? RevealResult.Failed)?.let { show(it.message, true) }
        }
    }

    fun setReceiveFiles(on: Boolean) = saveReceive { it.copy(receiveFiles = on) }

    fun setReceiveClipboard(on: Boolean) = saveReceive { it.copy(receiveClipboard = on) }

    /** "Change…": a folder picker, then the new folder is saved. */
    fun changeDownloadFolder() {
        val picker = picker ?: return
        scope.launch {
            val chosen = picker.pick(PickRequest(title = "Save received files in", multiple = false, foldersOnly = true))?.firstOrNull() ?: return@launch
            save { it.copy(downloadDir = chosen.toAbsolutePath().toString()) }
        }
    }

    fun dismissMessage() {
        message.value = null
    }

    private fun target(): PeerView? = state.value.selectedPeer

    private fun pickAndSend(request: PickRequest) {
        val picker = picker ?: return show("Choosing files needs the MobiDeck app.", true)
        whileBusy {
            val peer = target() ?: return@whileBusy show(SEND_BLOCKED, true)
            val paths = picker.pick(request)
            if (paths.isNullOrEmpty()) return@whileBusy
            report(relay.sendPaths(paths, RelayTarget.Computer(peer.id)))
        }
    }

    private fun whileBusy(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                block()
            } finally {
                busy.value = false
            }
        }
    }

    private fun report(outcome: RelayOutcome) = when (outcome) {
        is RelayOutcome.Ok -> show(outcome.message ?: "Sending", false)
        is RelayOutcome.Failed -> show(outcome.message, true)
    }

    private fun saveReceive(change: (RelaySettings) -> RelaySettings) {
        scope.launch { save(change) }
    }

    private suspend fun save(change: (RelaySettings) -> RelaySettings) {
        val result = relay.setReceiveSettings(change(relay.receiveSettings.value))
        if (result is SettingsResult.Failed) show(result.message, true)
    }

    private fun show(text: String, isError: Boolean) {
        message.value = TransfersMessage(text, isError)
        messageJob?.cancel()
        messageJob = scope.launch {
            delay(messageMs)
            message.value = null
        }
    }

    companion object {
        /** relay.ts hides its message line after 6 s. */
        const val MESSAGE_MS = 6_000L
    }
}
