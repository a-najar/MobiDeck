package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.session.ServerLogger
import dev.youdroid.mobideck.protocol.relay.RelayWire
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Shared plumbing of the v1.6 transfer engine (sender, receiver, endpoint).
//
// Threading: like the reference's single event loop, every piece of engine state is touched only on
// one SERIAL dispatcher ([RelayEnvironment.serial], `limitedParallelism(1)`); blocking file work runs
// in `withContext(io)` and comes back to it, so the engine interleaves only at suspension points —
// exactly where the reference `await`s. Entry points from other threads (sessions, the window) post
// onto it.

/** A user-facing description of a reason code (wire.ts `describeReason`). */
fun describeReason(reason: String): String = when (RelayWire.knownReason(reason)) {
    RelayWire.CANCELLED -> "Cancelled"
    RelayWire.PEER_GONE -> "The other computer went away"
    RelayWire.TOO_LARGE -> "Too large"
    RelayWire.NO_SPACE -> "Not enough disk space on the receiving computer"
    RelayWire.BAD_PATH -> "A file name was not allowed"
    RelayWire.HASH_MISMATCH -> "The data arrived damaged"
    RelayWire.DISABLED -> "Receiving is turned off on the other computer"
    RelayWire.EMPTY_CLIPBOARD -> "The clipboard is empty"
    RelayWire.UNSUPPORTED -> "Not supported on that computer"
    RelayWire.TIMEOUT -> "Timed out"
    else -> "Transfer failed"
}

/** A scheduled timer (deps.ts `Timer`). */
fun interface RelayTimer {
    fun cancel()
}

/** deps.ts `SetTimer`: runs [action] on the engine's serial dispatcher after [delayMs]. Tests use a manual one. */
fun interface RelayTimers {
    fun schedule(delayMs: Long, action: () -> Unit): RelayTimer
}

/** [RelayTimers] over coroutines. */
class CoroutineRelayTimers(private val scope: CoroutineScope, private val serial: CoroutineDispatcher) : RelayTimers {
    override fun schedule(delayMs: Long, action: () -> Unit): RelayTimer {
        val job: Job = scope.launch(serial) {
            delay(delayMs)
            action()
        }
        return RelayTimer { job.cancel() }
    }
}

/** A finished-transfer notification (deps.ts `RelayNotice`). Never carries clipboard text or file contents. */
data class RelayNotice(val title: String, val body: String)

fun interface RelayNotifier {
    fun notify(notice: RelayNotice)
}

/** Protocol values by default; tests shrink them. */
data class RelayTuning(
    val windowBytes: Int = RelayWire.SEND_WINDOW_BYTES,
    val chunkBytes: Int = RelayWire.MAX_PAYLOAD_BYTES,
    val progressEveryBytes: Int = RelayWire.PROGRESS_EVERY_BYTES,
    val resumeWindowMs: Long = RelayWire.RESUME_WINDOW_MS,
)

/** What a sender or receiver needs from its surroundings. */
class RelayEnvironment(
    /** Where engine state lives (one thread at a time). */
    val serial: CoroutineDispatcher,
    /** Where blocking file work runs. */
    val io: CoroutineDispatcher,
    val scope: CoroutineScope,
    val fs: RelayFs,
    val timers: RelayTimers,
    val logger: ServerLogger = ServerLogger.SILENT,
    val tuning: RelayTuning = RelayTuning(),
    /** Something a window would show changed (state, bytes). */
    val onChange: () -> Unit = {},
) {
    /** Runs [block] on the serial dispatcher. */
    fun post(block: suspend () -> Unit): Job = scope.launch(serial) { block() }
}

/** What a transfer needs from the phone connection it currently runs on (sender.ts `SendLink`). */
typealias SendLink = PhoneRelayLink
