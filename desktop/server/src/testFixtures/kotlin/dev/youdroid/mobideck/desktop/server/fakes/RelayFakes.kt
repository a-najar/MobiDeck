package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.files.DownloadsFolder
import dev.youdroid.mobideck.desktop.server.files.FilePicker
import dev.youdroid.mobideck.desktop.server.files.PickRequest
import dev.youdroid.mobideck.desktop.server.files.Reveal
import dev.youdroid.mobideck.desktop.server.files.RevealResult
import dev.youdroid.mobideck.desktop.server.relay.PeerView
import dev.youdroid.mobideck.desktop.server.relay.PhoneRelayLink
import dev.youdroid.mobideck.desktop.server.relay.RelayAction
import dev.youdroid.mobideck.desktop.server.relay.RelayApi
import dev.youdroid.mobideck.desktop.server.relay.RelayOutcome
import dev.youdroid.mobideck.desktop.server.relay.RelaySessions
import dev.youdroid.mobideck.desktop.server.relay.RelayTarget
import dev.youdroid.mobideck.desktop.server.relay.TransferView
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import java.nio.file.Path
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow

// Phase 4 RELAY-ENDPOINT owns this file.

/** A phone link that records what the endpoint sends it; [open] false = the connection is closing. */
class RecordingPhoneRelayLink(
    override val deviceId: String = "11111111-1111-4111-8111-111111111111",
    override val deviceName: String = "Pixel",
) : PhoneRelayLink {
    val sent: MutableList<RelayMessage> = Collections.synchronizedList(mutableListOf())
    val frames: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())

    @Volatile var open: Boolean = true

    override fun send(message: RelayMessage): Boolean {
        if (!open) return false
        sent += message
        return true
    }

    override fun sendFrame(frame: ByteArray): Boolean {
        if (!open) return false
        frames += frame
        return true
    }
}

/** A [RelaySessions] that records what the session layer hands it; [answer] for presses. */
class RecordingRelaySessions(override val available: Boolean = true) : RelaySessions {
    sealed interface Event {
        data class Attached(val link: PhoneRelayLink) : Event
        data class Detached(val link: PhoneRelayLink) : Event
        data class Message(val link: PhoneRelayLink, val message: RelayMessage) : Event
        data class Frame(val link: PhoneRelayLink, val size: Int) : Event
        data class Action(val action: RelayAction, val link: PhoneRelayLink?) : Event
        data object Closed : Event
    }

    val events: MutableList<Event> = Collections.synchronizedList(mutableListOf())

    @Volatile var answer: RelayOutcome = RelayOutcome.Ok()

    override fun attach(link: PhoneRelayLink) {
        events += Event.Attached(link)
    }

    override fun detach(link: PhoneRelayLink) {
        events += Event.Detached(link)
    }

    override fun onMessage(link: PhoneRelayLink, message: RelayMessage) {
        events += Event.Message(link, message)
    }

    override fun onFrame(link: PhoneRelayLink, frame: ByteArray) {
        events += Event.Frame(link, frame.size)
    }

    override suspend fun runAction(action: RelayAction, link: PhoneRelayLink?): RelayOutcome {
        events += Event.Action(action, link)
        return answer
    }

    override fun close() {
        events += Event.Closed
    }
}

/** A window-side [RelayApi] with settable state; records sends, cancels, reveals and saves. */
class FakeRelayApi(
    peers: List<PeerView> = emptyList(),
    transfers: List<TransferView> = emptyList(),
    receive: RelaySettings = RelaySettings(),
) : RelayApi {
    override val peers = MutableStateFlow(peers)
    override val transfers = MutableStateFlow(transfers)
    override val receiveSettings = MutableStateFlow(receive)

    val sentPaths: MutableList<Pair<List<Path>, RelayTarget>> = Collections.synchronizedList(mutableListOf())
    val sentClipboards: MutableList<RelayTarget> = Collections.synchronizedList(mutableListOf())
    val cancelled: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val revealed: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Volatile var sendAnswer: RelayOutcome = RelayOutcome.Ok()

    @Volatile var revealAnswer: RevealResult = RevealResult.Revealed

    @Volatile var saveAnswer: SettingsResult = SettingsResult.Saved

    override suspend fun sendPaths(paths: List<Path>, to: RelayTarget): RelayOutcome {
        sentPaths += paths to to
        return sendAnswer
    }

    override suspend fun sendClipboard(to: RelayTarget): RelayOutcome {
        sentClipboards += to
        return sendAnswer
    }

    override fun cancel(transferId: String): Boolean {
        cancelled += transferId
        return transfers.value.any { it.id == transferId && !it.state.isFinished }
    }

    override suspend fun reveal(transferId: String): RevealResult {
        revealed += transferId
        return revealAnswer
    }

    override suspend fun setReceiveSettings(settings: RelaySettings): SettingsResult {
        val answer = saveAnswer
        if (answer == SettingsResult.Saved) receiveSettings.value = settings
        return answer
    }
    /** Where files go without `relay.downloadDir`. */
    @Volatile var defaultFolder: String = "/Users/me/Downloads/MobiDeck"

    @Volatile var refreshes: Int = 0

    override fun downloadFolder(settings: RelaySettings): String = settings.downloadDir ?: defaultFolder

    override suspend fun refresh() {
        refreshes++
    }
}

/** A picker that answers from a script (null = the user cancelled) and records the requests. */
class ScriptedFilePicker(vararg answers: List<Path>?) : FilePicker {
    private val queue = ArrayDeque(answers.toList())
    val requests: MutableList<PickRequest> = Collections.synchronizedList(mutableListOf())

    override suspend fun pick(request: PickRequest): List<Path>? {
        requests += request
        return synchronized(queue) { queue.removeFirstOrNull() }
    }
}

/** Downloads in a temp folder ([root]) with a settable amount of free space. */
class TempDownloadsFolder(val root: Path, @Volatile var free: Long = Long.MAX_VALUE / 4) : DownloadsFolder {
    override fun folder(settings: RelaySettings): Path = settings.downloadDir?.let { Path.of(it) } ?: root

    override fun freeBytes(path: Path): Long = free
}

/** Records reveals; never opens Finder or Explorer. */
class RecordingReveal(@Volatile var answer: RevealResult = RevealResult.Revealed) : Reveal {
    val revealed: MutableList<Path> = Collections.synchronizedList(mutableListOf())

    override fun reveal(path: Path): RevealResult {
        revealed.add(path)
        return answer
    }
}
