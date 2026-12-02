package dev.youdroid.mobideck.ui.remote

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import dev.youdroid.mobideck.designsystem.foundation.DeckPressHaptics
import dev.youdroid.mobideck.designsystem.foundation.crossesDetent
import dev.youdroid.mobideck.designsystem.foundation.DeckHapticEvent
import dev.youdroid.mobideck.designsystem.foundation.LocalDeckHaptics
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckSlider
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.StripItem
import dev.youdroid.mobideck.domain.remote.TouchStrip
import kotlinx.coroutines.delay

/**
 * The phone's Touch Bar, modelled on the MacBook Pro's (2016–2023):
 *
 * ```
 * [esc][fn] [app icon · app region, follows the frontmost app ……] | [control strip] [⌃]
 * ```
 * - **Tap** a slider control (volume, brightness) → it expands across the strip; ✕ or 3 s
 *   idle collapses it.
 * - **Press-and-hold, then slide** a slider control → adjusts immediately without lifting,
 *   with the fill shown inside the button (the Touch Bar's quick-adjust gesture).
 * - **fn** swaps the app region for F1–F12.
 * - **⌃** opens the full-screen Touch Bar ([TouchBarExpanded]).
 *
 * When the frontmost app changes, the region slides to the new app's buttons. Everything is
 * defined by the desktop; this only renders and reports ids/values.
 */
@Composable
internal fun TouchStripBar(
    strip: TouchStrip,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onPress: (String) -> Unit,
    onSlide: (String, Float) -> Unit,
    onExpandBar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = DeckTheme.spacing
    var fnMode by rememberSaveable { mutableStateOf(false) }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    var activity by remember { mutableIntStateOf(0) } // bumps on every slider touch → restarts the idle timer
    val allSliders = (strip.items + strip.controls).filterIsInstance<StripItem.Slider>()
    if (expandedId != null && allSliders.none { it.id == expandedId }) expandedId = null
    if (!strip.functionKeys && fnMode) fnMode = false

    LaunchedEffect(expandedId, activity) {
        if (expandedId != null) {
            delay(SLIDER_IDLE_COLLAPSE_MS)
            expandedId = null
        }
    }

    val contentMs = DeckTheme.motion.contentDurationMs
    val mode: StripMode = when {
        expandedId != null -> StripMode.Slider(expandedId!!)
        fnMode -> StripMode.Function
        else -> StripMode.App(strip.app?.name.orEmpty())
    }

    val expandButton = @Composable { buttonModifier: Modifier ->
        val expand = stringResource(Res.string.strip_expand)
        StripSurface(
            onClick = onExpandBar,
            clickLabel = expand,
            contentDescription = expand,
            enabled = enabled,
            compact = true,
            modifier = buttonModifier,
        ) {
            DeckIcon(DeckIcons.ChevronRight, contentDescription = null, modifier = Modifier.rotate(-90f), tint = DeckTheme.colors.textPrimary)
        }
    }
    val leading = @Composable {
        EscapeButton(strip, images, enabled, onPress)
        if (strip.functionKeys) {
            StripTextButton(stringResource(Res.string.strip_fn), selected = fnMode, enabled = enabled) { fnMode = !fnMode }
        }
    }
    // The middle: app buttons, F-keys, or an opened slider. With [withControls] the control strip
    // rides along on the same row (wide screens); stacked, the controls get their own row.
    val middle = @Composable { middleModifier: Modifier, withControls: Boolean ->
        AnimatedContent(
            targetState = mode,
            transitionSpec = { stripModeTransition(contentMs) },
            contentAlignment = Alignment.CenterStart,
            label = "stripMode",
            modifier = middleModifier,
        ) { target ->
            Row(
                Modifier.fillMaxHeight(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                when (target) {
                    is StripMode.Slider -> {
                        val slider = allSliders.firstOrNull { it.id == target.id }
                        if (slider != null) {
                            ExpandedSlider(
                                slider = slider,
                                images = images,
                                enabled = enabled,
                                onSlide = { value ->
                                    activity++
                                    onSlide(slider.id, value)
                                },
                                onClose = { expandedId = null },
                            )
                        }
                    }
                    StripMode.Function -> {
                        Box(Modifier.weight(1f)) { FunctionRow(enabled, onPress) }
                        if (withControls) Controls(strip, images, enabled, onPress, onSlide) { expandedId = it }
                    }
                    is StripMode.App -> {
                        Box(Modifier.weight(1f)) { AppRegion(strip, images, enabled, onPress, onSlide) { expandedId = it } }
                        if (withControls) Controls(strip, images, enabled, onPress, onSlide) { expandedId = it }
                    }
                }
            }
        }
    }
    val rowModifier = Modifier.fillMaxWidth().height(DeckTheme.sizes.touchStrip - spacing.xs * 2)

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else DeckTheme.motion.disabledAlpha)
            .background(DeckTheme.colors.strip, DeckTheme.shapes.large)
            .padding(spacing.xs),
    ) {
        if (maxWidth < DeckTheme.sizes.stripStackBelow) {
            // Narrow (portrait phone): two rows so nothing is cut off mid-button —
            // [esc][fn][app buttons ……………………]
            // [ volume ][ brightness ][ mute ][⌃]
            Column(verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
                Row(rowModifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    leading()
                    middle(Modifier.weight(1f).fillMaxHeight(), false)
                }
                Row(rowModifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                    strip.controls.forEach { control ->
                        StripItemView(control, images, enabled, onPress, onSlide, { expandedId = it }, Modifier.weight(1f))
                    }
                    expandButton(if (strip.controls.isEmpty()) Modifier.weight(1f) else Modifier)
                }
            }
        } else {
            Row(rowModifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
                leading()
                middle(Modifier.weight(1f).fillMaxHeight(), true)
                expandButton(Modifier)
            }
        }
    }
}

/** What the strip's middle shows; AnimatedContent animates between these. */
private sealed interface StripMode {
    data class App(val appName: String) : StripMode
    data object Function : StripMode
    data class Slider(val id: String) : StripMode
}

/**
 * App changes slide sideways (a new set of tools arriving); fn and slider swaps crossfade in
 * place, like the Touch Bar morphing a control.
 */
private fun AnimatedContentTransitionScope<StripMode>.stripModeTransition(duration: Int): ContentTransform {
    val appChange = initialState is StripMode.App && targetState is StripMode.App
    return if (appChange) {
        (fadeIn(tween(duration)) + slideInHorizontally(tween(duration)) { it / SLIDE_FRACTION })
            .togetherWith(fadeOut(tween(duration / 2)) + slideOutHorizontally(tween(duration)) { -it / SLIDE_FRACTION })
    } else {
        fadeIn(tween(duration)).togetherWith(fadeOut(tween(duration / 2)))
    }.using(SizeTransform(clip = false))
}

@Composable
internal fun EscapeButton(strip: TouchStrip, images: Map<String, ByteArray>, enabled: Boolean, onPress: (String) -> Unit, large: Boolean = false) {
    val esc = strip.escape ?: return
    // Like the Touch Bar, Esc reads as the word "esc", not a symbol.
    if (esc.label.isNotBlank()) {
        StripTextButton(esc.label, selected = false, enabled = enabled, large = large) { onPress(esc.id) }
    } else {
        StripButton(esc, images, enabled, onPress)
    }
}

@Composable
private fun Controls(
    strip: TouchStrip,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onPress: (String) -> Unit,
    onSlide: (String, Float) -> Unit,
    onExpand: (String) -> Unit,
) {
    if (strip.controls.isEmpty()) return
    Box(Modifier.width(DeckTheme.sizes.divider).fillMaxHeight().padding(vertical = DeckTheme.spacing.sm).background(DeckTheme.colors.divider))
    strip.controls.forEach { control -> StripItemView(control, images, enabled, onPress, onSlide, onExpand) }
}

@Composable
private fun AppRegion(
    strip: TouchStrip,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onPress: (String) -> Unit,
    onSlide: (String, Float) -> Unit,
    onExpand: (String) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxHeight(),
        horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        strip.app?.imageHash?.let { hash ->
            item(key = "app") { AppContextIcon(strip, images, DeckTheme.sizes.stripIcon) }
        }
        items(strip.items, key = { it.id }) { item ->
            if (item is StripItem.Scrubber) {
                Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xxs)) {
                    item.entries.forEach { entry -> StripButton(entry, images, enabled, onPress, compact = true) }
                }
            } else {
                StripItemView(item, images, enabled, onPress, onSlide, onExpand)
            }
        }
    }
}

/** Context cue: which app the region belongs to (not interactive, like the Touch Bar). */
@Composable
internal fun AppContextIcon(strip: TouchStrip, images: Map<String, ByteArray>, size: Dp) {
    val app = strip.app ?: return
    val hash = app.imageHash ?: return
    val icon by rememberDecodedImage(hash, images[hash])
    icon?.let {
        Image(it, contentDescription = app.name, modifier = Modifier.padding(horizontal = DeckTheme.spacing.xs).size(size))
    }
}

@Composable
private fun FunctionRow(enabled: Boolean, onPress: (String) -> Unit) {
    LazyRow(Modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        items(TouchStrip.FUNCTION_KEY_IDS) { id -> StripTextButton(functionKeyLabel(id), selected = false, enabled = enabled) { onPress(id) } }
    }
}

internal fun functionKeyLabel(id: String): String = id.removePrefix("fn:").uppercase()

@Composable
private fun StripItemView(
    item: StripItem,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onPress: (String) -> Unit,
    onSlide: (String, Float) -> Unit,
    onExpand: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (item) {
        is StripItem.Button -> StripButton(item, images, enabled, onPress, modifier = modifier)
        is StripItem.Slider -> SliderControl(item, images, enabled, onSlide, onExpand, modifier)
        is StripItem.Scrubber -> item.entries.forEach { entry -> StripButton(entry, images, enabled, onPress, compact = true) }
    }
}

@Composable
internal fun StripButton(
    item: StripItem.Button,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onPress: (String) -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = { StripFace(item, images, iconDescription = null) },
) {
    StripSurface(
        modifier = modifier,
        onClick = { onPress(item.id) },
        clickLabel = item.label.ifBlank { null },
        contentDescription = item.iconFaceName(images, stringResource(Res.string.strip_unnamed_key)),
        enabled = enabled,
        compact = compact,
        content = content,
    )
}

/** Tap → expand; press-and-hold then drag → adjust in place (fill shown inside the button). */
@Composable
private fun SliderControl(
    slider: StripItem.Slider,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onSlide: (String, Float) -> Unit,
    onExpand: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalDeckHaptics.current
    val rangePx = with(LocalDensity.current) { DeckTheme.sizes.quickSlideRange.toPx() }
    var dragging by remember { mutableStateOf(false) }
    var startValue by remember { mutableFloatStateOf(0f) }
    var travelled by remember { mutableFloatStateOf(0f) }
    val current by rememberUpdatedState(slider)
    StripSurface(
        onClick = { onExpand(slider.id) },
        clickLabel = slider.label.ifBlank { null },
        contentDescription = slider.iconFaceName(images, stringResource(Res.string.strip_unnamed_key)),
        enabled = enabled,
        modifier = modifier.pointerInput(enabled, rangePx) {
            if (!enabled) return@pointerInput
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    haptics.perform(DeckHapticEvent.Grab)
                    dragging = true
                    startValue = current.value
                    travelled = 0f
                },
                onDragEnd = { dragging = false },
                onDragCancel = { dragging = false },
            ) { change, amount ->
                change.consume()
                travelled += amount.x
                val before = current.value
                val next = (startValue + travelled / rangePx).coerceIn(0f, 1f)
                when {
                    (next == 0f || next == 1f) && next != before -> haptics.perform(DeckHapticEvent.Edge)
                    crossesDetent(before, next, QUICK_SLIDE_DETENT) -> haptics.perform(DeckHapticEvent.Detent)
                }
                onSlide(current.id, next)
            }
        },
    ) {
        // Quick-adjust feedback: the button fills like a level meter.
        val fill by animateFloatAsState(if (dragging) slider.value else 0f, tween(DeckTheme.motion.focusDurationMs), label = "quickFill")
        if (fill > 0f) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(fill)
                    .background(DeckTheme.colors.accent, DeckTheme.shapes.medium),
            )
        }
        StripFace(slider, images, iconDescription = null)
    }
}

@Composable
private fun RowScope.ExpandedSlider(
    slider: StripItem.Slider,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onSlide: (Float) -> Unit,
    onClose: () -> Unit,
) {
    val close = stringResource(Res.string.strip_close_slider)
    StripSurface(onClick = onClose, clickLabel = close, contentDescription = close, compact = true) { StripIcon("close", close) }
    Box(Modifier.size(DeckTheme.sizes.minTouchTarget), contentAlignment = Alignment.Center) { StripFace(slider, images) }
    DeckSlider(
        value = slider.value,
        onValueChange = { if (enabled) onSlide(it) },
        contentDescription = slider.label,
        step = slider.step,
        modifier = Modifier.weight(1f).padding(horizontal = DeckTheme.spacing.sm),
    )
    PercentText(slider.value)
}

@Composable
internal fun PercentText(value: Float) {
    DeckText(
        "${(value * PERCENT).toInt()}%",
        style = DeckTheme.typography.label,
        color = DeckTheme.colors.textSecondary,
        textAlign = TextAlign.End,
        modifier = Modifier.widthIn(min = DeckTheme.sizes.minTouchTarget).padding(end = DeckTheme.spacing.sm),
    )
}

@Composable
internal fun StripTextButton(text: String, selected: Boolean, enabled: Boolean, large: Boolean = false, onClick: () -> Unit) {
    StripSurface(onClick = onClick, enabled = enabled, selected = selected) {
        DeckText(
            text,
            style = if (large) DeckTheme.typography.heading else DeckTheme.typography.label,
            color = if (selected) DeckTheme.colors.onAccent else DeckTheme.colors.textPrimary,
        )
    }
}

/**
 * A Touch Bar key: dark rounded rectangle on the black strip; accent when selected. Sinks with
 * the same spring as deck keys while pressed. Icon-only keys pass [contentDescription]: it names the
 * clickable node itself, so screen readers don't announce a bare "button" (F22).
 */
@Composable
internal fun StripSurface(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    clickLabel: String? = null,
    contentDescription: String? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    compact: Boolean = false,
    minWidth: Dp? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val sizes = DeckTheme.sizes
    val motion = DeckTheme.motion
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    DeckPressHaptics(interactions, enabled && onClick != null)
    val scale by animateFloatAsState(
        if (pressed) motion.stripPressScale else 1f,
        spring(dampingRatio = motion.pressSpringDamping, stiffness = motion.pressSpringStiffness),
        label = "stripPress",
    )
    val clickable = if (onClick == null) {
        Modifier
    } else {
        Modifier.clickable(
            enabled = enabled,
            role = Role.Button,
            onClickLabel = clickLabel,
            interactionSource = interactions,
            indication = rememberDeckIndication(DeckTheme.shapes.medium),
            onClick = onClick,
        )
    }
    val description = if (contentDescription == null) Modifier else Modifier.semantics { this.contentDescription = contentDescription }
    Box(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .widthIn(min = minWidth ?: if (compact) sizes.minTouchTarget else sizes.stripButtonMinWidth)
            .fillMaxHeight()
            .background(if (selected) DeckTheme.colors.accent else DeckTheme.colors.stripButton, DeckTheme.shapes.medium)
            .then(clickable)
            .then(description)
            .padding(horizontal = DeckTheme.spacing.sm),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * Image → named icon → glyph → label: the v1.3 precedence. Inside a button the button carries the
 * name ([iconFaceName]), so it passes [iconDescription] = null and the picture is decorative.
 */
@Composable
internal fun StripFace(
    item: StripItem,
    images: Map<String, ByteArray>,
    iconSize: Dp = DeckTheme.sizes.icon,
    iconDescription: String? = item.label.ifBlank { item.id },
) {
    val image by rememberDecodedImage(item.imageHash, item.imageHash?.let(images::get))
    val bitmap = image
    val symbol = deckSymbol(item.iconName)
    when {
        bitmap != null -> Image(bitmap, iconDescription, contentScale = ContentScale.Fit, modifier = Modifier.size(maxOf(iconSize, DeckTheme.sizes.stripIcon)))
        symbol != null -> DeckIcon(symbol, iconDescription, tint = DeckTheme.colors.textPrimary, size = iconSize)
        item.glyph != null -> DeckText(item.glyph!!, style = DeckTheme.typography.heading, color = DeckTheme.colors.textPrimary)
        else -> DeckText(item.label, style = DeckTheme.typography.label, color = DeckTheme.colors.textPrimary, maxLines = 1)
    }
}

/**
 * The name a button needs when its face is a picture (image or named icon): a text face names the
 * button itself, a picture can't (F22: VoiceOver read a bare "button").
 */
internal fun StripItem.iconFaceName(images: Map<String, ByteArray>, unnamed: String): String? {
    val pictureFace = imageHash?.let(images::containsKey) == true || deckSymbol(iconName) != null
    if (!pictureFace) return null
    // Never the id: it is a wire identifier (it can be a generated token like "k_3f9a"), not a name.
    return label.ifBlank { null } ?: readableIconName(iconName) ?: unnamed
}

/** A symbol name as words for a screen reader ("play-pause" → "Play pause"), or null when there is none. */
internal fun readableIconName(name: String?): String? = name
    ?.split('-', '_', '.', ' ')
    ?.filter(String::isNotBlank)
    ?.joinToString(" ")
    ?.lowercase()
    ?.replaceFirstChar(Char::uppercaseChar)
    ?.ifBlank { null }

/** The symbol [name], decorative (the surface carries the name), or [description] as text without the symbol. */
@Composable
private fun StripIcon(name: String, description: String) {
    val symbol = deckSymbol(name)
    if (symbol != null) DeckIcon(symbol, contentDescription = null, tint = DeckTheme.colors.textPrimary)
    else DeckText(description, style = DeckTheme.typography.label, color = DeckTheme.colors.textPrimary)
}

private const val SLIDER_IDLE_COLLAPSE_MS = 3_000L
private const val PERCENT = 100
private const val SLIDE_FRACTION = 6
private const val QUICK_SLIDE_DETENT = 0.05f
