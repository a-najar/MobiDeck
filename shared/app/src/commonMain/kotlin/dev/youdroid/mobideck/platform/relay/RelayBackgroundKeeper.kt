package dev.youdroid.mobideck.platform.relay

import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.domain.remote.RelayTransfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The relay's background policy where there is no foreground service (iOS). Routing runs while the
 * app is open. While any transfer runs, the keeper holds a [BackgroundTime] grant, so a transfer
 * that is under way when the user leaves the app can still finish.
 *
 * Winding down: once less than [cancelMarginMs] of background time is left, every running transfer
 * is cancelled and the grant is kept until the phone's outgoing queues are empty
 * ([ComputerRelay.queuedBytes] = 0, so the `xferCancel CANCELLED` frames are on the network) or the
 * deadline is near. What is guaranteed: the cancel is queued with that much time left to go out.
 * The sender's queue is small, so it hears it at once; the receiver hears it after the relay chunks
 * already queued ahead of it (up to `RelayRouter.MAX_RECEIVER_QUEUE_BYTES`), so on a link too slow
 * to drain that in the margin the receiver may still see the socket drop and pause instead.
 * [BackgroundTime.request]'s expiry callback cancels too, as a last resort (the app is suspended
 * right after it, so those cancels rarely go out).
 *
 * Threading: [start] on the relay's scope (the app's main thread), like `RelayHub`. The expiry
 * callback also comes on the main thread, so the grant and the relay are only touched there.
 */
class RelayBackgroundKeeper(
    private val relay: ComputerRelay,
    private val time: BackgroundTime,
    private val cancelMarginMs: Long = CANCEL_MARGIN_MS,
    private val pollMs: Long = POLL_MS,
) {
    private var grant: BackgroundTime.Grant? = null
    private var deadlineWatch: Job? = null

    /** Cancelled ahead of the deadline; the grant stays until the cancels have gone out. */
    private var windingDown = false
    private var scope: CoroutineScope? = null

    /** Follows [ComputerRelay.transfers] until [scope] ends. */
    fun start(scope: CoroutineScope): Job {
        this.scope = scope
        return relay.transfers
            .map { transfers -> transfers.any(RelayTransfer::isRunning) }
            .onEach(::onRunning)
            .launchIn(scope)
    }

    /** Not de-duplicated on purpose: a refused request is asked again on the next update. */
    private fun onRunning(running: Boolean) {
        if (windingDown) return
        if (running) hold() else release()
    }

    private fun hold() {
        if (grant != null) return
        grant = time.request(TASK_NAME, ::onExpired) ?: return
        deadlineWatch = scope?.launch { windDownBeforeDeadline() }
    }

    private fun release() {
        deadlineWatch?.cancel()
        deadlineWatch = null
        grant?.release()
        grant = null
    }

    private suspend fun windDownBeforeDeadline() {
        while (true) {
            val left = time.remainingMs()
            if (left != null && left <= cancelMarginMs) break
            delay(pollMs)
        }
        windingDown = true
        cancelRunning()
        val flushBudget = ((time.remainingMs() ?: cancelMarginMs) - DEADLINE_GUARD_MS).coerceAtLeast(0)
        withTimeoutOrNull(flushBudget) {
            while (relay.queuedBytes() > 0) delay(FLUSH_POLL_MS)
        }
        windingDown = false
        deadlineWatch = null // this coroutine: done, nothing to cancel
        release()
        // A transfer offered while winding down gets the same treatment under a fresh grant.
        onRunning(relay.transfers.value.any(RelayTransfer::isRunning))
    }

    private fun onExpired() {
        cancelRunning()
        windingDown = false
        release()
    }

    private fun cancelRunning() {
        relay.transfers.value.filter(RelayTransfer::isRunning).forEach { relay.cancelTransfer(it.id) }
    }

    companion object {
        /** iOS grants about 30 s: some 20 s to finish, 10 s to get the cancels out. */
        const val CANCEL_MARGIN_MS = 10_000L
        const val POLL_MS = 1_000L
        private const val FLUSH_POLL_MS = 100L

        /** Released this long before the OS deadline, so UIKit never has to expire the task. */
        private const val DEADLINE_GUARD_MS = 1_000L
        private const val TASK_NAME = "MobiDeck relay transfer"
    }
}

/** For `AppContainer(onRelayReady = …)` on a platform without a foreground service. */
fun keepRelayAliveInBackground(relay: ComputerRelay, scope: CoroutineScope, time: BackgroundTime): Job =
    RelayBackgroundKeeper(relay, time).start(scope)
