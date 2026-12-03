package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.files.RevealResult
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.protocol.relay.XferPurpose
import java.nio.file.Path
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Phase 4 seam: the window's view of the relay ("Send to another computer" card, transfers list,
// "Receive" section). Reference: desktop-companion/app/relay-model.ts, app/renderer/relay.ts and
// service.ts `PeerView` / `TransferView`. Implemented by the RELAY-ENDPOINT agent; `FakeRelayApi`
// (testFixtures) for view-model tests.

/** Another computer reachable through a connected phone right now. */
data class PeerView(val id: String, val name: String)

enum class TransferDirection { Send, Receive }

/** service.ts `TransferState`. */
enum class TransferState {
    Waiting,
    Active,
    Paused,
    Checking,
    Done,
    Failed,
    Cancelled,
    ;

    val isFinished: Boolean get() = this == Done || this == Failed || this == Cancelled
}

/** service.ts `TransferView`. Never carries clipboard contents or file data. */
data class TransferView(
    val id: String,
    val direction: TransferDirection,
    val purpose: XferPurpose,
    val peer: PeerView,
    /** "report.pdf", "Photos (3 files)", "Clipboard (text)". */
    val name: String,
    val files: Int,
    val total: Long,
    /** Bytes the receiver holds. */
    val done: Long,
    val state: TransferState,
    /** User-facing status line ("Waiting for the other computer…", "Saved to Downloads/MobiDeck"). */
    val status: String,
    /** "Show in Finder / Explorer" is possible. */
    val canReveal: Boolean,
    val startedAtMillis: Long,
)

interface RelayApi {
    val peers: StateFlow<List<PeerView>>

    /** Running first, then finished ones (newest first; the reference keeps the last 50). */
    val transfers: StateFlow<List<TransferView>>

    /** settings.json `relay` (defaults filled in; `downloadDir` null = the default folder). */
    val receiveSettings: StateFlow<RelaySettings>

    /** The window: send these local files / folders (from the picker or a drop). */
    suspend fun sendPaths(paths: List<Path>, to: RelayTarget): RelayOutcome

    /** The window: send this computer's clipboard. */
    suspend fun sendClipboard(to: RelayTarget): RelayOutcome

    /** Cancels a running transfer (`xferCancel CANCELLED`); false when unknown or finished. */
    fun cancel(transferId: String): Boolean

    /** "Show in Finder / Explorer" for a finished incoming transfer (on IO). */
    suspend fun reveal(transferId: String): RevealResult

    /** Writes settings.json `relay` (unknown keys kept). */
    suspend fun setReceiveSettings(settings: RelaySettings): SettingsResult

    /** RELAY-ENDPOINT: the folder received files land in for [settings] (the default one resolved), for the window. */
    fun downloadFolder(settings: RelaySettings): String? = settings.downloadDir

    /** RELAY-ENDPOINT: re-reads settings.json `relay` into [receiveSettings] (the window's first load, on IO). */
    suspend fun refresh() = Unit
}

/** Stand-in until the endpoint lands: no peers, nothing to send. */
class NoRelayApi : RelayApi {
    override val peers: StateFlow<List<PeerView>> = MutableStateFlow(emptyList<PeerView>()).asStateFlow()
    override val transfers: StateFlow<List<TransferView>> = MutableStateFlow(emptyList<TransferView>()).asStateFlow()
    override val receiveSettings: StateFlow<RelaySettings> = MutableStateFlow(RelaySettings()).asStateFlow()

    override suspend fun sendPaths(paths: List<Path>, to: RelayTarget): RelayOutcome = RelayOutcome.Failed(RelaySessions.NOT_AVAILABLE)

    override suspend fun sendClipboard(to: RelayTarget): RelayOutcome = RelayOutcome.Failed(RelaySessions.NOT_AVAILABLE)

    override fun cancel(transferId: String): Boolean = false

    override suspend fun reveal(transferId: String): RevealResult = RevealResult.Failed(RelaySessions.NOT_AVAILABLE)

    override suspend fun setReceiveSettings(settings: RelaySettings): SettingsResult = SettingsResult.Failed(RelaySessions.NOT_AVAILABLE)
}
