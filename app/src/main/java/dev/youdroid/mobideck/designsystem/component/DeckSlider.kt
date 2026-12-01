package dev.youdroid.mobideck.designsystem.component

import dev.youdroid.mobideck.designsystem.foundation.crossesDetent
import dev.youdroid.mobideck.designsystem.foundation.DeckHapticEvent
import dev.youdroid.mobideck.designsystem.foundation.LocalDeckHaptics
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import kotlin.math.roundToInt

/**
 * A horizontal 0..1 slider: drag anywhere on it or tap a position, D-pad left/right steps,
 * TalkBack can set it. Ticks the haptic motor each time the value crosses a [step] — the
 * detents of the Touch Bar's volume slider.
 *
 * [onValueChange] fires continuously while moving; throttling is the caller's job.
 */
@Composable
fun DeckSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    step: Float = DEFAULT_STEP,
    onValueChangeFinished: () -> Unit = {},
) {
    val colors = DeckTheme.colors
    val sizes = DeckTheme.sizes
    val haptics = LocalDeckHaptics.current
    // Detents every step, but never finer than 5 % — a 1 % brightness step would just buzz.
    val detent = maxOf(step, MIN_DETENT)
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val interactions = remember { MutableInteractionSource() }

    fun set(newValue: Float) {
        val clamped = newValue.coerceIn(0f, 1f)
        val old = current
        when {
            (clamped == 0f || clamped == 1f) && clamped != old -> haptics.perform(DeckHapticEvent.Edge)
            crossesDetent(old, clamped, detent) -> haptics.perform(DeckHapticEvent.Detent)
        }
        change(clamped)
    }

    BoxWithConstraints(
        modifier
            .fillMaxHeight()
            .semantics {
                this.contentDescription = contentDescription
                progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
                setProgress { target ->
                    set(target)
                    finished()
                    true
                }
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> set(current - step).let { true }
                    Key.DirectionRight -> set(current + step).let { true }
                    else -> false
                }
            }
            .focusable(interactionSource = interactions)
            // Focus ring like every other Deck control (D-pad users must see where they are).
            .indication(interactions, rememberDeckIndication(DeckTheme.shapes.medium)),
        contentAlignment = Alignment.CenterStart,
    ) {
        val width = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val thumb = sizes.sliderThumb
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .pointerInput(width) {
                    detectTapGestures { offset ->
                        set(offset.x / width)
                        finished()
                    }
                }
                .pointerInput(width) {
                    detectHorizontalDragGestures(
                        onDragEnd = { finished() },
                        onDragCancel = { finished() },
                    ) { change, _ ->
                        change.consume()
                        set(change.position.x / width)
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(sizes.sliderTrack).background(colors.surfaceHigh, DeckTheme.shapes.pill))
            Box(Modifier.fillMaxWidth(value).height(sizes.sliderTrack).background(colors.accent, DeckTheme.shapes.pill))
            Box(
                Modifier
                    .offset { IntOffset(thumbOffsetPx(value, width, thumb.toPx()), 0) }
                    .size(thumb)
                    .background(colors.textPrimary, DeckTheme.shapes.pill),
            )
        }
    }
}

private fun thumbOffsetPx(value: Float, width: Float, thumb: Float): Int = (value * (width - thumb)).roundToInt()

private const val DEFAULT_STEP = 1f / 16

private const val MIN_DETENT = 0.05f
