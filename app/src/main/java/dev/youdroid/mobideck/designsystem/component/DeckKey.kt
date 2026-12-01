package dev.youdroid.mobideck.designsystem.component

import dev.youdroid.mobideck.designsystem.foundation.DeckPressHaptics
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

/** Outcome flash on a [DeckKey]. */
enum class DeckKeyStatus { Idle, Pending, Success, Failure }

/**
 * A square, programmable key of a remote deck, with a short label underneath its art.
 *
 * Art precedence (PROTOCOL.md v1.3): [image] (a real picture: app icon / user image) →
 * [icon] (a monochrome `DeckSymbols` / `DeckIcons` vector, tinted like the label) → [glyph]
 * (legacy text / emoji the user typed) → label only.
 *
 * **Calm colours.** Every key uses the neutral `surfaceRaised` fill and theme content colours,
 * so a deck full of user-coloured keys still reads as one quiet surface. [background] is *user
 * content* from the desktop config (the one place raw colours are allowed) and only tints a thin
 * accent bar along the bottom edge; null draws no bar. [foreground] is accepted for wire
 * compatibility but ignored — legibility comes from the theme, not from user colours.
 *
 * Sinks while held (physical key travel), ticks the haptic motor, and flashes its outline when
 * the computer answers — accent while waiting, green on success, red on failure.
 * Size it with [modifier] (the grid computes the cell size).
 *
 * **Live state (v1.4).** [caption] is a small secondary line under the label (a value, an artist,
 * the date); [gauge] (0..1) draws a thin level bar along the bottom edge in place of the accent
 * bar; [badge] is a short count shown in a pill at the top end; [lit] marks an "on" toggle: a
 * raised fill, accent-tinted icon and an accent LED. All of it stays inside the calm palette.
 *
 * [input] (v1.4) replaces the plain click, e.g. with hold / double-tap detection. It receives the
 * key's interaction source and must emit [androidx.compose.foundation.interaction.PressInteraction]s
 * into it, so the key still sinks, dims and clicks like any other; it also owns the key's semantics
 * and focus. Null (the default) is an ordinary clickable that calls [onPress].
 */
@Composable
fun DeckKey(
    label: String,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
    glyph: String? = null,
    image: ImageBitmap? = null,
    icon: ImageVector? = null,
    background: Color? = null,
    @Suppress("UNUSED_PARAMETER") foreground: Color? = null,
    status: DeckKeyStatus = DeckKeyStatus.Idle,
    enabled: Boolean = true,
    caption: String? = null,
    gauge: Float? = null,
    badge: String? = null,
    lit: Boolean = false,
    input: ((MutableInteractionSource) -> Modifier)? = null,
) {
    val colors = DeckTheme.colors
    val motion = DeckTheme.motion
    val shape = DeckTheme.shapes.large
    val interactionSource = remember { MutableInteractionSource() }
    DeckPressHaptics(interactionSource, enabled) // click on the way down, lighter click on the way up
    val pressed by interactionSource.collectIsPressedAsState()
    // Sinks fast, pops back with a slight overshoot — the travel of a physical key.
    val scale by animateFloatAsState(
        targetValue = if (pressed) motion.pressScale else 1f,
        animationSpec = spring(dampingRatio = motion.pressSpringDamping, stiffness = motion.pressSpringStiffness),
        label = "keyScale",
    )
    val outline by animateColorAsState(
        targetValue = when (status) {
            DeckKeyStatus.Idle -> Color.Transparent
            DeckKeyStatus.Pending -> colors.accent
            DeckKeyStatus.Success -> colors.success
            DeckKeyStatus.Failure -> colors.danger
        },
        animationSpec = tween(motion.focusDurationMs),
        label = "keyOutline",
    )
    val content = colors.textPrimary

    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else motion.disabledAlpha)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .background(if (lit) colors.surfaceHigh else colors.surfaceRaised, shape)
            .border(DeckTheme.sizes.keyFeedbackStroke, outline, shape)
            .then(
                if (input != null) {
                    Modifier.indication(interactionSource, rememberDeckIndication(shape)).then(input(interactionSource))
                } else {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = rememberDeckIndication(shape),
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = label.ifBlank { glyph },
                        onClick = onPress,
                    )
                },
            )
            .padding(DeckTheme.spacing.xxs),
        contentAlignment = Alignment.Center,
    ) {
        KeyFace(label = label, glyph = glyph, image = image, icon = icon, content = content, caption = caption, iconTint = if (lit) colors.accent else content)
        DeckKeyStateDecor(gauge = gauge, badge = badge, lit = lit)
        if (background != null && gauge == null) AccentBar(background)
    }
}

/** The user's key colour, as a thin rounded bar inset along the bottom edge. */
@Composable
private fun BoxScope.AccentBar(color: Color) {
    val spacing = DeckTheme.spacing
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(start = spacing.md, end = spacing.md, bottom = spacing.xs)
            .fillMaxWidth()
            .height(DeckTheme.sizes.keyAccentBar)
            .background(color, DeckTheme.shapes.pill),
    )
}

/**
 * Everything inside the key scales with the key, like printing on a physical key: a 60dp key
 * on a small phone and a 200dp key on a tablet look the same, just bigger.
 */
@Composable
private fun KeyFace(
    label: String,
    glyph: String?,
    image: ImageBitmap?,
    icon: ImageVector?,
    content: Color,
    caption: String? = null,
    iconTint: Color = content,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val side = min(maxWidth, maxHeight)
        val density = LocalDensity.current
        val hasLabel = label.isNotBlank()
        val hasArt = image != null || icon != null || glyph != null
        val labelSize = with(density) { (side * LABEL_RATIO).toSp().value }.coerceIn(MIN_LABEL_SP, MAX_LABEL_SP).sp
        val labelStyle = DeckTheme.typography.label.copy(fontSize = labelSize, lineHeight = labelSize * LINE_HEIGHT_RATIO)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(side * GAP_RATIO, Alignment.CenterVertically),
        ) {
            val hasCaption = !caption.isNullOrBlank()
            val artSide = side * when {
                hasCaption -> ART_WITH_CAPTION_RATIO
                hasLabel -> ART_WITH_LABEL_RATIO
                else -> ART_ALONE_RATIO
            }
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null, // the label (or onClickLabel) already names the key
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(artSide),
                )
            } else if (icon != null) {
                // The label (or onClickLabel) already names the key, so the icon is decorative.
                DeckIcon(icon, contentDescription = null, tint = iconTint, size = artSide)
            } else if (glyph != null) {
                val glyphSize = with(density) { (artSide * GLYPH_RATIO).toSp() }
                DeckText(
                    glyph,
                    style = DeckTheme.typography.display.copy(fontSize = glyphSize, lineHeight = glyphSize * LINE_HEIGHT_RATIO),
                    color = content,
                    maxLines = 1,
                )
            }
            if (hasLabel) {
                DeckText(
                    label,
                    style = if (hasArt) labelStyle else labelStyle.copy(fontSize = labelSize * LABEL_ONLY_SCALE, lineHeight = labelSize * LABEL_ONLY_SCALE * LINE_HEIGHT_RATIO),
                    color = content,
                    textAlign = TextAlign.Center,
                    maxLines = if (hasArt) 1 else 3,
                )
            }
            if (hasCaption && caption != null) {
                val captionSize = labelSize * CAPTION_SCALE
                DeckText(
                    caption,
                    style = DeckTheme.typography.caption.copy(fontSize = captionSize, lineHeight = captionSize * LINE_HEIGHT_RATIO),
                    color = DeckTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

// Proportions of the key's shorter side.
private const val ART_WITH_LABEL_RATIO = 0.58f
private const val ART_ALONE_RATIO = 0.74f
private const val ART_WITH_CAPTION_RATIO = 0.44f
private const val CAPTION_SCALE = 0.85f
private const val GLYPH_RATIO = 0.78f
private const val LABEL_RATIO = 0.12f
private const val GAP_RATIO = 0.03f
private const val LABEL_ONLY_SCALE = 1.25f
private const val LINE_HEIGHT_RATIO = 1.2f
private const val MIN_LABEL_SP = 10f
private const val MAX_LABEL_SP = 20f

/** An unassigned slot: keeps the grid shape visible, like a dark key on the hardware. */
@Composable
fun DeckKeyPlaceholder(modifier: Modifier = Modifier) {
    val shape = DeckTheme.shapes.large
    Box(
        modifier
            .background(DeckTheme.colors.surface, shape)
            .border(DeckTheme.sizes.divider, DeckTheme.colors.divider, shape),
    )
}
