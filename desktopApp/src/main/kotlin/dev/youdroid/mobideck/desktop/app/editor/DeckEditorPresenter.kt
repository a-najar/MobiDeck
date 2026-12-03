package dev.youdroid.mobideck.desktop.app.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.keyIcon

/** One page tab of the editor. Folder pages ([hidden]) are reached through their folder key. */
data class PageTab(val id: String, val name: String, val hidden: Boolean)

/** One cell of the editor's key grid; [keyId] null = an empty slot (a drop / add target). */
data class KeyCell(
    val slot: Int,
    val keyId: String? = null,
    val label: String = "",
    /** A v1.3 icon name (explicit or derived from the action), for `deckSymbol`. */
    val icon: String? = null,
    val glyph: String? = null,
    /** "#RRGGBB" user colour (the key's accent bar), or null. */
    val background: String? = null,
    /** The page this folder key opens, or null. */
    val folder: String? = null,
    val back: Boolean = false,
)

/** The page tabs, visible pages first in file order, then folder pages. Pure. */
fun pageTabs(config: ProfileConfig): List<PageTab> =
    config.pages.map { PageTab(it.id, it.name, it.hidden) }.sortedBy { it.hidden }

/** Every slot of [pageId]'s grid (columns × rows), empty ones included. Pure. */
fun keyCells(config: ProfileConfig, pageId: String, platform: Platform): List<KeyCell> {
    val page = config.pages.firstOrNull { it.id == pageId } ?: return emptyList()
    val bySlot = page.keys.associateBy { it.slot }
    return (0 until config.columns * config.rows).map { slot ->
        val key = bySlot[slot] ?: return@map KeyCell(slot)
        KeyCell(
            slot = slot,
            keyId = key.id,
            label = key.label,
            icon = keyIcon(key, platform),
            glyph = key.glyph,
            background = key.background,
            folder = key.folder,
            back = key.back,
        )
    }
}
