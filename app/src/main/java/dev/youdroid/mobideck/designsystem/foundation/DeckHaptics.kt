package dev.youdroid.mobideck.designsystem.foundation

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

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

/** Haptics for Deck components; read through [LocalDeckHaptics]. */
fun interface DeckHaptics {
    fun perform(event: DeckHapticEvent)

    companion object {
        val None = DeckHaptics { }
    }
}

/** Off by default so previews, tests and the catalog stay silent. */
val LocalDeckHaptics = staticCompositionLocalOf { DeckHaptics.None }

/**
 * Vibrator-backed haptics. [intensity] 0..1 (0 = off); [releaseClick] adds the key-up click.
 *
 * Uses the richest API the phone has: composition primitives (crisp, scalable, API 30+),
 * predefined click/tick effects (API 29), amplitude one-shots (API 26), plain pulses before that.
 */
@Composable
fun rememberDeckHaptics(intensity: Float, releaseClick: Boolean): DeckHaptics {
    val context = LocalContext.current
    return remember(context, intensity, releaseClick) { deckHaptics(context, intensity, releaseClick) }
}

/** Non-composable form, e.g. to preview a strength the moment the user picks it. */
fun deckHaptics(context: Context, intensity: Float, releaseClick: Boolean): DeckHaptics =
    if (intensity <= 0f) DeckHaptics.None else VibratorDeckHaptics(context.vibrator(), intensity.coerceIn(0f, 1f), releaseClick)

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

private fun Context.vibrator(): Vibrator? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }?.takeIf { it.hasVibrator() }

private class VibratorDeckHaptics(
    private val vibrator: Vibrator?,
    private val intensity: Float,
    private val releaseClick: Boolean,
) : DeckHaptics {

    private val primitives = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator != null &&
        vibrator.areAllPrimitivesSupported(
            VibrationEffect.Composition.PRIMITIVE_CLICK,
            VibrationEffect.Composition.PRIMITIVE_TICK,
        )

    override fun perform(event: DeckHapticEvent) {
        val vibrator = vibrator ?: return
        if (event == DeckHapticEvent.KeyUp && !releaseClick) return
        val effect = effectFor(event) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(legacyMillis(event))
        }
    }

    private fun effectFor(event: DeckHapticEvent): VibrationEffect? = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O -> null
        primitives && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> composed(event)
        // Two pulses, so a double-tap never feels like one long press.
        event == DeckHapticEvent.DoubleTap && vibrator?.hasAmplitudeControl() == true -> {
            val amplitude = amplitudeFor(event)
            VibrationEffect.createWaveform(
                longArrayOf(0L, DOUBLE_TAP_MILLIS / 2, DOUBLE_CLICK_GAP_MS.toLong(), DOUBLE_TAP_MILLIS / 2),
                intArrayOf(0, amplitude, 0, amplitude),
                NO_REPEAT,
            )
        }
        // Amplitude control lets Light/Medium/Strong actually differ; prebaked effects can't scale.
        vibrator?.hasAmplitudeControl() == true -> VibrationEffect.createOneShot(legacyMillis(event), amplitudeFor(event))
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> VibrationEffect.createPredefined(
            when (event) {
                DeckHapticEvent.KeyDown, DeckHapticEvent.Toggle -> VibrationEffect.EFFECT_CLICK
                DeckHapticEvent.Edge, DeckHapticEvent.Grab, DeckHapticEvent.Hold -> VibrationEffect.EFFECT_HEAVY_CLICK
                DeckHapticEvent.DoubleTap -> VibrationEffect.EFFECT_DOUBLE_CLICK
                DeckHapticEvent.KeyUp, DeckHapticEvent.Detent -> VibrationEffect.EFFECT_TICK
            },
        )
        else -> VibrationEffect.createOneShot(legacyMillis(event), VibrationEffect.DEFAULT_AMPLITUDE)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun composed(event: DeckHapticEvent): VibrationEffect {
        val lowTick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) VibrationEffect.Composition.PRIMITIVE_LOW_TICK else VibrationEffect.Composition.PRIMITIVE_TICK
        val strength = intensity.coerceIn(0f, 1f)
        when (event) {
            // A firm, deep thump: the key "locks in" while the finger is still down.
            DeckHapticEvent.Hold -> return VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, strength)
                .addPrimitive(lowTick, strength, HOLD_TAIL_DELAY_MS)
                .compose()
            // Two crisp clicks: unmistakably not a single press.
            DeckHapticEvent.DoubleTap -> return VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, strength)
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, strength, DOUBLE_CLICK_GAP_MS)
                .compose()
            else -> Unit
        }
        val (primitive, scale) = when (event) {
            DeckHapticEvent.KeyDown -> VibrationEffect.Composition.PRIMITIVE_CLICK to 1f
            DeckHapticEvent.KeyUp -> VibrationEffect.Composition.PRIMITIVE_TICK to RELEASE_SCALE
            DeckHapticEvent.Detent -> lowTick to DETENT_SCALE
            DeckHapticEvent.Edge -> VibrationEffect.Composition.PRIMITIVE_CLICK to 1f
            DeckHapticEvent.Grab -> VibrationEffect.Composition.PRIMITIVE_TICK to 1f
            DeckHapticEvent.Toggle -> VibrationEffect.Composition.PRIMITIVE_CLICK to 1f
            DeckHapticEvent.Hold, DeckHapticEvent.DoubleTap -> VibrationEffect.Composition.PRIMITIVE_CLICK to 1f // handled above
        }
        return VibrationEffect.startComposition().addPrimitive(primitive, (scale * intensity).coerceIn(0f, 1f)).compose()
    }

    private fun amplitudeFor(event: DeckHapticEvent): Int {
        val scale = when (event) {
            DeckHapticEvent.KeyUp -> RELEASE_SCALE
            DeckHapticEvent.Detent -> DETENT_SCALE
            else -> 1f
        }
        return (MAX_AMPLITUDE * intensity * scale).toInt().coerceIn(1, MAX_AMPLITUDE)
    }

    private fun legacyMillis(event: DeckHapticEvent): Long = when (event) {
        DeckHapticEvent.KeyDown, DeckHapticEvent.Edge, DeckHapticEvent.Toggle -> 14L
        DeckHapticEvent.Grab -> 20L
        DeckHapticEvent.Hold -> HOLD_MILLIS
        DeckHapticEvent.DoubleTap -> DOUBLE_TAP_MILLIS
        DeckHapticEvent.KeyUp, DeckHapticEvent.Detent -> 6L
    }

    private companion object {
        const val MAX_AMPLITUDE = 255
        const val RELEASE_SCALE = 0.55f
        const val DETENT_SCALE = 0.8f
        const val HOLD_TAIL_DELAY_MS = 40
        const val DOUBLE_CLICK_GAP_MS = 70
        const val HOLD_MILLIS = 35L
        const val DOUBLE_TAP_MILLIS = 24L
        const val NO_REPEAT = -1
    }
}
