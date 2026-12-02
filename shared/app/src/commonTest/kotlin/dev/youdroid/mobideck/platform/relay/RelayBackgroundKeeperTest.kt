package dev.youdroid.mobideck.platform.relay

import dev.youdroid.mobideck.domain.remote.ClipboardRequest
import dev.youdroid.mobideck.domain.remote.ComputerRelay
import dev.youdroid.mobideck.domain.remote.RelayTransfer
import dev.youdroid.mobideck.domain.remote.TransferLabel
import dev.youdroid.mobideck.domain.remote.TransferPhase
import dev.youdroid.mobideck.domain.remote.TransferPurpose
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class RelayBackgroundKeeperTest {

    private val relay = FakeRelay()
    private val time = FakeBackgroundTime()

    private fun runKeeper(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        time.now = { testScheduler.currentTime }
        keepRelayAliveInBackground(relay, backgroundScope, time)
        block()
    }

    @Test
    fun `asks for no time while nothing runs`() = runKeeper {
        relay.transfers.value = listOf(transfer("done", TransferPhase.Done))
        assertEquals(0, time.requests)
    }

    @Test
    fun `holds one grant while transfers run and releases it when they finish`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Offered))
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending, received = 10))
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending), transfer("b", TransferPhase.Paused))
        assertEquals(1, time.requests)
        assertEquals(1, time.held)

        relay.transfers.value = listOf(transfer("a", TransferPhase.Done), transfer("b", TransferPhase.Failed))
        assertEquals(0, time.held)
    }

    @Test
    fun `a new transfer after the last one finished gets a new grant`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending))
        relay.transfers.value = listOf(transfer("a", TransferPhase.Done))
        relay.transfers.value = listOf(transfer("b", TransferPhase.Verifying), transfer("a", TransferPhase.Done))
        assertEquals(2, time.requests)
        assertEquals(1, time.held)
    }

    @Test
    fun `on expiry every running transfer is cancelled and the grant ends`() = runKeeper {
        relay.transfers.value = listOf(
            transfer("a", TransferPhase.Sending),
            transfer("b", TransferPhase.Paused),
            transfer("old", TransferPhase.Done),
        )
        time.expire()
        assertEquals(listOf("a", "b"), relay.cancelled)
        assertEquals(0, time.held)
        assertTrue(relay.transfers.value.none(RelayTransfer::isRunning))
    }

    @Test
    fun `a refused request is asked again on the next update`() = runKeeper {
        time.refuse = true
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending, received = 1))
        assertEquals(0, time.held)

        time.refuse = false
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending, received = 2))
        assertEquals(2, time.requests)
        assertEquals(1, time.held)
    }

    @Test
    fun `in the foreground nothing is cancelled however long a transfer runs`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending))
        advanceTimeBy(10 * 60_000L)
        assertEquals(emptyList(), relay.cancelled)
        assertEquals(1, time.held)
    }

    @Test
    fun `running transfers are cancelled ahead of the deadline - not at it`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending), transfer("b", TransferPhase.Paused))
        time.enterBackground(remainingMs = 30_000)

        advanceTimeBy(30_000 - RelayBackgroundKeeper.CANCEL_MARGIN_MS - 2 * RelayBackgroundKeeper.POLL_MS)
        assertEquals(emptyList(), relay.cancelled)

        advanceTimeBy(2 * RelayBackgroundKeeper.POLL_MS)
        runCurrent()
        assertEquals(listOf("a", "b"), relay.cancelled)
        assertTrue(time.remaining()!! >= RelayBackgroundKeeper.CANCEL_MARGIN_MS - RelayBackgroundKeeper.POLL_MS)
        assertEquals(0, time.expired) // UIKit never had to step in
    }

    @Test
    fun `the grant is kept until the cancels have left the phone`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending))
        relay.queued = 4_000_000 // chunks still waiting for the receiver
        time.enterBackground(remainingMs = RelayBackgroundKeeper.CANCEL_MARGIN_MS)
        nextPoll()
        assertEquals(listOf("a"), relay.cancelled)
        assertEquals(1, time.held) // not released by the "nothing runs" update

        advanceTimeBy(3_000)
        assertEquals(1, time.held)

        relay.queued = 0
        advanceTimeBy(200)
        assertEquals(0, time.held)
        assertEquals(0, time.expired)
    }

    @Test
    fun `a queue that never drains still releases the grant before the deadline`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending))
        relay.queued = Long.MAX_VALUE
        time.enterBackground(remainingMs = RelayBackgroundKeeper.CANCEL_MARGIN_MS)
        advanceTimeBy(RelayBackgroundKeeper.CANCEL_MARGIN_MS - 500)
        assertEquals(0, time.held)
        assertEquals(0, time.expired)
    }

    @Test
    fun `a transfer that starts with the deadline already close is cancelled under a new grant`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending))
        relay.queued = 1
        time.enterBackground(remainingMs = 5_000)
        nextPoll()
        relay.transfers.value = relay.transfers.value + transfer("late", TransferPhase.Offered) // while winding down
        relay.queued = 0
        advanceTimeBy(200)
        assertEquals(listOf("a", "late"), relay.cancelled)
        assertEquals(0, time.held)
    }

    @Test
    fun `releasing twice ends the grant once`() = runKeeper {
        relay.transfers.value = listOf(transfer("a", TransferPhase.Sending))
        time.expire() // keeper cancels and releases; the platform also ends it after the handler
        relay.transfers.value = emptyList()
        assertEquals(1, time.ended)
    }

    /** The keeper looks at the remaining time once per poll. */
    private fun TestScope.nextPoll() {
        advanceTimeBy(RelayBackgroundKeeper.POLL_MS)
        runCurrent()
    }

    private fun transfer(id: String, phase: TransferPhase, received: Long = 0) = RelayTransfer(
        id = id,
        purpose = TransferPurpose.Files,
        label = TransferLabel.File("report.pdf"),
        fromName = "Studio Mac",
        toName = "Gaming PC",
        totalBytes = 100,
        receivedBytes = received,
        phase = phase,
    )

    /** Cancelling marks the transfer Cancelled, as `RelayRouter` does. */
    private class FakeRelay : ComputerRelay {
        override val transfers = MutableStateFlow<List<RelayTransfer>>(emptyList())
        override val clipboardRequests: StateFlow<List<ClipboardRequest>> = MutableStateFlow(emptyList())
        val cancelled = mutableListOf<String>()
        var queued = 0L

        override fun queuedBytes(): Long = queued

        override fun requestClipboard(fromServerId: String, toServerId: String) = Unit

        override fun cancelTransfer(transferId: String) {
            cancelled += transferId
            transfers.value = transfers.value.map { if (it.id == transferId) it.copy(phase = TransferPhase.Cancelled) else it }
        }
    }

    /** Mirrors UIKit: the platform ends the task right after the expiration handler. */
    private class FakeBackgroundTime : BackgroundTime {
        var refuse = false
        var requests = 0
        var ended = 0
        var expired = 0
        var now: () -> Long = { 0L }
        private var deadlineAtMs: Long? = null

        fun enterBackground(remainingMs: Long) {
            deadlineAtMs = now() + remainingMs
        }

        override fun remainingMs(): Long? = deadlineAtMs?.let { (it - now()).coerceAtLeast(0) }

        fun remaining() = remainingMs()
        private val active = mutableListOf<Pair<() -> Unit, BackgroundTime.Grant>>()
        val held: Int get() = active.size

        override fun request(name: String, onExpired: () -> Unit): BackgroundTime.Grant? {
            requests++
            if (refuse) return null
            lateinit var grant: BackgroundTime.Grant
            var done = false
            grant = BackgroundTime.Grant {
                if (!done) {
                    done = true
                    ended++
                    active.removeAll { it.second === grant }
                }
            }
            active += onExpired to grant
            return grant
        }

        fun expire() {
            active.toList().forEach { (onExpired, grant) ->
                expired++
                onExpired()
                grant.release()
            }
        }
    }
}
