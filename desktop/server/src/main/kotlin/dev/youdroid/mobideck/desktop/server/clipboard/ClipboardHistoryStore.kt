package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.actions.ClipboardHistoryView
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import kotlinx.coroutines.flow.StateFlow

// Phase 4 seam: the v1.4 clipboard history (track T4). Reference: desktop-companion/src/clipboard/
// history.ts + app/clipboard-model.ts. PRIVACY-SENSITIVE, exactly as the reference:
// - the switch lives in settings.json `clipboardHistory` ({enabled, maxItems}, OFF by default,
//   unknown keys kept on rewrite: `saveSettings` in storage/MachineSettings.kt);
// - the ITEMS live in memory only — never written to disk, logs or the window. A restart (or
//   switching history off) forgets them.
// The CLIPBOARD agent implements the store + the polling service; tests use
// `InMemoryClipboardHistoryStore` (testFixtures, same rules).

/** The history as the window and press-time preparation see it. [items] newest first. */
data class ClipboardHistoryState(
    val settings: ClipboardHistorySettings = ClipboardHistorySettings(),
    val items: List<String> = emptyList(),
    /** settings.json could not be used (defaults in effect); user-facing, null when fine. */
    val problem: String? = null,
)

/**
 * The clipboard history: its switch (settings.json) and its items (memory). Implements
 * [ClipboardHistoryView], so `pasteClip` reads it at press time (D4).
 */
interface ClipboardHistoryStore : ClipboardHistoryView {
    val state: StateFlow<ClipboardHistoryState>

    override val enabled: Boolean get() = state.value.settings.enabled

    /** history.ts `item`: null when off, out of range or negative. */
    override fun item(index: Int): String? {
        val current = state.value
        return if (!current.settings.enabled || index < 0) null else current.items.getOrNull(index)
    }

    /** Reads settings.json `clipboardHistory` (on IO). */
    suspend fun load()

    /**
     * Writes settings.json `clipboardHistory` (unknown keys kept, on IO) and applies it: switching off
     * — or on — forgets every item; a smaller `maxItems` trims the list (history.ts `setSettings`).
     */
    suspend fun saveSettings(settings: ClipboardHistorySettings): SettingsResult

    /**
     * Adds a copied text by [ClipboardHistoryRules.add] when the history is on and the text
     * [ClipboardHistoryRules.isKeepable]; false when nothing changed.
     */
    fun record(text: String): Boolean

    /** Forgets every item (settings unchanged). */
    fun clear()
}

/** The pure rules of history.ts, shared by the real store, the fake and the window. */
object ClipboardHistoryRules {
    /** Longest clipboard text kept (longer copies are skipped, not truncated: a paste must be exact). */
    const val MAX_CLIP_TEXT = 2000

    /** Longest preview sent to phones (PROTOCOL.md keyState `label`). */
    const val MAX_PREVIEW = 24

    // JavaScript's `\s` (Unicode spaces and line terminators), not Java's ASCII-only one.
    private val WHITESPACE = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")

    /** Non-blank text of at most [MAX_CLIP_TEXT] chars (UTF-16 units, as the reference counts). */
    fun isKeepable(text: String?): Boolean = text != null && text.isNotBlank() && text.length <= MAX_CLIP_TEXT

    /** Newest first, de-duplicated (a re-copied item moves to the front), at most [maxItems]. */
    fun add(items: List<String>, text: String, maxItems: Int): List<String> =
        (listOf(text) + items.filter { it != text }).take(maxItems.coerceAtLeast(0))

    /** One line, trimmed, at most [max] chars; an ellipsis marks a cut, never splitting a surrogate pair. */
    fun preview(text: String, max: Int = MAX_PREVIEW): String {
        val clean = text.replace(WHITESPACE, " ").trim()
        if (clean.length <= max) return clean
        val out = StringBuilder()
        var i = 0
        while (i < clean.length) {
            val step = Character.charCount(clean.codePointAt(i))
            if (out.length + step > max - 1) break
            out.append(clean, i, i + step)
            i += step
        }
        return out.toString().trimEnd() + "…"
    }
}
