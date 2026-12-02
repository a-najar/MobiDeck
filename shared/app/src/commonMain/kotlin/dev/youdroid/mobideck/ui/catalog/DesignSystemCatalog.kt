package dev.youdroid.mobideck.ui.catalog

import androidx.compose.foundation.background
import dev.youdroid.mobideck.designsystem.component.DeckProgressBar
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.tooling.preview.Preview
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckDivider
import dev.youdroid.mobideck.designsystem.component.DeckHint
import dev.youdroid.mobideck.designsystem.component.DeckHintBar
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckKey
import dev.youdroid.mobideck.designsystem.component.DeckKeyStatus
import dev.youdroid.mobideck.designsystem.component.DeckListRow
import dev.youdroid.mobideck.designsystem.component.DeckPageIndicator
import dev.youdroid.mobideck.designsystem.component.DeckFolderBar
import dev.youdroid.mobideck.designsystem.component.DeckSectionHeader
import dev.youdroid.mobideck.designsystem.component.DeckSurface
import dev.youdroid.mobideck.designsystem.component.DeckTabs
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.component.DeckTile
import dev.youdroid.mobideck.designsystem.component.DeckToggleRow
import dev.youdroid.mobideck.designsystem.component.DeckScaffold
import dev.youdroid.mobideck.designsystem.component.DeckTopBar
import dev.youdroid.mobideck.designsystem.icon.DECK_SYMBOL_NAMES
import dev.youdroid.mobideck.designsystem.icon.DeckIcons
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme

private val SampleTiles = listOf("Starfall", "Ironvale", "Neon Drift", "Quiet Harbor", "Hollow Peak")

/** Stand-in for a key colour a desktop profile sends (user content, not a theme colour). */
private val SampleUserColor = Color(0xFFC9303A)

/**
 * Living catalog of the Deck design system — every component in its real context. It is the
 * app's start screen until feature screens exist; keep it updated when a component is added.
 */
@Composable
fun DesignSystemCatalog(modifier: Modifier = Modifier) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        stringResource(Res.string.catalog_tab_home),
        stringResource(Res.string.catalog_tab_library),
        stringResource(Res.string.catalog_tab_components),
    )
    DeckScaffold(
        modifier = modifier,
        topBar = {
            Column {
                DeckTopBar(title = stringResource(Res.string.app_name)) {
                    DeckIconButton(DeckIcons.Search, stringResource(Res.string.action_search), onClick = {})
                    DeckIconButton(DeckIcons.Power, stringResource(Res.string.action_power), onClick = {})
                }
                DeckTabs(tabs = tabs, selectedIndex = selectedTab, onSelect = { selectedTab = it })
            }
        },
        bottomBar = {
            DeckHintBar(
                listOf(
                    DeckHint("A", stringResource(Res.string.hint_select)),
                    DeckHint("B", stringResource(Res.string.hint_back), onClick = { selectedTab = 0 }),
                    DeckHint("☰", stringResource(Res.string.hint_menu)),
                ),
            )
        },
    ) {
        CatalogContent()
    }
}

@Composable
private fun CatalogContent() {
    val spacing = DeckTheme.spacing
    var wifiOn by rememberSaveable { mutableStateOf(true) }
    var overlayOn by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = spacing.lg),
        verticalArrangement = Arrangement.spacedBy(spacing.lg),
    ) {
        item {
            // Remote-deck pieces: keys with a named icon (one carrying a user colour as the accent
            // bar), a label-only key mid-feedback, and the page dots.
            Row(Modifier.padding(horizontal = spacing.lg), horizontalArrangement = Arrangement.spacedBy(spacing.md), verticalAlignment = Alignment.CenterVertically) {
                DeckKey(label = "Play/Pause", icon = deckSymbol("play-pause"), onPress = {}, modifier = Modifier.size(DeckTheme.sizes.tileWidth))
                DeckKey(label = "Mute", icon = deckSymbol("mute"), background = SampleUserColor, onPress = {}, modifier = Modifier.size(DeckTheme.sizes.tileWidth))
                DeckKey(label = "Say hi", onPress = {}, status = DeckKeyStatus.Success, modifier = Modifier.size(DeckTheme.sizes.tileWidth))
                DeckPageIndicator(pageCount = 3, selectedIndex = 1)
            }
        }
        item {
            // v1.4 live state: a gauge with a caption, a lit toggle, and a count badge.
            Row(Modifier.padding(horizontal = spacing.lg), horizontalArrangement = Arrangement.spacedBy(spacing.md), verticalAlignment = Alignment.CenterVertically) {
                DeckKey(label = "CPU", icon = deckSymbol("cpu"), caption = "37%", gauge = 0.37f, onPress = {}, modifier = Modifier.size(DeckTheme.sizes.tileWidth))
                DeckKey(label = "Muted", icon = deckSymbol("mic-off"), lit = true, onPress = {}, modifier = Modifier.size(DeckTheme.sizes.tileWidth))
                DeckKey(label = "Mail", icon = deckSymbol("mail"), caption = "12 unread", badge = "12", onPress = {}, modifier = Modifier.size(DeckTheme.sizes.tileWidth))
            }
            // v1.4: the bar over an open folder (back + breadcrumb).
            DeckFolderBar(path = listOf("Main", "Tools", "Git"), backDescription = "Leave folder", onBack = {}, modifier = Modifier.padding(horizontal = spacing.lg))
            // v1.6: a relayed transfer's progress.
            DeckProgressBar(progress = 0.42f, modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.sm))
        }
        item { DeckSectionHeader(stringResource(Res.string.catalog_section_symbols), Modifier.padding(horizontal = spacing.lg)) }
        item { DeckSymbolGrid(Modifier.padding(horizontal = spacing.lg)) }
        item { DeckSectionHeader(stringResource(Res.string.catalog_section_recent), Modifier.padding(horizontal = spacing.lg)) }
        item { RecentShelf() }
        item { DeckSectionHeader(stringResource(Res.string.catalog_section_quick_settings), Modifier.padding(horizontal = spacing.lg)) }
        item {
            QuickSettings(
                wifiOn = wifiOn,
                onWifiChange = { wifiOn = it },
                overlayOn = overlayOn,
                onOverlayChange = { overlayOn = it },
            )
        }
        item { DeckSectionHeader(stringResource(Res.string.catalog_section_buttons), Modifier.padding(horizontal = spacing.lg)) }
        item { ButtonShowcase() }
    }
}

/** Every PROTOCOL v1.3 named icon with its wire name, for reviewing the set. */
@Composable
private fun DeckSymbolGrid(modifier: Modifier = Modifier) {
    val spacing = DeckTheme.spacing
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        DECK_SYMBOL_NAMES.forEach { name ->
            Column(
                modifier = Modifier.width(DeckTheme.sizes.swatchCell),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                DeckIcon(checkNotNull(deckSymbol(name)), contentDescription = null, size = DeckTheme.sizes.swatchIcon)
                DeckText(name, style = DeckTheme.typography.caption, color = DeckTheme.colors.textSecondary, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
    }
}

@Composable
private fun RecentShelf() {
    val spacing = DeckTheme.spacing
    LazyRow(
        // Vertical padding leaves room for the focused tile's scale + glow.
        contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
        horizontalArrangement = Arrangement.spacedBy(spacing.lg),
    ) {
        itemsIndexed(SampleTiles, key = { _, title -> title }) { index, title ->
            DeckTile(
                title = title,
                caption = stringResource(Res.string.catalog_tile_caption, index + 1),
                onClick = {},
            ) { PlaceholderArt(title) }
        }
    }
}

@Composable
private fun BoxScope.PlaceholderArt(title: String) {
    val colors = DeckTheme.colors
    Box(
        Modifier
            .matchParentSize()
            .background(Brush.verticalGradient(listOf(colors.accentDeep, colors.surfaceRaised))),
        contentAlignment = Alignment.Center,
    ) {
        DeckText(title.take(1), style = DeckTheme.typography.display)
    }
}

@Composable
private fun QuickSettings(
    wifiOn: Boolean,
    onWifiChange: (Boolean) -> Unit,
    overlayOn: Boolean,
    onOverlayChange: (Boolean) -> Unit,
) {
    DeckSurface(
        modifier = Modifier.padding(horizontal = DeckTheme.spacing.lg),
        color = DeckTheme.colors.surfaceRaised,
    ) {
        Column {
            DeckToggleRow(
                title = stringResource(Res.string.catalog_wifi),
                subtitle = stringResource(Res.string.catalog_wifi_subtitle),
                checked = wifiOn,
                onCheckedChange = onWifiChange,
            )
            DeckDivider()
            DeckToggleRow(
                title = stringResource(Res.string.catalog_performance_overlay),
                subtitle = stringResource(Res.string.catalog_performance_overlay_subtitle),
                checked = overlayOn,
                onCheckedChange = onOverlayChange,
            )
            DeckDivider()
            DeckListRow(
                title = stringResource(Res.string.catalog_downloads),
                subtitle = stringResource(Res.string.catalog_downloads_subtitle),
                leadingIcon = DeckIcons.Download,
                onClick = {},
            ) {
                DeckIcon(DeckIcons.ChevronRight, contentDescription = null, tint = DeckTheme.colors.textMuted)
            }
        }
    }
}

@Composable
private fun ButtonShowcase() {
    val spacing = DeckTheme.spacing
    FlowRow(
        modifier = Modifier.padding(horizontal = spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        DeckButton(stringResource(Res.string.catalog_button_play), onClick = {})
        DeckButton(stringResource(Res.string.catalog_button_install), onClick = {}, variant = DeckButtonVariant.Secondary, leadingIcon = DeckIcons.Download)
        DeckButton(stringResource(Res.string.catalog_button_details), onClick = {}, variant = DeckButtonVariant.Ghost)
        DeckButton(stringResource(Res.string.catalog_button_uninstall), onClick = {}, variant = DeckButtonVariant.Danger)
        DeckButton(stringResource(Res.string.catalog_button_play), onClick = {}, enabled = false)
    }
}

@Preview(widthDp = 720, heightDp = 1120)
@Composable
private fun DeckSymbolGridPreview() {
    DeckTheme {
        DeckSurface(color = DeckTheme.colors.background) {
            DeckSymbolGrid(Modifier.padding(DeckTheme.spacing.lg))
        }
    }
}

@Preview(widthDp = 800, heightDp = 480)
@Preview(widthDp = 400, heightDp = 860)
@Composable
private fun DesignSystemCatalogPreview() {
    DeckTheme { DesignSystemCatalog() }
}
