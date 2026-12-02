package dev.youdroid.mobideck.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import kotlin.math.roundToInt

/**
 * Pill switch. Pass `onCheckedChange = null` when a parent (e.g. [DeckToggleRow]) owns the
 * interaction — then this is purely visual and the whole row is one focus/touch target.
 */
@Composable
fun DeckToggle(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = DeckTheme.colors
    val sizes = DeckTheme.sizes
    val shape = DeckTheme.shapes.pill
    val duration = DeckTheme.motion.standardDurationMs
    val track by animateColorAsState(if (checked) colors.accent else colors.surfaceHigh, tween(duration), label = "track")
    val thumb by animateColorAsState(if (checked) colors.onAccent else colors.textSecondary, tween(duration), label = "thumb")
    val progress by animateFloatAsState(if (checked) 1f else 0f, tween(duration), label = "thumbPosition")
    val inset = (sizes.toggleTrackHeight - sizes.toggleThumb) / 2
    val travel = sizes.toggleTrackWidth - sizes.toggleThumb - inset * 2

    // Interactive: the touch/focus area is a full minimum target around the small visual pill.
    val interaction = if (onCheckedChange != null) {
        Modifier
            .defaultMinSize(minWidth = sizes.minTouchTarget, minHeight = sizes.minTouchTarget)
            .toggleable(
                value = checked,
                interactionSource = null,
                indication = rememberDeckIndication(shape),
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha)
            .then(interaction),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(sizes.toggleTrackWidth, sizes.toggleTrackHeight)
                .background(track, shape)
                .padding(inset),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    // Read the animated value in the layout phase only — no recomposition per frame.
                    .offset { IntOffset((travel.toPx() * progress).roundToInt(), 0) }
                    .size(sizes.toggleThumb)
                    .background(thumb, shape),
            )
        }
    }
}
