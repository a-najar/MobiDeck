package dev.youdroid.mobideck.domain.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/**
 * The [DeckRemote] of whichever computer is active. Keys, strip, trackpad, webcam and profiles all
 * go through this, so they always act on the computer whose deck is showing; with no computer it
 * reads as idle and drops every intent.
 *
 * Its state flows read the active remote's value directly (no copy, no lag), so a switch is seen
 * by the very next `.value` read.
 */
internal class ActiveDeckRemote(private val active: StateFlow<ComputerSession?>) : DeckRemote {

    private val current: DeckRemote? get() = active.value?.remote

    override val state: StateFlow<ConnectionState> = follow(ConnectionState.Idle) { it.state }
    override val keyImages: StateFlow<Map<String, ByteArray>> = follow(emptyMap()) { it.keyImages }
    override val strip: StateFlow<TouchStrip?> = follow(null) { it.strip }
    override val serverFeatures: StateFlow<Set<String>> = follow(emptySet()) { it.serverFeatures }
    override val keyStates: StateFlow<Map<String, KeyStateOverride>> = follow(emptyMap()) { it.keyStates }
    override val profiles: StateFlow<DeckProfiles?> = follow(null) { it.profiles }
    override val cameraDemand: StateFlow<CameraDemand> = follow(CameraDemand.NONE) { it.cameraDemand }

    @OptIn(ExperimentalCoroutinesApi::class)
    override val pressResults: Flow<PressResult> = active.flatMapLatest { it?.remote?.pressResults ?: emptyFlow() }

    @OptIn(ExperimentalCoroutinesApi::class)
    override val showPageHints: Flow<ShowPageHint> = active.flatMapLatest { it?.remote?.showPageHints ?: emptyFlow() }

    /** The remote that was last told "streaming", so a switch can tell it to stop. */
    private var streamingTo: DeckRemote? = null
    private var streamingFacing = CameraFacing.Back

    /** Called by [ComputerConnections] on every switch. The old computer must not keep waiting for frames. */
    fun onSwitched(next: DeckRemote?) {
        val streaming = streamingTo ?: return
        if (streaming === next) return
        streaming.setCameraStreaming(false, streamingFacing)
        streamingTo = null
    }

    override fun setCameraStreaming(streaming: Boolean, facing: CameraFacing) {
        streamingFacing = facing
        if (streaming) {
            val target = current ?: return
            if (streamingTo != null && streamingTo !== target) streamingTo?.setCameraStreaming(false, facing)
            target.setCameraStreaming(true, facing)
            streamingTo = target
        } else {
            (streamingTo ?: current)?.setCameraStreaming(false, facing)
            streamingTo = null
        }
    }

    override fun sendCameraFrame(jpeg: ByteArray): Boolean = current?.sendCameraFrame(jpeg) ?: false

    override fun slide(id: String, value: Float) {
        current?.slide(id, value)
    }

    override fun connect(endpoint: DesktopEndpoint) {
        current?.connect(endpoint)
    }

    override fun pair(code: String) {
        current?.pair(code)
    }

    override fun press(keyId: String, gesture: KeyGesture) {
        current?.press(keyId, gesture)
    }

    override fun selectProfile(profileId: String) {
        current?.selectProfile(profileId)
    }

    override fun movePointer(dx: Float, dy: Float) {
        current?.movePointer(dx, dy)
    }

    override fun scroll(dx: Float, dy: Float) {
        current?.scroll(dx, dy)
    }

    override fun click(button: PointerButton, state: ClickState) {
        current?.click(button, state)
    }

    override fun typeText(text: String) {
        current?.typeText(text)
    }

    override fun typeKey(key: String, modifiers: Set<KeyModifier>) {
        current?.typeKey(key, modifiers)
    }

    override fun disconnect() {
        current?.disconnect()
    }

    private fun <T> follow(idle: T, pick: (DeckRemote) -> StateFlow<T>): StateFlow<T> = FollowingStateFlow(active, idle, pick)
}

/** A [StateFlow] whose value is always the active remote's (or [idle]); collecting follows switches. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class, ExperimentalCoroutinesApi::class)
private class FollowingStateFlow<T>(
    private val active: StateFlow<ComputerSession?>,
    private val idle: T,
    private val pick: (DeckRemote) -> StateFlow<T>,
) : StateFlow<T> {
    override val value: T
        get() {
            val remote = active.value?.remote ?: return idle
            return pick(remote).value
        }

    override val replayCache: List<T> get() = listOf(value)

    override suspend fun collect(collector: FlowCollector<T>): Nothing {
        active.flatMapLatest { session -> session?.remote?.let(pick) ?: flowOf(idle) }
            .distinctUntilChanged()
            .collect(collector)
        awaitCancellation() // the active-session flow never completes; this only satisfies the type
    }
}
