package dev.youdroid.mobideck.domain.remote

import kotlinx.coroutines.flow.StateFlow

/*
 * v1.6 relay (protocol/v1.6-plan.md): the phone routes clipboard and file transfers between the
 * computers it is connected to. It forwards messages and data, and never stores relayed data.
 */

/**
 * One binary WebSocket frame, handed from one connection to another without copying. The router
 * reads only the 32-byte header through [get]; the bytes go out again as the same object.
 */
interface RelayFrame {
    val size: Int
    operator fun get(index: Int): Byte
}

/** Receives a connection's relay traffic, in arrival order, on the connection's (single) thread. */
interface RelayListener {
    /** A relay JSON message (`xferOffer`, `xferAccept`, … ) from a desktop that advertises `relay`. */
    fun onRelayText(json: String)

    /** A binary frame that starts with `MDX1`, from a desktop that advertises `relay`. */
    fun onRelayFrame(frame: RelayFrame)
}

/** The relay side of one computer connection. Sends are dropped (false) unless connected with `relay`. */
interface RelayLink {
    fun setRelayListener(listener: RelayListener?)
    fun sendRelayText(json: String): Boolean
    fun sendRelayFrame(frame: RelayFrame): Boolean

    /** Bytes waiting in this connection's outgoing socket queue. */
    val queuedBytes: Long
}

/** What the clipboard panel and transfer UI can see and do. Computers are named by server id. */
interface ComputerRelay {
    /** Running transfers first, then recently finished ones (newest first). */
    val transfers: StateFlow<List<RelayTransfer>>

    /** Clipboard requests the user made, newest first. */
    val clipboardRequests: StateFlow<List<ClipboardRequest>>

    /** "Copy from [fromServerId] → paste on [toServerId]": asks the first computer to send its clipboard. */
    fun requestClipboard(fromServerId: String, toServerId: String)

    /** The user cancelled: both computers get `xferCancel CANCELLED`. */
    fun cancelTransfer(transferId: String)

    /**
     * Bytes accepted for the connected computers but not yet handed to the network, summed over
     * every computer (relay chunks and everything else). 0 once a cancel has actually gone out.
     */
    fun queuedBytes(): Long
}

enum class TransferPurpose { Files, Clipboard }

/** Where a transfer is. [Paused] = a computer dropped; the phone waits up to 10 minutes for it. */
enum class TransferPhase { Offered, Sending, Paused, Verifying, Done, Failed, Cancelled }

/** What a transfer carries, for display only: one file's name, a count, or the clipboard. */
sealed interface TransferLabel {
    data class File(val name: String) : TransferLabel
    data class Files(val count: Int) : TransferLabel
    data object Clipboard : TransferLabel
}

data class RelayTransfer(
    val id: String,
    val purpose: TransferPurpose,
    val label: TransferLabel,
    val fromName: String,
    val toName: String,
    val totalBytes: Long,
    val receivedBytes: Long,
    val phase: TransferPhase,
    /** The protocol reason code when [phase] is Failed or Cancelled. */
    val reason: String? = null,
) {
    val isRunning: Boolean
        get() = phase == TransferPhase.Offered || phase == TransferPhase.Sending ||
            phase == TransferPhase.Paused || phase == TransferPhase.Verifying

    /** 0..1; an empty transfer counts as complete once it is done. */
    val progress: Float
        get() = when {
            totalBytes > 0 -> (receivedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
            phase == TransferPhase.Done -> 1f
            else -> 0f
        }
}

sealed interface ClipboardStatus {
    data object Sending : ClipboardStatus
    data object Pasted : ClipboardStatus

    /** [reason] is a [RelayReasons] code; [byName] is the computer that refused, when known. */
    data class Failed(val reason: String, val byName: String?) : ClipboardStatus
}

data class ClipboardRequest(
    val requestId: String,
    val fromServerId: String,
    val toServerId: String,
    val fromName: String,
    val toName: String,
    val status: ClipboardStatus,
)

/** `xferCancel` reason codes (protocol/v1.6-plan.md). */
object RelayReasons {
    const val CANCELLED = "CANCELLED"
    const val PEER_GONE = "PEER_GONE"
    const val TOO_LARGE = "TOO_LARGE"
    const val NO_SPACE = "NO_SPACE"
    const val BAD_PATH = "BAD_PATH"
    const val HASH_MISMATCH = "HASH_MISMATCH"
    const val DISABLED = "DISABLED"
    const val EMPTY_CLIPBOARD = "EMPTY_CLIPBOARD"
    const val UNSUPPORTED = "UNSUPPORTED"
    const val TIMEOUT = "TIMEOUT"
    const val ERROR = "ERROR"
}
