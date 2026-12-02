package dev.youdroid.mobideck.designsystem.foundation

import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * What the finger just felt. Modelled on a mechanical key deck: a crisp click when a key bottoms
 * out, a lighter click as it springs back, and a detent ladder on rotary/slider controls.
 */
enum class DeckHapticEvent {
    /** Key or button reaches the bottom of its travel. */
    KeyDown,

    /** Key springs back up (a mechanical switch clicks twice). */
    KeyUp,

    /** A slider crosses one detent. */
    Detent,

    /** A slider hits 0 % or 100 % — the hard stop. */
    Edge,

    /** Finger grabs a control (press-and-hold quick slide). */
    Grab,

    /** A setting changed — doubles as a preview of the chosen strength. */
    Toggle,

    /** v1.4: a key's press-and-hold fired (heavier than a click, while the finger is still down). */
    Hold,

    /** v1.4: a key's double-tap fired (two quick clicks). */
    DoubleTap,
}

/**
 * Haptics for Deck components; read through [LocalDeckHaptics]. Built by the platform's
 * [DeckHapticsFactory] (Android: Vibrator, iOS: UIKit feedback generators, desktop: none).
 */
fun interface DeckHaptics {
    fun perform(event: DeckHapticEvent)

    companion object {
        val None = DeckHaptics { }
    }
}

/**
 * Builds the platform's haptics for one strength. [create]'s intensity is 0..1 (0 = off);
 * releaseClick adds the lighter key-up click.
 */
fun interface DeckHapticsFactory {
    fun create(intensity: Float, releaseClick: Boolean): DeckHaptics

    companion object {
        val None = DeckHapticsFactory { _, _ -> DeckHaptics.None }
    }
}

/** This platform's haptics engine. Also usable outside a key, e.g. to preview a strength the moment it is picked. */
@Composable
expect fun rememberDeckHapticsFactory(): DeckHapticsFactory

/** Haptics at [intensity] (0..1, 0 = off); [releaseClick] adds the key-up click. */
@Composable
fun rememberDeckHaptics(intensity: Float, releaseClick: Boolean): DeckHaptics {
    val factory = rememberDeckHapticsFactory()
    return remember(factory, intensity, releaseClick) { factory.create(intensity, releaseClick) }
}

/** Off by default so previews, tests and the catalog stay silent. */
val LocalDeckHaptics = staticCompositionLocalOf { DeckHaptics.None }

/** Feels the press and the release of [source] — attach to any clickable's interaction source. */
@Composable
fun DeckPressHaptics(source: InteractionSource, enabled: Boolean = true) {
    val haptics = LocalDeckHaptics.current
    LaunchedEffect(source, haptics, enabled) {
        if (!enabled) return@LaunchedEffect
        source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> haptics.perform(DeckHapticEvent.KeyDown)
                is PressInteraction.Release -> haptics.perform(DeckHapticEvent.KeyUp)
                else -> Unit // a cancelled press (scroll/swipe) never "clicked"
            }
        }
    }
}

/** True when moving from [from] to [to] crosses a multiple of [detent]. */
fun crossesDetent(from: Float, to: Float, detent: Float): Boolean =
    detent > 0f && kotlin.math.floor(from / detent + EPSILON) != kotlin.math.floor(to / detent + EPSILON)

private const val EPSILON = 1e-4f
