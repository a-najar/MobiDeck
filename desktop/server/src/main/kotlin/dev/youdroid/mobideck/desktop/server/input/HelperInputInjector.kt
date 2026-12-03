package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.actions.ActionFailures
import dev.youdroid.mobideck.desktop.server.actions.HelperScripts
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Posts input events. [send] must write commands in call order (before it first suspends). */
interface InputBackend {
    /**
     * [gate] is asked under the backend's lock just before the line is written (and before a helper
     * is started): [SendGate.Refuse] answers [HelperReply.Refused] and sends nothing.
     */
    suspend fun send(command: InputCommand, gate: () -> SendGate = { SendGate.Send }): HelperReply

    fun close()
}

/** The real backend: one persistent helper process for [platform] (Mac or Windows). */
class HelperInputBackend(
    private val platform: Platform,
    spawner: HelperSpawner = SystemHelperSpawner,
    dryRun: Boolean = false,
) : InputBackend {
    private val helper = HelperProcess(helperSpawnSpec(platform, dryRun), spawner)

    override suspend fun send(command: InputCommand, gate: () -> SendGate): HelperReply = when (val encoded = InputCommands.encode(command, platform)) {
        is EncodedCommand.Line -> helper.send(encoded.line, gate)
        is EncodedCommand.Refused -> HelperReply.Error(encoded.message)
    }

    override fun close() = helper.close()
}

/**
 * The helper to start: the reference's constant JXA (macOS) / PowerShell (Windows) script.
 * With [dryRun] (`MD_INPUT_DRY_RUN=1`) it builds every event and does not post it.
 */
fun helperSpawnSpec(platform: Platform, dryRun: Boolean): SpawnSpec {
    val env = if (dryRun) mapOf("MD_INPUT_DRY_RUN" to "1") else emptyMap()
    return if (platform == Platform.Mac) {
        SpawnSpec("/usr/bin/osascript", listOf("-l", "JavaScript", "-e", HelperScripts.MAC_INPUT_HELPER_JXA), env)
    } else {
        SpawnSpec("powershell.exe", listOf("-NoProfile", "-NonInteractive", "-Command", HelperScripts.WINDOWS_INPUT_HELPER_PS), env)
    }
}

/**
 * v1.4 remote input over the helper process. Reference: `createRemoteInput` in
 * desktop-companion/src/remote-input/service.ts. The server gates on the advertised features; this
 * class keeps the settings switch as well ([setEnabled]), scales, orders and posts.
 *
 * - While switched off every event answers [REMOTE_INPUT_OFF]; letting go of a held button is
 *   always allowed. Switching off releases everything and closes the helper.
 * - Pointer and scroll deltas are scaled by the pointer speed; fractions carry to the next call.
 * - A button left down for [STUCK_BUTTON_RELEASE_MS] without its up is released, and
 *   [releaseAll] lets go of everything.
 * - At most one failure per [FAILURE_REPORT_INTERVAL_MS] goes back to the phone; the rest are
 *   dropped quietly (no error flood at 120 events/s).
 *
 * [backend] is null on unsupported platforms. [scope] runs the stuck-button timers and the
 * releases started by the non-suspending [releaseAll] / [close].
 */
class HelperInputInjector(
    private val backend: InputBackend?,
    private val scope: CoroutineScope,
    private val clock: Clock = SystemClock,
    responsibleApp: () -> String? = { null },
    /** settings.json `remoteInput.enabled`; the companion sets it at start and on every change. */
    enabled: Boolean = true,
    private val onAccessibilityBlocked: () -> Unit = {},
) : InputInjector {
    private val lock = Any()
    private val hint by lazy { ActionFailures.accessibilityHint(responsibleApp()) }
    @Volatile private var pointerSpeed = 1.0
    @Volatile private var enabled = enabled
    private val pointerRemainder = SubpixelAccumulator()
    private val scrollRemainder = SubpixelAccumulator()

    /** Buttons the phone holds down, with their stuck-button release timer. */
    private val held = mutableMapOf<PointerButton, Job>()
    private var lastFailureReportAt = Long.MIN_VALUE
    private var lastAccessibilityReportAt = Long.MIN_VALUE

    override fun setPointerSpeed(multiplier: Double) {
        pointerSpeed = multiplier
    }

    override fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
        if (enabled) return
        releaseAll()
        // A fresh helper (and restart budget) starts on the first event after switching on again.
        backend?.close()
    }

    override suspend fun pointer(dx: Double, dy: Double): InputOutcome {
        val (x, y) = pointerRemainder.take(dx * pointerSpeed, dy * pointerSpeed)
        if (x == 0L && y == 0L) return InputOutcome.OK
        return run(InputCommand.Move(x.toDouble(), y.toDouble()))
    }

    override suspend fun scroll(dx: Double, dy: Double): InputOutcome {
        val (x, y) = scrollRemainder.take(dx * pointerSpeed, dy * pointerSpeed)
        if (x == 0L && y == 0L) return InputOutcome.OK
        return run(InputCommand.Scroll(x.toDouble(), y.toDouble()))
    }

    override suspend fun click(button: PointerButton, state: ClickState): InputOutcome = when (state) {
        ClickState.Up -> release(button)
        ClickState.Down -> press(button)
        // A plain click while the same button is held (a drag) finishes the drag instead.
        ClickState.Click -> if (synchronized(lock) { button in held }) {
            release(button)
        } else {
            val down = run(InputCommand.Button(button, down = true))
            val up = run(InputCommand.Button(button, down = false))
            if (down.ok) up else down
        }
    }

    override suspend fun typeText(text: String): InputOutcome = run(InputCommand.Text(text))

    override suspend fun typeKey(key: String, modifiers: List<Modifier>): InputOutcome = run(InputCommand.Key(key, modifiers.distinct()))

    override fun releaseAll() {
        val buttons = synchronized(lock) { held.keys.toList() }
        // UNDISPATCHED: each release writes its line now, so it lands before any later event.
        buttons.forEach { button -> scope.launch(start = CoroutineStart.UNDISPATCHED) { release(button) } }
        pointerRemainder.reset()
        scrollRemainder.reset()
    }

    override fun close() {
        releaseAll()
        backend?.close()
    }

    private suspend fun press(button: PointerButton): InputOutcome {
        val alreadyDown = synchronized(lock) {
            val previous = held.remove(button)
            previous?.cancel()
            held[button] = scope.launch {
                delay(STUCK_BUTTON_RELEASE_MS)
                release(button)
            }
            previous != null
        }
        // Already down: only the safety timer restarts; a second `down` event would confuse apps.
        return if (alreadyDown) InputOutcome.OK else run(InputCommand.Button(button, down = true))
    }

    private suspend fun release(button: PointerButton): InputOutcome {
        val timer = synchronized(lock) { held.remove(button) } ?: return InputOutcome.OK
        // The stuck-button timer releases through here too; it must not cancel itself mid-send.
        if (timer != currentCoroutineContext()[Job]) timer.cancel()
        // Letting go is always allowed, also right after remote input was switched off.
        return run(InputCommand.Button(button, down = false), evenWhenOff = true)
    }

    /**
     * Sends (the line is written before the first suspension, so call order = event order) and maps
     * the reply. The switch is checked again by the backend under its lock ([gate]): an event that
     * passed the first check while [setEnabled] (false) ran is refused there and never starts a fresh
     * helper. On the JVM the two run on different threads; the reference is single-threaded.
     */
    private suspend fun run(command: InputCommand, evenWhenOff: Boolean = false): InputOutcome {
        if (!enabled && !evenWhenOff) return report(REMOTE_INPUT_OFF)
        val target = backend ?: return report(ReferenceCommandBuilder.UNSUPPORTED_PLATFORM)
        val whenOff = if (evenWhenOff) SendGate.OnlyToRunningHelper else SendGate.Refuse
        val reply = try {
            target.send(command) { if (enabled) SendGate.Send else whenOff }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return report(INPUT_FAILED)
        }
        return when (reply) {
            is HelperReply.Ok -> InputOutcome.OK
            HelperReply.AccessibilityBlocked -> accessibilityBlocked()
            is HelperReply.Error -> report(reply.message)
            HelperReply.Refused -> report(REMOTE_INPUT_OFF)
        }
    }

    private fun accessibilityBlocked(): InputOutcome {
        val now = clock.nowMillis()
        val notify = synchronized(lock) {
            (lastAccessibilityReportAt == Long.MIN_VALUE || now - lastAccessibilityReportAt >= FAILURE_REPORT_INTERVAL_MS)
                .also { if (it) lastAccessibilityReportAt = now }
        }
        if (notify) onAccessibilityBlocked()
        return report(hint)
    }

    private fun report(message: String): InputOutcome = synchronized(lock) {
        val now = clock.nowMillis()
        if (lastFailureReportAt != Long.MIN_VALUE && now - lastFailureReportAt < FAILURE_REPORT_INTERVAL_MS) return InputOutcome.OK
        lastFailureReportAt = now
        InputOutcome(ok = false, message = message)
    }

    companion object {
        /** A button held this long without its `up` is released (PROTOCOL.md v1.4). */
        const val STUCK_BUTTON_RELEASE_MS = 10_000L

        /** At most one failure per this interval goes back to the phone. */
        const val FAILURE_REPORT_INTERVAL_MS = 2_000L

        /** A backend that threw (service.ts `.then(toOutcome, () => report('Remote input failed'))`). */
        const val INPUT_FAILED = "Remote input failed"

        /** The injector for [platform]: the real helper (or its dry run), none on unsupported platforms. */
        fun create(
            platform: Platform,
            scope: CoroutineScope,
            dryRun: Boolean = false,
            responsibleApp: () -> String? = { null },
            onAccessibilityBlocked: () -> Unit = {},
            enabled: Boolean = true,
        ): HelperInputInjector {
            val backend = if (platform == Platform.Unsupported) null else HelperInputBackend(platform, dryRun = dryRun)
            return HelperInputInjector(backend, scope, SystemClock, responsibleApp, enabled, onAccessibilityBlocked)
        }
    }
}

/** Integer deltas out, fractional remainders carried to the next call (no drift at slow speeds). */
private class SubpixelAccumulator {
    private var remainderX = 0.0
    private var remainderY = 0.0

    @Synchronized
    fun take(dx: Double, dy: Double): Pair<Long, Long> {
        // Non-finite deltas (the server clamps, but never trust it here) would poison the remainder.
        remainderX += if (dx.isFinite()) dx else 0.0
        remainderY += if (dy.isFinite()) dy else 0.0
        val x = remainderX.toLong() // truncates towards zero, as Math.trunc
        val y = remainderY.toLong()
        remainderX -= x
        remainderY -= y
        return x to y
    }

    @Synchronized
    fun reset() {
        remainderX = 0.0
        remainderY = 0.0
    }
}
