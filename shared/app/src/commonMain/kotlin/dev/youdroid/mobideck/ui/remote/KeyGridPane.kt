package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.ui.platform.DeckBackHandler
import dev.youdroid.mobideck.platform.LocalPlatformServices
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.util.lerp
import kotlin.math.absoluteValue
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.min
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckKeyPlaceholder
import dev.youdroid.mobideck.designsystem.component.DeckKeyStatus
import dev.youdroid.mobideck.designsystem.component.DeckPageIndicator
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.KeyStateOverride
import dev.youdroid.mobideck.domain.remote.RemoteKey
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile
import dev.youdroid.mobideck.domain.remote.StripPosition

/**
 * The deck, full screen like the hardware: keys take every pixel the grid can use, and the
 * controls (disconnect, status, pages) live in a slim rail on the long side's leftover space —
 * right edge in landscape, bottom edge in portrait. Swipe sideways to change pages.
 */
@Composable
internal fun KeyGridPane(state: RemoteDeckUiState, actions: RemoteDeckActions, relay: RelayUiState = RelayUiState()) {
    val profile = state.connection.profileOrNull()
    val cutout = WindowInsets.displayCutout
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    // In landscape the rail goes on the camera side: the rail's ends are free, so the cutout band
    // (otherwise dead space beside the keys) holds the rail instead of pushing the keys inward.
    val railOnStart = cutout.getLeft(density, direction) > cutout.getRight(density, direction)
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var relayOpen by rememberSaveable { mutableStateOf(false) }
    var menuFor by rememberSaveable { mutableStateOf<String?>(null) }
    DeckBackHandler(enabled = settingsOpen) { settingsOpen = false }
    val trackpad = rememberTrackpadMode(state)
    val webcam = rememberWebcamMode(state) // v1.5: one rail mode at a time (opening one closes the other)
    val modes = RailModes(trackpad, webcam)
    CloseModesOnSwitch(state.activeComputerId, modes)
    // v1.6: with two or more computers the tabs get their own strip; with one, "+" sits in the rail.
    val multiple = state.computers.size > 1
    val openRelay = {
        settingsOpen = false
        relayOpen = true
    }
    // Clipboard and file relay between computers (Android: dataSync foreground service; iOS: while
    // open, plus a UIKit background task to finish an in-flight transfer). Running transfers stay
    // visible and cancellable.
    val canShare = LocalPlatformServices.current.capabilities.relayFileTransfer && relay.routes.isNotEmpty()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth >= maxHeight
        val rail = @Composable {
            DeckRail(state, profile?.visiblePages?.size ?: 0, actions, landscape, onSettings = { settingsOpen = true }, modes = modes, onAddComputer = actions.computers.onAdd.takeUnless { multiple })
        }
        val tabs = @Composable {
            if (multiple) {
                ComputerTabsStrip(
                    state.computers,
                    state.activeComputerId,
                    vertical = landscape,
                    actions = actions.computers,
                    onMenu = { menuFor = it },
                    onClipboard = openRelay.takeIf { canShare },
                )
            }
        }
        val deck = @Composable { modifier: Modifier ->
            Box(modifier) {
                ComputerSwitch(state, Modifier.fillMaxSize()) { shown, isCurrent ->
                    val shownProfile = shown.connection.profileOrNull()
                    when {
                        shownProfile == null -> ComputerStatusPane(shown, actions)
                        isCurrent && webcam.isOpen -> WebcamRoute(onClose = webcam::close, modifier = Modifier.fillMaxSize())
                        isCurrent && trackpad.isOpen -> TrackpadPane(shown.serverFeatures, actions.trackpad, trackpad::close, Modifier.fillMaxSize())
                        else -> DeckArea(shown, shownProfile, actions, Modifier.fillMaxSize())
                    }
                }
                TransferBanner(relay, actions.relay, onOpen = openRelay, modifier = Modifier.align(Alignment.TopCenter).padding(DeckTheme.spacing.sm))
                if (settingsOpen) {
                    DeckSettingsPanel(
                        stripPosition = state.stripPosition,
                        onStripPositionChange = actions.onStripPositionChange,
                        hapticStrength = state.hapticStrength,
                        onHapticStrengthChange = actions.onHapticStrengthChange,
                        releaseClick = state.releaseClick,
                        onReleaseClickChange = actions.onReleaseClickChange,
                        onDismiss = { settingsOpen = false },
                        followFrontmostApp = state.followFrontmostApp,
                        onFollowFrontmostAppChange = actions.onFollowFrontmostAppChange,
                        profileSwitcher = state.profileSwitcher(),
                        onSelectProfile = actions.onSelectProfile,
                        onOpenRelay = openRelay.takeIf { canShare || relay.transfers.isNotEmpty() },
                    )
                }
                if (relayOpen) RelayPanel(relay, actions.relay, onDismiss = { relayOpen = false })
                menuFor?.let { id -> state.computers.firstOrNull { it.id == id } }?.let { computer ->
                    ComputerMenu(
                        computer,
                        onDisconnect = {
                            menuFor = null
                            actions.computers.onDisconnect(computer.id)
                        },
                        onForget = {
                            menuFor = null
                            actions.computers.onForget(computer.id)
                        },
                        onDismiss = { menuFor = null },
                    )
                }
            }
        }
        // The tabs sit on the deck side of the rail: in landscape the rail's middle may be under the
        // camera cutout, so the tab column stays out of that band.
        if (landscape) {
            val keySide = if (railOnStart) WindowInsetsSides.End else WindowInsetsSides.Start
            Row(Modifier.fillMaxSize()) {
                if (railOnStart) {
                    rail()
                    tabs()
                }
                deck(Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(cutout.only(keySide + WindowInsetsSides.Vertical)))
                if (!railOnStart) {
                    tabs()
                    rail()
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                deck(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(cutout))
                tabs()
                rail()
            }
        }
    }
}

/**
 * v1.6: switching computers swaps the deck with a short fade-and-zoom (DeckMotion). The outgoing
 * deck keeps drawing its own computer's last state while it fades, never the new one's.
 */
@Composable
private fun ComputerSwitch(
    state: RemoteDeckUiState,
    modifier: Modifier,
    content: @Composable (shown: RemoteDeckUiState, isCurrent: Boolean) -> Unit,
) {
    val lastStates = remember { HashMap<String?, RemoteDeckUiState>() }
    SideEffect { lastStates[state.activeComputerId] = state }
    val contentMs = DeckTheme.motion.contentDurationMs
    val awayScale = DeckTheme.motion.pageAwayScale
    AnimatedContent(
        targetState = state.activeComputerId,
        transitionSpec = {
            (fadeIn(tween(contentMs)) + scaleIn(tween(contentMs), initialScale = awayScale))
                .togetherWith(fadeOut(tween(contentMs / 2)))
        },
        modifier = modifier,
        label = "computerSwitch",
    ) { id ->
        val isCurrent = id == state.activeComputerId
        content(if (isCurrent) state else lastStates[id] ?: state, isCurrent)
    }
}

/** A rail mode belongs to the computer it was opened for: switching tabs returns to the keys. */
@Composable
private fun CloseModesOnSwitch(activeId: String?, modes: RailModes) {
    var lastActive by rememberSaveable { mutableStateOf(activeId) }
    LaunchedEffect(activeId) {
        if (lastActive == activeId) return@LaunchedEffect // first composition or rotation: keep the mode
        modes.trackpad.close()
        modes.webcam.close()
        lastActive = activeId
    }
}

@Composable
private fun DeckArea(state: RemoteDeckUiState, profile: RemoteProfile, actions: RemoteDeckActions, modifier: Modifier) {
    val connection = state.connection
    val online = connection is ConnectionState.Connected
    // "Hidden" removes the strip (and its expand mode) entirely; the keys get the space.
    val strip = state.strip?.takeIf { state.stripPosition != StripPosition.Hidden }
    val stripOnTop = state.stripPosition == StripPosition.Top
    // Expand mode: the Touch Bar takes over the deck area (keys slide away), for when it's what
    // you're using. Survives rotation; drops back to keys if the desktop stops sending a strip.
    var barExpanded by rememberSaveable { mutableStateOf(false) }
    if (strip == null && barExpanded) barExpanded = false
    DeckBackHandler(enabled = barExpanded) { barExpanded = false }
    val contentMs = DeckTheme.motion.contentDurationMs
    val awayScale = DeckTheme.motion.pageAwayScale

    AnimatedContent(
        targetState = barExpanded && strip != null,
        transitionSpec = {
            // Expanding: the bar rises from the bottom while the keys recede; collapsing reverses.
            val enter = fadeIn(tween(contentMs)) + slideInVertically(tween(contentMs)) { if (targetState) it / EXPAND_SLIDE_FRACTION else -it / EXPAND_SLIDE_FRACTION }
            val exit = fadeOut(tween(contentMs / 2)) + scaleOut(tween(contentMs), targetScale = awayScale)
            enter.togetherWith(exit)
        },
        modifier = modifier,
        label = "touchBarExpand",
    ) { expanded ->
        if (expanded && strip != null) {
            TouchBarExpanded(
                strip = strip,
                images = state.keyImages,
                enabled = online,
                onPress = actions.onKeyPressed,
                onSlide = actions.onSlide,
                onCollapse = { barExpanded = false },
                modifier = Modifier.padding(DeckTheme.spacing.sm),
            )
        } else {
            Column(Modifier.fillMaxSize().padding(DeckTheme.spacing.sm), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
                val bar = @Composable {
                    if (strip != null) {
                        TouchStripBar(
                            strip = strip,
                            images = state.keyImages,
                            enabled = online,
                            onPress = actions.onKeyPressed,
                            onSlide = actions.onSlide,
                            onExpandBar = { barExpanded = true },
                        )
                    }
                }
                if (stripOnTop) bar()
                Box(Modifier.weight(1f).fillMaxWidth()) { KeysWithBanner(state, profile, online, actions) }
                if (!stripOnTop) bar()
            }
        }
    }
}

private const val EXPAND_SLIDE_FRACTION = 4

@Composable
private fun BoxScope.KeysWithBanner(
    state: RemoteDeckUiState,
    profile: RemoteProfile,
    online: Boolean,
    actions: RemoteDeckActions,
) {
    val connection = state.connection
    if (profile.visiblePages.isEmpty()) {
        DeckText(
            stringResource(Res.string.remote_empty_profile),
            modifier = Modifier.align(Alignment.Center),
            color = DeckTheme.colors.textSecondary,
        )
    } else {
        FolderAwareDeck(state, profile, actions, pager = { PagedKeyGrid(state, profile, online, actions) }) { folder ->
            KeyGrid(
                folder, profile.columns, profile.rows, state.keyFeedback, state.keyImages, online, actions.onKeyPressed,
                keyStates = state.keyStates,
                keyInput = rememberKeyGestureInput(state.serverFeatures, online, actions.onKeyPressed, actions.onKeyGesture),
            )
        }
    }
    // Messages float over the keys instead of pushing them down.
    val banner = when {
        connection is ConnectionState.Reconnecting ->
            stringResource(Res.string.remote_reconnecting, connection.serverName) to DeckBannerTone.Warning
        state.keyFeedback.containsValue(KeyFeedback.Failure) ->
            (state.pressError ?: stringResource(Res.string.remote_press_failed)) to DeckBannerTone.Error
        else -> null
    }
    if (banner != null) {
        DeckBanner(
            banner.first,
            tone = banner.second,
            modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = DeckTheme.sizes.contentMaxWidth),
        )
    }
}

@Composable
private fun PagedKeyGrid(state: RemoteDeckUiState, profile: RemoteProfile, online: Boolean, actions: RemoteDeckActions) {
    val pages = profile.visiblePages // v1.4: folder pages are not part of the swipe
    val pageCount = pages.size
    val pager = rememberPagerState(initialPage = state.pageIndex.coerceIn(0, pageCount - 1)) { pageCount }
    val onPageSelected by rememberUpdatedState(actions.onPageSelected)
    // ViewModel → pager (rail buttons, reconnect clamping) …
    LaunchedEffect(state.pageIndex, pageCount) {
        val target = state.pageIndex.coerceIn(0, pageCount - 1)
        if (pager.currentPage != target) pager.animateScrollToPage(target)
    }
    // … and pager → ViewModel (swipes), once a swipe settles.
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { onPageSelected(it) }
    }
    HorizontalPager(
        state = pager,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = pageCount > 1,
        pageSpacing = DeckTheme.spacing.lg,
        key = { pages[it].id },
    ) { index ->
        val motion = DeckTheme.motion
        KeyGrid(
            modifier = Modifier.graphicsLayer {
                val offset = ((pager.currentPage - index) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                val scale = lerp(1f, motion.pageAwayScale, offset)
                scaleX = scale
                scaleY = scale
                alpha = lerp(1f, motion.pageAwayAlpha, offset)
            },
            page = pages[index],
            columns = profile.columns,
            rows = profile.rows,
            feedback = state.keyFeedback,
            images = state.keyImages,
            enabled = online,
            onKeyPressed = actions.onKeyPressed,
            keyStates = state.keyStates,
            keyInput = rememberKeyGestureInput(state.serverFeatures, online, actions.onKeyPressed, actions.onKeyGesture),
        )
    }
}

@Composable
internal fun KeyGrid(
    page: RemotePage,
    columns: Int,
    rows: Int,
    feedback: Map<String, KeyFeedback>,
    images: Map<String, ByteArray>,
    enabled: Boolean,
    onKeyPressed: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyStates: Map<String, KeyStateOverride> = emptyMap(),
    keyInput: KeyInputFactory = { null },
) {
    val gap = DeckTheme.spacing.sm
    val keyMax = DeckTheme.sizes.keyMax
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // A 5×3 deck on a portrait phone leaves most of the screen empty, so reflow to 3×5 when
        // that gives bigger keys. Keys keep their reading order (slot n stays the n-th key).
        val grid = bestGrid(columns, rows, maxWidth.value, maxHeight.value, gap.value)
        val cellWidth = cellSize(maxWidth, grid.columns, gap)
        val cellHeight = cellSize(maxHeight, grid.rows, gap)
        // As big as the space allows. Keys may grow a little wider than tall to use a wide
        // screen, but never so much that they stop reading as keys.
        val keyHeight = minOf(cellHeight, cellWidth * MAX_KEY_ASPECT, keyMax)
        val keyWidth = min(cellWidth, keyHeight * MAX_KEY_ASPECT)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            repeat(grid.rows) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    repeat(grid.columns) { column ->
                        val key = page.keyAt(row * grid.columns + column)
                        Box(Modifier.size(keyWidth, keyHeight)) {
                            if (key == null) {
                                DeckKeyPlaceholder(Modifier.fillMaxSize())
                            } else {
                                RemoteKeyButton(key, images, feedback[key.id], enabled, onKeyPressed, keyStates[key.id], keyInput(key))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The rail's full-area modes (v1.4 trackpad, v1.5 webcam); at most one is open. */
@Stable
private class RailModes(val trackpad: TrackpadMode, val webcam: WebcamMode)

/** Disconnect + connection status at one end, page navigation in the middle. [onAddComputer]: the single-computer "+". */
@Composable
private fun DeckRail(
    state: RemoteDeckUiState,
    pageCount: Int,
    actions: RemoteDeckActions,
    vertical: Boolean,
    onSettings: () -> Unit,
    modes: RailModes,
    onAddComputer: (() -> Unit)?,
) {
    val spacing = DeckTheme.spacing
    val railModifier = Modifier.background(DeckTheme.colors.surface)
    // The spacer comes from the Row/Column scope so it can take the remaining space.
    val content: @Composable (flexSpace: @Composable () -> Unit) -> Unit = { flexSpace ->
        // Ends only: in landscape the middle of the rail may sit under the camera hole.
        DeckIconButton(DeckIcons.Power, stringResource(Res.string.remote_disconnect), onClick = actions.onDisconnect)
        ConnectionDot(state.connection)
        if (onAddComputer != null) AddComputerButton(onAddComputer)
        DeckIconButton(DeckIcons.Settings, stringResource(Res.string.remote_settings), onClick = onSettings)
        TrackpadRailButton(modes.trackpad, onOpen = modes.webcam::close)
        WebcamRailButton(modes.webcam, onOpen = modes.trackpad::close)
        flexSpace()
        if (pageCount > 1) {
            val index = state.pageIndex
            DeckIconButton(
                DeckIcons.ChevronRight,
                stringResource(Res.string.remote_previous_page),
                onClick = { actions.onPageSelected(index - 1) },
                enabled = index > 0,
                modifier = Modifier.rotate(if (vertical) -90f else 180f),
            )
            DeckPageIndicator(
                pageCount = pageCount,
                selectedIndex = index,
                orientation = if (vertical) Orientation.Vertical else Orientation.Horizontal,
            )
            DeckIconButton(
                DeckIcons.ChevronRight,
                stringResource(Res.string.remote_next_page),
                onClick = { actions.onPageSelected(index + 1) },
                enabled = index < pageCount - 1,
                modifier = Modifier.rotate(if (vertical) 90f else 0f),
            )
            if (!vertical) flexSpace()
        }
    }
    if (vertical) {
        Column(
            railModifier.fillMaxHeight().width(DeckTheme.sizes.deckRail).padding(vertical = spacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) { content { Spacer(Modifier.weight(1f)) } }
    } else {
        Row(
            railModifier.fillMaxWidth().height(DeckTheme.sizes.deckRail).padding(horizontal = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) { content { Spacer(Modifier.weight(1f)) } }
    }
}

/** Green while live, amber while reconnecting — the hardware's status LED. */
@Composable
private fun ConnectionDot(connection: ConnectionState) {
    val online = connection is ConnectionState.Connected
    val color = if (online) DeckTheme.colors.success else DeckTheme.colors.warning
    val description = when (connection) {
        is ConnectionState.Connected -> stringResource(Res.string.remote_status_connected, connection.serverName)
        is ConnectionState.Reconnecting -> stringResource(Res.string.remote_reconnecting, connection.serverName)
        else -> ""
    }
    Box(
        Modifier
            .size(DeckTheme.sizes.statusDot)
            .background(color, DeckTheme.shapes.pill)
            .semantics { contentDescription = description },
    )
}

@Composable
private fun RemoteKeyButton(
    key: RemoteKey,
    images: Map<String, ByteArray>,
    feedback: KeyFeedback?,
    enabled: Boolean,
    onKeyPressed: (String) -> Unit,
    override: KeyStateOverride?,
    input: ((MutableInteractionSource) -> Modifier)? = null,
) {
    // v1.4 (T1): live state (label, caption, gauge, badge, lit toggle) is drawn by KeyStateDeckKey.
    KeyStateDeckKey(
        key = key,
        override = override,
        images = images,
        background = key.backgroundRgb?.let(::opaque),
        status = when (feedback) {
            null -> DeckKeyStatus.Idle
            KeyFeedback.Pending -> DeckKeyStatus.Pending
            KeyFeedback.Success -> DeckKeyStatus.Success
            KeyFeedback.Failure -> DeckKeyStatus.Failure
        },
        enabled = enabled,
        onPress = { onKeyPressed(key.id) },
        modifier = Modifier.fillMaxSize(),
        input = input,
    )
}

private fun cellSize(available: Dp, count: Int, gap: Dp): Dp = (available - gap * (count - 1)) / count

/** Widest a key may get relative to its height (and vice versa in portrait). */
private const val MAX_KEY_ASPECT = 1.25f

/** Profile colours are 0xRRGGBB user content; Compose wants ARGB. */
private fun opaque(rgb: Int): Color = Color(OPAQUE_ALPHA or rgb)

private const val OPAQUE_ALPHA = 0xFF shl 24
