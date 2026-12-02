package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.ui.platform.uptimeMillis
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.foundation.DeckHapticEvent
import dev.youdroid.mobideck.designsystem.foundation.DeckHaptics
import dev.youdroid.mobideck.designsystem.foundation.LocalDeckHaptics
import dev.youdroid.mobideck.domain.remote.GestureInput
import dev.youdroid.mobideck.domain.remote.GestureStep
import dev.youdroid.mobideck.domain.remote.KeyGesture
import dev.youdroid.mobideck.domain.remote.KeyGestureState
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.activeGestures
import dev.youdroid.mobideck.domain.remote.deadline
import dev.youdroid.mobideck.domain.remote.on

/** Builds a key's custom input for [dev.youdroid.mobideck.designsystem.component.DeckKey], or null for a plain click. */
internal typealias KeyInputFactory = (RemoteKey) -> ((MutableInteractionSource) -> Modifier)?

/**
 * v1.4 (T2) hold / double-tap on deck keys. Returns, per key, the input that replaces DeckKey's
 * plain click — or null when the key has no active gestures (no `gestures` feature from the
 * desktop, or the key advertises none), so those keys stay ordinary clickables with no added
 * latency. The timing rules live in the pure `KeyGestureState` machine (domain, JVM-tested).
 */
@Composable
internal fun rememberKeyGestureInput(
    serverFeatures: Set<String>,
    enabled: Boolean,
    onKeyPressed: (String) -> Unit,
    onKeyGesture: (String, KeyGesture) -> Unit,
): KeyInputFactory {
    val haptics = LocalDeckHaptics.current
    val press by rememberUpdatedState(onKeyPressed)
    val gesture by rememberUpdatedState(onKeyGesture)
    val labels = GestureLabels(stringResource(Res.string.remote_key_hold_action), stringResource(Res.string.remote_key_double_tap_action))
    return remember(serverFeatures, enabled, haptics, labels) {
        { key ->
            val supported = key.activeGestures(serverFeatures)
            if (supported.isEmpty()) {
                null
            } else {
                { source ->
                    Modifier.deckKeyGestures(key, supported, source, enabled, haptics, labels) { fired ->
                        if (fired == KeyGesture.Tap) press(key.id) else gesture(key.id, fired)
                    }
                }
            }
        }
    }
}

internal data class GestureLabels(val hold: String, val doubleTap: String)

/**
 * Detects tap / hold / double-tap on one key, emits press interactions into [source] (so DeckKey
 * keeps its travel, dim and click), adds a distinct haptic for hold and double-tap, and exposes
 * the gestures to accessibility services (click, long click, a "Double-tap" custom action) and
 * to D-pad / keyboard (Enter = tap).
 */
internal fun Modifier.deckKeyGestures(
    key: RemoteKey,
    supported: Set<KeyGesture>,
    source: MutableInteractionSource,
    enabled: Boolean,
    haptics: DeckHaptics,
    labels: GestureLabels,
    onGesture: (KeyGesture) -> Unit,
): Modifier = this
    .semantics {
        role = Role.Button
        if (!enabled) disabled()
        onClick(label = key.label.ifBlank { null }) {
            onGesture(KeyGesture.Tap)
            true
        }
        if (KeyGesture.Hold in supported) {
            onLongClick(label = labels.hold) {
                onGesture(KeyGesture.Hold)
                true
            }
        }
        if (KeyGesture.Double in supported) {
            customActions = listOf(
                CustomAccessibilityAction(labels.doubleTap) {
                    onGesture(KeyGesture.Double)
                    true
                },
            )
        }
    }
    .onKeyEvent { event ->
        val activate = event.key == Key.Enter || event.key == Key.NumPadEnter || event.key == Key.DirectionCenter || event.key == Key.Spacebar
        if (enabled && activate && event.type == KeyEventType.KeyUp) onGesture(KeyGesture.Tap)
        enabled && activate
    }
    .focusable(enabled, source)
    .pointerInput(key.id, supported, enabled) {
        if (enabled) detectKeyGestures(supported, source, haptics, onGesture)
    }

private suspend fun PointerInputScope.detectKeyGestures(
    supported: Set<KeyGesture>,
    source: MutableInteractionSource,
    haptics: DeckHaptics,
    onGesture: (KeyGesture) -> Unit,
) {
    var state: KeyGestureState = KeyGestureState.Idle
    var press: PressInteraction.Press? = null
    var pointer: PointerId? = null

    fun apply(step: GestureStep) {
        state = step.state
        for (fired in step.fired) {
            when (fired) {
                KeyGesture.Hold -> haptics.perform(DeckHapticEvent.Hold)
                KeyGesture.Double -> haptics.perform(DeckHapticEvent.DoubleTap)
                KeyGesture.Tap -> Unit // the press itself already clicked
            }
            onGesture(fired)
        }
    }

    fun endPress(cancelled: Boolean) {
        val current = press ?: return
        source.tryEmit(if (cancelled) PressInteraction.Cancel(current) else PressInteraction.Release(current))
        press = null
        pointer = null
    }

    try {
        awaitPointerEventScope {
            while (true) {
                val deadline = state.deadline(supported)
                val event = if (deadline == null) {
                    awaitPointerEvent()
                } else {
                    withTimeoutOrNull((deadline - uptimeMillis()).coerceAtLeast(0L)) { awaitPointerEvent() }
                }
                if (event == null) {
                    apply(state.on(GestureInput.Tick(deadline ?: uptimeMillis()), supported))
                    continue
                }
                val change: PointerInputChange = event.changes.firstOrNull { pointer == null || it.id == pointer } ?: continue
                when {
                    change.changedToDown() && press == null -> {
                        pointer = change.id
                        val started = PressInteraction.Press(change.position)
                        press = started
                        source.tryEmit(started)
                        apply(state.on(GestureInput.Down(change.uptimeMillis), supported))
                    }
                    change.changedToUp() && change.id == pointer -> {
                        apply(state.on(GestureInput.Up(change.uptimeMillis), supported))
                        endPress(cancelled = false)
                        change.consume()
                    }
                    change.pressed && change.id == pointer -> {
                        // Slid off the key, or a parent (the page swipe) took the gesture over.
                        val left = change.isOutOfBounds(size, extendedTouchPadding)
                        val taken = left || awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == pointer && it.isConsumed }
                        if (taken) {
                            apply(state.on(GestureInput.Cancel(change.uptimeMillis), supported))
                            endPress(cancelled = true)
                        }
                    }
                }
            }
        }
    } finally {
        // Leaving composition (page change, disconnect) mid-wait: a pending first tap still counts.
        if (state is KeyGestureState.AwaitingSecondTap) onGesture(KeyGesture.Tap)
        endPress(cancelled = true)
    }
}
