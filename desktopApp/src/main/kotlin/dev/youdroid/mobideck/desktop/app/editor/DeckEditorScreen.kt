package dev.youdroid.mobideck.desktop.app.editor

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.min
import dev.youdroid.mobideck.designsystem.component.DeckBanner
import dev.youdroid.mobideck.designsystem.component.DeckBannerTone
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckFolderBar
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckKey
import dev.youdroid.mobideck.designsystem.component.DeckKeyPlaceholder
import dev.youdroid.mobideck.designsystem.component.DeckSpinner
import dev.youdroid.mobideck.designsystem.component.DeckTabs
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.foundation.rememberDeckIndication
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.desktop.app.common.ScreenFrame
import dev.youdroid.mobideck.desktop.server.images.KeyImage
import kotlin.math.roundToInt
import org.jetbrains.skia.Image

/**
 * The deck editor: page tabs (folders open through their key, with a breadcrumb bar), the key grid
 * drawn with the phone's own [DeckKey], a key inspector beside it, and in-window dialogs (text
 * prompt, icon chooser, action picker). Keys move by drag-and-drop (onto a folder key = into the
 * folder) or with the inspector's "Move to".
 *
 * [actionPicker] is the ACTIONS agent's picker: it gets the open [ActionPickTarget] and saves through
 * `DeckEditorViewModel.applyPicked` / closes through `closePicker`. Null shows the stand-in
 * [QuickPickerDialog].
 */
@Composable
fun DeckEditorScreen(
    state: DeckEditorUiState,
    actions: DeckEditorActions,
    modifier: Modifier = Modifier,
    actionPicker: (@Composable (ActionPickTarget) -> Unit)? = null,
    /** False while a side panel is docked in the inspector's place (DeckWorkspace), so the grid keeps its room. */
    showInspector: Boolean = true,
    /** STRIP-FOLLOW: the Follow panel ([FollowPanel]) under the grid. */
    follow: @Composable () -> Unit = {},
) {
    Box(modifier.fillMaxSize()) {
        ScreenFrame(
            title = "Deck",
            subtitle = state.deckName.ifEmpty { null },
            scrollable = false,
            actions = {
                if (!state.loading && state.unavailable == null) DeckButton(OPEN_FILE_LABEL, onClick = actions::openDeckFile, variant = DeckButtonVariant.Ghost)
                if (state.toolbar != null) {
                    DeckButton("New page", onClick = actions::askNewPage, variant = DeckButtonVariant.Secondary, enabled = state.toolbar.canAddPage)
                }
            },
        ) {
            state.notice?.let { NoticeBanner(it, actions::dismissNotice) }
            when {
                state.loading -> DeckSpinner(contentDescription = "Loading the deck")
                state.unavailable != null -> UnavailableBanner(state.unavailable, state.unavailablePath, actions)
                else -> EditorBody(state, actions, showInspector, follow)
            }
        }
        EditorDialogs(state, actions, actionPicker)
    }
}

/** The deck can't be edited: why, then "Open profile.json" (when there is a file) and Reload, like the reference's #deck-error. */
@Composable
private fun UnavailableBanner(message: String, path: String?, actions: DeckEditorActions) {
    DeckBanner(
        if (path == null) message else "$message\n$path",
        tone = DeckBannerTone.Error,
        action = {
            Row(horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.xs)) {
                if (path != null) DeckButton(OPEN_FILE_LABEL, onClick = actions::openDeckFile, variant = DeckButtonVariant.Secondary)
                DeckButton("Reload", onClick = actions::reload, variant = DeckButtonVariant.Secondary)
            }
        },
    )
}

/** renderer.ts' label for the active deck's file, whichever deck it is. */
private const val OPEN_FILE_LABEL = "Open profile.json"

@Composable
private fun NoticeBanner(notice: EditorNotice, onDismiss: () -> Unit) {
    val tone = when (notice.tone) {
        NoticeTone.Info -> DeckBannerTone.Info
        NoticeTone.Warning -> DeckBannerTone.Warning
        NoticeTone.Error -> DeckBannerTone.Error
    }
    DeckBanner(notice.message, tone = tone, action = { DeckButton("Dismiss", onClick = onDismiss, variant = DeckButtonVariant.Ghost) })
}

@Composable
private fun EditorBody(state: DeckEditorUiState, actions: DeckEditorActions, showInspector: Boolean, follow: @Composable () -> Unit) {
    val spacing = DeckTheme.spacing
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(spacing.lg)) {
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(spacing.md)) {
            val tabs = state.tabs
            DeckTabs(
                tabs = tabs.map { it.name },
                selectedIndex = tabs.indexOfFirst { it.id == state.selectedTabId }.coerceAtLeast(0),
                onSelect = { actions.selectPage(tabs[it].id) },
                previousGlyph = null,
                nextGlyph = null,
            )
            if (state.folderPath.isNotEmpty()) {
                DeckFolderBar(
                    path = state.folderPath,
                    backDescription = "Back to ${state.folderPath.getOrNull(state.folderPath.lastIndex - 1) ?: "the deck"}",
                    onBack = actions::leaveFolder,
                )
            }
            state.toolbar?.let { PageToolbarRow(it, state.busy, actions) }
            KeyGrid(state, actions, Modifier.weight(1f).fillMaxWidth())
            state.toolbar?.let { DeckText(it.info, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary, maxLines = 1) }
            follow()
        }
        if (showInspector) KeyInspectorPanel(state, actions, Modifier.width(DeckTheme.sizes.inspectorPanel).fillMaxHeight())
    }
}

@Composable
private fun PageToolbarRow(toolbar: PageToolbar, busy: Boolean, actions: DeckEditorActions) {
    val spacing = DeckTheme.spacing
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
        if (!toolbar.isFolder) {
            DeckButton("Rename", onClick = actions::askRenamePage, variant = DeckButtonVariant.Ghost, enabled = !busy)
        }
        DeckButton("New folder", onClick = actions::askNewFolder, variant = DeckButtonVariant.Ghost, enabled = toolbar.canAddFolder && !busy)
        DeckButton(
            if (toolbar.isFolder) "Delete folder" else "Delete page",
            onClick = actions::deleteCurrentPage,
            variant = DeckButtonVariant.Ghost,
            enabled = !busy && toolbar.canDeletePage,
        )
    }
}

/** What is being dragged, and where the pointer is (grid-local px). */
private data class DragState(val keyId: String, val origin: Offset, val pointer: Offset)

@Composable
private fun KeyGrid(state: DeckEditorUiState, actions: DeckEditorActions, modifier: Modifier) {
    val pageId = state.selectedPageId ?: return
    if (state.columns == 0 || state.rows == 0) return
    val gap = DeckTheme.spacing.sm
    BoxWithConstraints(modifier) {
        val side = keySide(maxWidth, maxHeight, state.columns, state.rows, gap, DeckTheme.sizes.keyMax)
        val density = LocalDensity.current
        val sidePx = with(density) { side.toPx() }
        val gapPx = with(density) { gap.toPx() }
        var drag by remember(pageId) { mutableStateOf<DragState?>(null) }
        val cells by rememberUpdatedState(state.cells)
        val currentActions by rememberUpdatedState(actions)
        val hoverSlot = drag?.let { slotAt(it.pointer.x, it.pointer.y, state.columns, state.rows, sidePx, gapPx) }

        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            state.cells.chunked(state.columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { cell ->
                        val origin = Offset((cell.slot % state.columns) * (sidePx + gapPx), (cell.slot / state.columns) * (sidePx + gapPx))
                        val dragged = drag?.keyId != null && drag?.keyId == cell.keyId
                        val target = hoverSlot == cell.slot && !dragged
                        val cellModifier = Modifier
                            .size(side)
                            .graphicsLayer { alpha = if (dragged) DRAGGED_ALPHA else 1f }
                            .then(if (target) Modifier.border(DeckTheme.sizes.keyFeedbackStroke, DeckTheme.colors.accent, DeckTheme.shapes.large) else Modifier)
                        if (cell.keyId == null) {
                            EmptySlot(cell.slot, selected = state.selectedSlot == cell.slot, onClick = { actions.selectSlot(cell.slot) }, modifier = cellModifier)
                        } else {
                            val keyId = cell.keyId
                            EditorKey(
                                cell = cell,
                                selected = state.selectedKeyId == keyId,
                                onClick = { if (cell.folder != null && state.selectedKeyId == keyId) actions.openFolder(keyId) else actions.selectKey(keyId) },
                                modifier = cellModifier.pointerInput(keyId, origin) {
                                    detectDragGestures(
                                        onDragStart = { at -> drag = DragState(keyId, origin, origin + at) },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            drag = drag?.let { it.copy(pointer = it.pointer + amount) }
                                        },
                                        onDragEnd = {
                                            val end = drag
                                            drag = null
                                            val slot = end?.let { slotAt(it.pointer.x, it.pointer.y, state.columns, state.rows, sidePx, gapPx) }
                                            val over = slot?.let { s -> cells.firstOrNull { it.slot == s } }
                                            if (over != null) currentActions.drop(keyId, DropTarget(pageId, over))
                                        },
                                        onDragCancel = { drag = null },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
        // The key under the pointer while dragging.
        drag?.let { current ->
            val cell = state.cells.firstOrNull { it.keyId == current.keyId } ?: return@let
            val half = sidePx / 2
            EditorKey(
                cell = cell,
                selected = false,
                onClick = {},
                modifier = Modifier
                    .offset { IntOffset((current.pointer.x - half).roundToInt(), (current.pointer.y - half).roundToInt()) }
                    .size(side)
                    .graphicsLayer { alpha = GHOST_ALPHA },
            )
        }
    }
}

/** The largest square key that fits [columns] × [rows] in the space, capped at the phone's key size. */
private fun keySide(width: Dp, height: Dp, columns: Int, rows: Int, gap: Dp, max: Dp): Dp {
    val byWidth = (width - gap * (columns - 1)) / columns
    val byHeight = (height - gap * (rows - 1)) / rows
    return min(min(byWidth, byHeight), max)
}

@Composable
private fun EditorKey(cell: KeyCell, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val bitmap = rememberKeyBitmap(cell.image)
    DeckKey(
        label = cell.label,
        onPress = onClick,
        modifier = modifier.then(
            if (selected) Modifier.border(DeckTheme.sizes.focusRingWidth, DeckTheme.colors.focusRing, DeckTheme.shapes.large) else Modifier,
        ),
        glyph = cell.glyph,
        image = bitmap,
        icon = deckSymbol(cell.icon),
        background = cell.background?.let(::userColour),
        badge = cell.marks,
    )
}

@Composable
private fun EmptySlot(slot: Int, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val shape = DeckTheme.shapes.large
    Box(
        modifier
            .then(if (selected) Modifier.border(DeckTheme.sizes.focusRingWidth, DeckTheme.colors.focusRing, shape) else Modifier)
            .clickable(interactionSource = null, indication = rememberDeckIndication(shape), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Empty key ${slot + 1}: add an app or action" },
        contentAlignment = Alignment.Center,
    ) {
        DeckKeyPlaceholder(Modifier.fillMaxSize())
        DeckIcon(DeckIcons.Plus, contentDescription = null, tint = if (selected) DeckTheme.colors.accent else DeckTheme.colors.textMuted)
    }
}

/** Decodes a key picture once per image. */
@Composable
internal fun rememberKeyBitmap(image: KeyImage?): ImageBitmap? = remember(image) {
    image?.let { runCatching { Image.makeFromEncoded(it.png).toComposeImageBitmap() }.getOrNull() }
}

/** "#RRGGBB" (validated by the profile loader) → an opaque colour: user content, not styling. */
internal fun userColour(hex: String): Color? = hex.removePrefix("#").toLongOrNull(radix = 16)?.let { Color(0xFF000000 or it) }

private const val DRAGGED_ALPHA = 0.35f
private const val GHOST_ALPHA = 0.9f
