package dev.youdroid.mobideck.designsystem.foundation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.Dp
import dev.youdroid.mobideck.designsystem.theme.DeckColors
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import kotlinx.coroutines.launch

/**
 * Console-style interaction feedback — MobiDeck's replacement for the Material ripple.
 *
 * - **Pressed**: the element dims (a dark overlay), like a physical button being pushed in.
 * - **Hovered** (mouse / stylus): a faint light lift.
 * - **Focused** (D-pad, keyboard, gamepad): a white ring with an accent glow around [shape].
 *   Focus must be unmistakable from across a room — this is the core of the handheld look.
 *
 * Installed as `LocalIndication` by [dev.youdroid.mobideck.designsystem.theme.DeckTheme].
 * Components with a non-default shape use [rememberDeckIndication] so the ring follows it.
 */
@Stable
class DeckIndication internal constructor(
    private val shape: Shape,
    private val pressOverlay: Color,
    private val hoverOverlay: Color,
    private val focusRing: Color,
    private val focusGlow: Color,
    private val ringWidth: Dp,
    private val durationMs: Int,
) : IndicationNodeFactory {

    override fun create(interactionSource: InteractionSource): DelegatableNode =
        DeckIndicationNode(interactionSource, this)

    internal fun drawFeedback(scope: ContentDrawScope, pressed: Float, hovered: Float, focused: Float) =
        with(scope) {
            val outline = shape.createOutline(size, layoutDirection, this)
            if (hovered > 0f) drawOutline(outline, hoverOverlay, alpha = hovered)
            if (pressed > 0f) drawOutline(outline, pressOverlay, alpha = pressed)
            if (focused > 0f) {
                val ringPx = ringWidth.toPx()
                drawOutline(outline, focusGlow, alpha = focused, style = Stroke(width = ringPx * GLOW_TO_RING_RATIO))
                drawOutline(outline, focusRing, alpha = focused, style = Stroke(width = ringPx))
            }
        }

    internal val animationSpec get() = tween<Float>(durationMs)

    override fun equals(other: Any?): Boolean =
        other is DeckIndication && shape == other.shape && pressOverlay == other.pressOverlay &&
            hoverOverlay == other.hoverOverlay && focusRing == other.focusRing &&
            focusGlow == other.focusGlow && ringWidth == other.ringWidth && durationMs == other.durationMs

    override fun hashCode(): Int {
        var result = shape.hashCode()
        result = 31 * result + pressOverlay.hashCode()
        result = 31 * result + hoverOverlay.hashCode()
        result = 31 * result + focusRing.hashCode()
        result = 31 * result + focusGlow.hashCode()
        result = 31 * result + ringWidth.hashCode()
        result = 31 * result + durationMs
        return result
    }

    companion object {
        /** The ring is drawn on top of a wider, translucent accent stroke to read as a glow. */
        private const val GLOW_TO_RING_RATIO = 3f

        fun from(colors: DeckColors, shape: Shape, ringWidth: Dp, durationMs: Int) = DeckIndication(
            shape = shape,
            pressOverlay = colors.pressOverlay,
            hoverOverlay = colors.hoverOverlay,
            focusRing = colors.focusRing,
            focusGlow = colors.focusGlow,
            ringWidth = ringWidth,
            durationMs = durationMs,
        )
    }
}

/** A [DeckIndication] whose focus ring and overlays follow [shape]. */
@Composable
fun rememberDeckIndication(shape: Shape): DeckIndication {
    val colors = DeckTheme.colors
    val ringWidth = DeckTheme.sizes.focusRingWidth
    val durationMs = DeckTheme.motion.focusDurationMs
    return remember(shape, colors, ringWidth, durationMs) {
        DeckIndication.from(colors, shape, ringWidth, durationMs)
    }
}

private class DeckIndicationNode(
    private val interactionSource: InteractionSource,
    private val indication: DeckIndication,
) : Modifier.Node(), DrawModifierNode {

    private val pressedAlpha = Animatable(0f)
    private val hoveredAlpha = Animatable(0f)
    private val focusedAlpha = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            val presses = mutableListOf<PressInteraction.Press>()
            val hovers = mutableListOf<HoverInteraction.Enter>()
            val focuses = mutableListOf<FocusInteraction.Focus>()
            interactionSource.interactions.collect { interaction ->
                track(interaction, presses, hovers, focuses)
                animate(pressedAlpha, presses.isNotEmpty())
                animate(hoveredAlpha, hovers.isNotEmpty())
                animate(focusedAlpha, focuses.isNotEmpty())
            }
        }
    }

    private fun track(
        interaction: Interaction,
        presses: MutableList<PressInteraction.Press>,
        hovers: MutableList<HoverInteraction.Enter>,
        focuses: MutableList<FocusInteraction.Focus>,
    ) {
        when (interaction) {
            is PressInteraction.Press -> presses += interaction
            is PressInteraction.Release -> presses -= interaction.press
            is PressInteraction.Cancel -> presses -= interaction.press
            is HoverInteraction.Enter -> hovers += interaction
            is HoverInteraction.Exit -> hovers -= interaction.enter
            is FocusInteraction.Focus -> focuses += interaction
            is FocusInteraction.Unfocus -> focuses -= interaction.focus
        }
    }

    private fun animate(alpha: Animatable<Float, *>, active: Boolean) {
        val target = if (active) 1f else 0f
        if (alpha.targetValue != target) {
            coroutineScope.launch { alpha.animateTo(target, indication.animationSpec) }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        indication.drawFeedback(this, pressedAlpha.value, hoveredAlpha.value, focusedAlpha.value)
    }
}
