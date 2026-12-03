package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.desktop.server.fakes.RecordingPhoneRelayLink
import dev.youdroid.mobideck.protocol.relay.RelayMessage
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

// Test support for the relay engine (desktop-companion/src/testing/relay-fakes.ts + clipboard-fakes.ts
// `manualTimers` / `until`). Nothing here touches ~/Downloads, the real clipboard or notifications.

/** Timers that fire only when the test says so (clipboard-fakes.ts `manualTimers`). */
class ManualTimers : RelayTimers {
    private val pending = Collections.synchronizedList(mutableListOf<() -> Unit>())

    override fun schedule(delayMs: Long, action: () -> Unit): RelayTimer {
        pending += action
        return RelayTimer { pending.remove(action) }
    }

    val count: Int get() = pending.size

    /** Runs every pending timer (on the caller's thread: tests call it on the serial dispatcher). */
    fun fire() {
        val due = synchronized(pending) { pending.toList().also { pending.clear() } }
        due.forEach { it() }
    }
}

class RecordingNotifier : RelayNotifier {
    val notices: MutableList<RelayNotice> = Collections.synchronizedList(mutableListOf())

    override fun notify(notice: RelayNotice) {
        notices += notice
    }
}

/** A serial dispatcher and scope, as the endpoint has; tests run their body on [serial]. */
class RelayTestRig {
    val serial: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val timers = ManualTimers()
    private val dirs = mutableListOf<Path>()

    fun env(tuning: RelayTuning = RelayTuning(), fs: RelayFs = NioRelayFs, onChange: () -> Unit = {}) =
        RelayEnvironment(serial, Dispatchers.IO, scope, fs, timers, tuning = tuning, onChange = onChange)

    fun tempDir(prefix: String = "mobideck-relay-"): Path = Files.createTempDirectory(prefix).also { dirs.add(it) }

    /** Runs [block] on the serial dispatcher (where engine state lives), then cleans up. */
    fun run(block: suspend RelayTestRig.() -> Unit) {
        try {
            runBlocking(serial) { block() }
        } finally {
            scope.cancel()
            dirs.forEach { it.toFile().deleteRecursively() }
        }
    }
}

/** Polls [condition] until true (relay-fakes.ts `until`). */
suspend fun until(timeoutMs: Long = 5_000, what: String = "condition", condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
        if (System.currentTimeMillis() > deadline) throw AssertionError("timed out waiting for $what")
        delay(2)
    }
}

/** Lets queued serial work run (clipboard-fakes.ts `settle`). */
suspend fun settle() {
    repeat(20) { yield() }
    delay(20)
    repeat(20) { yield() }
}

inline fun <reified T : RelayMessage> RecordingPhoneRelayLink.ofType(): List<T> = synchronized(sent) { sent.filterIsInstance<T>() }

inline fun <reified T : RelayMessage> RecordingPhoneRelayLink.last(): T? = ofType<T>().lastOrNull()

/** Deterministic test bytes. */
fun bytes(size: Int, seed: Int, step: Int = 7): ByteArray = ByteArray(size) { ((it * step + seed) and 0xff).toByte() }

fun sha(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

const val MiB = 1024 * 1024
