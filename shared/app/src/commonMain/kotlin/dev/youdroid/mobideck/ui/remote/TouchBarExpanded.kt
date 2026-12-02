package dev.youdroid.mobideck.ui.remote

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.style.TextAlign
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckSlider
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.StripItem
import dev.youdroid.mobideck.domain.remote.TouchStrip

/**
 * The Touch Bar blown up to fill the deck area, for when the strip is what you're using:
 *
 * ```
 * [app icon] App name ……………………………… [esc] [fn] [⌄]
 * [ big labelled app buttons → scroll …………………………… ]   (or F1–F12 grid with fn)
 * [☀ Brightness ━━━━━━━━━●━━━━━━━━━━━━━━━━  72%]
 * [🔊 Volume     ━━━━━━●━━━━━━━━━━━━━━━━━━━━  40%]
 * [ mute ] [ play/pause ] …                                  (button controls)
 * ```
 * Sliders are always open here (no tap-to-expand / hold-to-slide needed); every target is big.
 */
@Composable
internal fun TouchBarExpanded(
    strip: TouchStrip,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onPress: (String) -> Unit,
    onSlide: (String, Float) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = DeckTheme.spacing
    val sizes = DeckTheme.sizes
    var fnMode by rememberSaveable { mutableStateOf(false) }
    if (!strip.functionKeys && fnMode) fnMode = false
    val sliders = (strip.controls + strip.items).filterIsInstance<StripItem.Slider>()
    val controlButtons = strip.controls.filterIsInstance<StripItem.Button>()
    val contentMs = DeckTheme.motion.contentDurationMs

    Column(
        modifier
            .fillMaxSize()
            .alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha)
            .background(DeckTheme.colors.strip, DeckTheme.shapes.large)
            .padding(spacing.sm)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        // Header: context + the fixed keys.
        Row(Modifier.fillMaxWidth().height(sizes.touchStrip), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            AppContextIcon(strip, images, sizes.expandedAppIcon)
            DeckText(
                strip.app?.name.orEmpty(),
                style = DeckTheme.typography.heading,
                color = DeckTheme.colors.textPrimary,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            EscapeButton(strip, images, enabled, onPress, large = true)
            if (strip.functionKeys) {
                StripTextButton(stringResource(Res.string.strip_fn), selected = fnMode, enabled = enabled, large = true) { fnMode = !fnMode }
            }
            val collapse = stringResource(Res.string.strip_collapse)
            StripSurface(onClick = onCollapse, clickLabel = collapse, contentDescription = collapse, compact = true) {
                DeckIcon(DeckIcons.ChevronRight, contentDescription = null, modifier = Modifier.rotate(90f), tint = DeckTheme.colors.textPrimary)
            }
        }

        AnimatedContent(
            targetState = fnMode,
            transitionSpec = { fadeIn(tween(contentMs)).togetherWith(fadeOut(tween(contentMs / 2))) },
            label = "expandedFn",
        ) { showFn ->
            if (showFn) FunctionGrid(enabled, onPress) else LargeAppRegion(strip, images, enabled, onPress)
        }

        sliders.forEach { slider -> LargeSliderRow(slider, images, enabled, onSlide) }

        if (controlButtons.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(sizes.expandedButton), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                controlButtons.forEach { button ->
                    LabelledStripButton(button, images, enabled, onPress, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LargeAppRegion(strip: TouchStrip, images: Map<String, ByteArray>, enabled: Boolean, onPress: (String) -> Unit) {
    val sizes = DeckTheme.sizes
    LazyRow(
        Modifier.fillMaxWidth().height(sizes.expandedButton),
        horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
    ) {
        items(strip.items, key = { it.id }) { item ->
            when (item) {
                is StripItem.Button -> LabelledStripButton(item, images, enabled, onPress, Modifier.width(sizes.expandedButtonWidth))
                is StripItem.Scrubber -> Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
                    item.entries.forEach { entry ->
                        StripButton(entry, images, enabled, onPress, modifier = Modifier.width(sizes.expandedButton)) {
                            StripFace(entry, images, iconSize = sizes.expandedIcon, iconDescription = null)
                        }
                    }
                }
                is StripItem.Slider -> Unit // shown as a full-width row below
            }
        }
    }
}

/** Icon over label — in the big view there's room to say what each button does. */
@Composable
private fun LabelledStripButton(item: StripItem.Button, images: Map<String, ByteArray>, enabled: Boolean, onPress: (String) -> Unit, modifier: Modifier) {
    StripButton(item, images, enabled, onPress, modifier = modifier) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xxs)) {
            StripFace(item, images, iconSize = DeckTheme.sizes.expandedIcon, iconDescription = null)
            if (item.label.isNotBlank() && (item.iconName != null || item.imageHash != null || item.glyph != null)) {
                DeckText(item.label, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary, maxLines = 1, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun LargeSliderRow(slider: StripItem.Slider, images: Map<String, ByteArray>, enabled: Boolean, onSlide: (String, Float) -> Unit) {
    val spacing = DeckTheme.spacing
    Row(
        Modifier
            .fillMaxWidth()
            .height(DeckTheme.sizes.expandedSlider)
            .background(DeckTheme.colors.stripButton, DeckTheme.shapes.medium)
            .padding(horizontal = spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        StripFace(slider, images, iconSize = DeckTheme.sizes.expandedIcon)
        DeckText(slider.label, style = DeckTheme.typography.bodyStrong, color = DeckTheme.colors.textPrimary, modifier = Modifier.width(DeckTheme.sizes.expandedSliderLabel), maxLines = 1)
        DeckSlider(
            value = slider.value,
            onValueChange = { if (enabled) onSlide(slider.id, it) },
            contentDescription = slider.label,
            step = slider.step,
            modifier = Modifier.weight(1f),
        )
        PercentText(slider.value)
    }
}

@Composable
private fun FunctionGrid(enabled: Boolean, onPress: (String) -> Unit) {
    val spacing = DeckTheme.spacing
    Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
        TouchStrip.FUNCTION_KEY_IDS.chunked(FN_PER_ROW).forEach { row ->
            Row(Modifier.fillMaxWidth().height(DeckTheme.sizes.expandedButton), horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                row.forEach { id ->
                    Box(Modifier.weight(1f)) {
                        StripSurface(onClick = { onPress(id) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                            DeckText(functionKeyLabel(id), style = DeckTheme.typography.heading, color = DeckTheme.colors.textPrimary)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(spacing.xxs))
    }
}

private const val FN_PER_ROW = 6
