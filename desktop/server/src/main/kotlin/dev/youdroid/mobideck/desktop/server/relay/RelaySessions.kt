package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.protocol.relay.RelayMessage

// Phase 4 seam: the v1.6 relay endpoint (clipboard and files between computers, routed by the
// phone). Reference: desktop-companion/src/relay/service.ts (`RelayService`, `RelayLink`) and the
// relay parts of src/server.ts. Wire format: :shared:protocol `relay/` (RelayMessage, RelayCodec,
// Mdx1, RelayWire). The RELAY-ENDPOINT agent implements it; tests use the fakes in
// testFixtures RelayFakes.kt.
//
// Session rules the endpoint keeps (server.ts): a session becomes a link after `welcome` only when
// both sides have `relay`; messages are decoded with `RelayCodec.decode(type, data, RelayRole.Computer)`
// (BAD_MESSAGE with its reason otherwise) and need a link (FEATURE_DISABLED otherwise); `clipRequest`
// shares the press rate limit; MDX1 frames go to [RelaySessions.onFrame] only with a link, FF D8
// to the camera, anything else is dropped silently; a revoke / close detaches.

/** One phone connection that negotiated `relay` on both sides (service.ts `RelayLink`). */
interface PhoneRelayLink {
    val deviceId: String

    /** The phone's name (window only). */
    val deviceName: String

    /** Queues [message] for the phone; false once the connection is closing (nothing sent). */
    fun send(message: RelayMessage): Boolean

    /** Queues one binary MDX1 frame; false once the connection is closing (the chunk was not sent). */
    fun sendFrame(frame: ByteArray): Boolean
}

/** A key action's `to`: `"other"` = the only peer, else a serverId (compared lowercased). */
sealed interface RelayTarget {
    data object Other : RelayTarget

    data class Computer(val serverId: String) : RelayTarget

    companion object {
        const val OTHER = "other"

        fun of(to: String): RelayTarget = if (to == OTHER) Other else Computer(to.lowercase())
    }
}

/** A key press that sends to another computer (service.ts `RelayAction`). */
sealed interface RelayAction {
    val to: RelayTarget
    val toName: String?

    data class SendClipboard(override val to: RelayTarget, override val toName: String? = null) : RelayAction

    data class SendFiles(override val to: RelayTarget, override val toName: String? = null) : RelayAction
}

sealed interface RelayOutcome {
    /** [message] user-facing (e.g. "Choose what to send…"); [transferId] when a transfer started. */
    data class Ok(val message: String? = null, val transferId: String? = null) : RelayOutcome

    /** [message] user-facing; [reason] a `RelayWire` reason code when one applies. */
    data class Failed(val message: String, val reason: String? = null) : RelayOutcome
}

/** What the session layer hands the relay endpoint. Every member returns quickly; work runs on the endpoint's scope. */
interface RelaySessions {
    /** True when this computer advertises `relay` (an endpoint exists). */
    val available: Boolean

    fun attach(link: PhoneRelayLink)

    fun detach(link: PhoneRelayLink)

    /** A validated relay message from [link]. */
    fun onMessage(link: PhoneRelayLink, message: RelayMessage)

    /** A binary frame from [link] that starts with `MDX1`; anything not for an active incoming transfer is dropped. */
    fun onFrame(link: PhoneRelayLink, frame: ByteArray)

    /** A `sendClipboard` / `sendFiles` key press ([link]: the phone that pressed it, if it is a relay link). */
    suspend fun runAction(action: RelayAction, link: PhoneRelayLink?): RelayOutcome

    fun close()

    companion object {
        const val NOT_AVAILABLE = "Sending to other computers is not available here"
    }
}

/** Stand-in until the endpoint lands: `relay` not advertised, presses answer [RelaySessions.NOT_AVAILABLE]. */
object NoRelaySessions : RelaySessions {
    override val available: Boolean get() = false

    override fun attach(link: PhoneRelayLink) = Unit

    override fun detach(link: PhoneRelayLink) = Unit

    override fun onMessage(link: PhoneRelayLink, message: RelayMessage) = Unit

    override fun onFrame(link: PhoneRelayLink, frame: ByteArray) = Unit

    override suspend fun runAction(action: RelayAction, link: PhoneRelayLink?): RelayOutcome = RelayOutcome.Failed(RelaySessions.NOT_AVAILABLE)

    override fun close() = Unit
}
