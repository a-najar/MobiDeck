package dev.youdroid.mobideck.desktop.server.live

import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * v1.4 live keys + toggles + meeting state. Port of `LiveKeyService` in
 * desktop-companion/src/live/service.ts; writes overrides to a `keystate.KeyStateHub`.
 *
 * Contract (as in the reference):
 * - [setProfile] gets every applied profile (also on start); the service starts / stops exactly the
 *   readers the profile's `live` / `toggle` keys need — nothing else is ever polled.
 * - Readers run only while at least one [hold] is active (`"phones"` while a phone is connected,
 *   `"window"` while the editor previews), so an idle companion polls nothing.
 * - Each live key refreshes on its own timer ([LiveTimer]; `live.intervalMs`, else
 *   [DEFAULT_INTERVAL_MS]); a tick waits for its reader, so a slow reader never piles up.
 * - [pressToggle] is called by the sessions for a tap on a `toggle` key (replacing today's
 *   FEATURE_DISABLED answer); it flips the state and pushes `{ id, on }`.
 * - An override is pushed only when it changed; every override this service wrote is cleared when
 *   the readers stop or the key leaves the profile.
 */
interface LiveKeyService {
    fun setProfile(config: ProfileConfig)

    /** Readers run while at least one holder is active. */
    fun hold(reason: String, active: Boolean)

    suspend fun pressToggle(key: ConfigKey): PressOutcome

    fun close()

    companion object {
        /** live/service.ts `DEFAULT_LIVE_INTERVAL_MS`. */
        val DEFAULT_INTERVAL_MS: Map<LiveSourceId, Long> = mapOf(
            LiveSourceId.Cpu to 2_000L,
            LiveSourceId.Memory to 5_000L,
            LiveSourceId.Battery to 30_000L,
            LiveSourceId.Clock to 1_000L,
            LiveSourceId.NowPlaying to 3_000L,
            LiveSourceId.UnreadMail to 30_000L,
        )
        const val TOGGLE_POLL_MS = 2_000L

        /** Second look after a press: apps (Zoom, macOS) take a moment to apply it. */
        const val TOGGLE_RECHECK_MS = 700L

        const val HOLD_PHONES = "phones"
        const val HOLD_WINDOW = "window"
    }
}

data class PressOutcome(val ok: Boolean, val message: String? = null) {
    companion object {
        val OK = PressOutcome(ok = true)
    }
}

/**
 * The scheduler's time edge (live/service.ts `LiveTimer`): runs [task] once after [delayMs]. The
 * real one is a coroutine `delay` on the service's scope; tests use `fakes.ManualLiveTimer`
 * (advanced by hand, never sleeps).
 */
fun interface LiveTimer {
    fun schedule(delayMs: Long, task: () -> Unit): Cancellable
}

fun interface Cancellable {
    fun cancel()
}

/** Stand-in until KEYSTATE-LIVE lands: no live keys, toggles answer "not available". */
object NoLiveKeys : LiveKeyService {
    override fun setProfile(config: ProfileConfig) = Unit

    override fun hold(reason: String, active: Boolean) = Unit

    override suspend fun pressToggle(key: ConfigKey) = PressOutcome(ok = false, message = "Toggle keys are not available on this computer yet")

    override fun close() = Unit
}

/** The real [LiveTimer]: a coroutine `delay` on [scope]; cancelling the handle cancels the task. */
class CoroutineLiveTimer(private val scope: CoroutineScope) : LiveTimer {
    override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
        val job = scope.launch {
            delay(delayMs)
            task()
        }
        return Cancellable { job.cancel() }
    }
}
