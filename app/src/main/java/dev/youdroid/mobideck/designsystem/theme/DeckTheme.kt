package dev.youdroid.mobideck.designsystem.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import dev.youdroid.mobideck.designsystem.foundation.DeckIndication

// Token locals change (almost) never → static: a change recomposes everything, reads are free.
private val LocalDeckColors = staticCompositionLocalOf<DeckColors> { missingTheme("DeckColors") }
private val LocalDeckTypography = staticCompositionLocalOf<DeckTypography> { missingTheme("DeckTypography") }
private val LocalDeckShapes = staticCompositionLocalOf<DeckShapes> { missingTheme("DeckShapes") }
private val LocalDeckSpacing = staticCompositionLocalOf { DeckSpacing() }
private val LocalDeckSizes = staticCompositionLocalOf { DeckSizes() }
private val LocalDeckMotion = staticCompositionLocalOf { DeckMotion() }

/**
 * Colour/style for text and icons that don't specify one. Changes per surface (nested
 * DeckSurface / buttons), so it is a dynamic local: only readers recompose.
 */
internal val LocalDeckContentColor = compositionLocalOf { Color.Unspecified }
internal val LocalDeckTextStyle = compositionLocalOf { TextStyle.Default }

/**
 * Root of the MobiDeck design system — the replacement for `MaterialTheme`.
 *
 * Built per developer.android.com/develop/ui/compose/designsystems/custom: token classes
 * provided via CompositionLocals and read through the [DeckTheme] object. Also installs the
 * Deck [androidx.compose.foundation.Indication] so every `clickable` gets console-style
 * press/hover/focus feedback instead of a ripple.
 */
@Composable
fun DeckTheme(
    colors: DeckColors = DeckColors.Dark,
    typography: DeckTypography = DeckTypography.Default,
    shapes: DeckShapes = DeckShapes.Default,
    content: @Composable () -> Unit,
) {
    val sizes = DeckSizes()
    val motion = DeckMotion()
    val indication = remember(colors, shapes, sizes, motion) {
        DeckIndication.from(colors, shapes.medium, sizes.focusRingWidth, motion.focusDurationMs)
    }
    val selectionColors = remember(colors) {
        TextSelectionColors(handleColor = colors.accent, backgroundColor = colors.accent.copy(alpha = 0.4f))
    }
    CompositionLocalProvider(
        LocalDeckColors provides colors,
        LocalDeckTypography provides typography,
        LocalDeckShapes provides shapes,
        LocalDeckSpacing provides DeckSpacing(),
        LocalDeckSizes provides sizes,
        LocalDeckMotion provides motion,
        LocalDeckContentColor provides colors.textPrimary,
        LocalDeckTextStyle provides typography.body,
        LocalIndication provides indication,
        LocalTextSelectionColors provides selectionColors,
        content = content,
    )
}

/** Token accessors: `DeckTheme.colors.accent`, `DeckTheme.spacing.lg`, … */
object DeckTheme {
    val colors: DeckColors
        @Composable @ReadOnlyComposable get() = LocalDeckColors.current
    val typography: DeckTypography
        @Composable @ReadOnlyComposable get() = LocalDeckTypography.current
    val shapes: DeckShapes
        @Composable @ReadOnlyComposable get() = LocalDeckShapes.current
    val spacing: DeckSpacing
        @Composable @ReadOnlyComposable get() = LocalDeckSpacing.current
    val sizes: DeckSizes
        @Composable @ReadOnlyComposable get() = LocalDeckSizes.current
    val motion: DeckMotion
        @Composable @ReadOnlyComposable get() = LocalDeckMotion.current
}

private fun missingTheme(token: String): Nothing =
    error("No $token provided. Wrap your content in DeckTheme { … }.")
