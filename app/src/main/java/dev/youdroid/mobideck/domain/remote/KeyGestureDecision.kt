package dev.youdroid.mobideck.domain.remote

/**
 * PROTOCOL.md v1.4 "Gestures": which gesture a finger made on a key, as a pure state machine.
 *
 * The UI feeds it finger events with their times ([GestureInput]) and, whenever [deadline] is not
 * null, a [GestureInput.Tick] at that time. Every step returns the next state and the gestures to
 * send — so the timing rules are testable without Compose, a clock or a coroutine:
 *
 * - **tap**: on release, immediately — unless the key advertises `double`, then only once the
 *   double-tap window ([GestureTiming.DOUBLE_TAP_MS]) has passed without a second press.
 * - **hold**: once the finger has been down [GestureTiming.HOLD_MS], while it is still down. The
 *   release then sends nothing. Keys without `hold` fire a tap however long they are held.
 * - **double**: a second press starting within the window after the first release fires at once
 *   (on the second press); its release sends nothing.
 * - A cancelled press (the finger slid off, or the pager took over the swipe) sends nothing.
 */
sealed interface KeyGestureState {
    /** No finger on the key, nothing pending. */
    data object Idle : KeyGestureState

    /** Finger down since [downAtMs]; nothing decided yet. */
    data class Pressed(val downAtMs: Long) : KeyGestureState

    /** The press already fired (hold / double); its release sends nothing. */
    data object Consumed : KeyGestureState

    /** Released at [upAtMs]; a tap unless a second press starts in time (keys with `double` only). */
    data class AwaitingSecondTap(val upAtMs: Long) : KeyGestureState
}

sealed interface GestureInput {
    val atMs: Long

    data class Down(override val atMs: Long) : GestureInput

    data class Up(override val atMs: Long) : GestureInput

    data class Cancel(override val atMs: Long) : GestureInput

    /** Time passed: deliver at (or after) [KeyGestureState.deadline]. */
    data class Tick(override val atMs: Long) : GestureInput
}

data class GestureStep(val state: KeyGestureState, val fired: List<KeyGesture> = emptyList())

/**
 * The gestures the phone may detect on [key]: what the key advertises, but only while the desktop
 * advertises the `gestures` feature (otherwise every press is a plain tap, as before v1.4).
 * Navigation keys (folder / back) never take gestures.
 */
fun RemoteKey.activeGestures(serverFeatures: Set<String>): Set<KeyGesture> =
    if (ServerFeatures.GESTURES !in serverFeatures || isNavigation) emptySet() else gestures - KeyGesture.Tap

/** When the UI must deliver a [GestureInput.Tick], or null when nothing is timed. */
fun KeyGestureState.deadline(supported: Set<KeyGesture>): Long? = when (this) {
    is KeyGestureState.Pressed -> if (KeyGesture.Hold in supported) downAtMs + GestureTiming.HOLD_MS else null
    is KeyGestureState.AwaitingSecondTap -> upAtMs + GestureTiming.DOUBLE_TAP_MS
    KeyGestureState.Idle, KeyGestureState.Consumed -> null
}

/** One step of the machine for a key that supports [supported] (tap is always implied). */
fun KeyGestureState.on(input: GestureInput, supported: Set<KeyGesture>): GestureStep = when (input) {
    is GestureInput.Down -> onDown(input.atMs)
    is GestureInput.Up -> onUp(input.atMs, supported)
    is GestureInput.Cancel -> onCancel()
    is GestureInput.Tick -> onTick(input.atMs, supported)
}

private fun KeyGestureState.onDown(atMs: Long): GestureStep = when (this) {
    is KeyGestureState.AwaitingSecondTap ->
        if (atMs - upAtMs < GestureTiming.DOUBLE_TAP_MS) {
            GestureStep(KeyGestureState.Consumed, listOf(KeyGesture.Double))
        } else {
            // The window closed before the tick arrived: the first press was a tap after all.
            GestureStep(KeyGestureState.Pressed(atMs), listOf(KeyGesture.Tap))
        }
    // A new finger while one is already down (multi-touch) changes nothing.
    is KeyGestureState.Pressed, KeyGestureState.Consumed -> GestureStep(this)
    KeyGestureState.Idle -> GestureStep(KeyGestureState.Pressed(atMs))
}

private fun KeyGestureState.onUp(atMs: Long, supported: Set<KeyGesture>): GestureStep = when (this) {
    is KeyGestureState.Pressed -> when {
        // Released at (or after) the hold time but before the tick was delivered: still a hold.
        KeyGesture.Hold in supported && atMs - downAtMs >= GestureTiming.HOLD_MS ->
            GestureStep(KeyGestureState.Idle, listOf(KeyGesture.Hold))
        KeyGesture.Double in supported -> GestureStep(KeyGestureState.AwaitingSecondTap(atMs))
        else -> GestureStep(KeyGestureState.Idle, listOf(KeyGesture.Tap))
    }
    KeyGestureState.Consumed -> GestureStep(KeyGestureState.Idle)
    is KeyGestureState.AwaitingSecondTap, KeyGestureState.Idle -> GestureStep(this)
}

private fun KeyGestureState.onCancel(): GestureStep = when (this) {
    is KeyGestureState.Pressed, KeyGestureState.Consumed -> GestureStep(KeyGestureState.Idle)
    // Nothing is down: a pending first tap still counts.
    is KeyGestureState.AwaitingSecondTap, KeyGestureState.Idle -> GestureStep(this)
}

private fun KeyGestureState.onTick(atMs: Long, supported: Set<KeyGesture>): GestureStep = when (this) {
    is KeyGestureState.Pressed ->
        if (KeyGesture.Hold in supported && atMs - downAtMs >= GestureTiming.HOLD_MS) {
            GestureStep(KeyGestureState.Consumed, listOf(KeyGesture.Hold))
        } else {
            GestureStep(this)
        }
    is KeyGestureState.AwaitingSecondTap ->
        if (atMs - upAtMs >= GestureTiming.DOUBLE_TAP_MS) GestureStep(KeyGestureState.Idle, listOf(KeyGesture.Tap)) else GestureStep(this)
    KeyGestureState.Idle, KeyGestureState.Consumed -> GestureStep(this)
}
