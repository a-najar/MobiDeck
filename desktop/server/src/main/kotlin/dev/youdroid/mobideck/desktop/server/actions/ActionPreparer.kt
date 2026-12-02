package dev.youdroid.mobideck.desktop.server.actions

import java.time.LocalDateTime

/**
 * The clipboard history as press-time preparation needs it (phase 4 implements it; tests use a
 * fake). Reference: `ClipboardHistory` in desktop-companion/src/clipboard/history.ts.
 */
interface ClipboardHistoryView {
    val enabled: Boolean

    /** Full text of the [index]-th most recent item (0 = newest), or null. */
    fun item(index: Int): String?

    /** The clipboard's current text, for `{clipboard}` when no reader is injected. */
    suspend fun readCurrent(): String? = null
}

/** What preparing one press needs. */
data class PrepareContext(
    val snippets: List<SnippetTemplate>,
    val now: () -> LocalDateTime,
    val platform: Platform,
    val clipboard: ClipboardHistoryView? = null,
    /** The clipboard's current text for `{clipboard}`; injected (never the real one in tests). */
    val readClipboard: (suspend () -> String?)? = null,
)

sealed interface Preparation {
    data class Ready(val action: Action) : Preparation

    data class Failed(val message: String) : Preparation
}

/**
 * v1.4 press-time preparation: turns actions that need runtime data into plain actions before
 * [ReferenceCommandBuilder]. Reference: desktop-companion/src/actions/prepare.ts.
 *
 * - `snippet` → `text` with the placeholders expanded (one `now` per press, so `{date}` and
 *   `{time}` in a multi agree).
 * - `pasteClip` → `text` with the full history item (typed through the emoji-safe path; the user's
 *   clipboard is left untouched). History off → [CLIPBOARD_OFF].
 * - Recurses into `multi` steps and the platform variant side that runs here; everything else
 *   passes through unchanged.
 */
object ActionPreparer {
    const val CLIPBOARD_OFF = "Clipboard history is off on the computer"

    fun clipboardItemMissing(index: Int): String = "Nothing in clipboard slot ${index + 1} yet"

    suspend fun prepare(action: Action, context: PrepareContext): Preparation {
        val clipboard = context.clipboard
        val readClipboard = context.readClipboard ?: clipboard?.let { history -> suspend { history.readCurrent() } }
        val now = context.now()
        return Run(context, now, readClipboard).prepare(action)
    }

    private class Run(
        private val context: PrepareContext,
        private val now: LocalDateTime,
        private val readClipboard: (suspend () -> String?)?,
    ) {
        suspend fun prepare(current: Action): Preparation = when (current) {
            is Action.PlatformVariant -> variant(current)
            is Action.Multi -> multi(current)
            is Action.Snippet -> when (val expanded = SnippetExpansion.expand(context.snippets, current.snippet, now, readClipboard)) {
                is Expansion.Ok -> Preparation.Ready(Action.Text(expanded.text))
                is Expansion.Failed -> Preparation.Failed(expanded.message)
            }
            is Action.PasteClip -> pasteClip(current.index)
            else -> Preparation.Ready(current)
        }

        // Only the side that runs on this computer is prepared (and can fail); the builder answers
        // "not available" for a missing side, exactly as before.
        private suspend fun variant(current: Action.PlatformVariant): Preparation {
            val inner = current.side(context.platform) ?: return Preparation.Ready(current)
            return when (val prepared = prepare(inner)) {
                is Preparation.Ready -> Preparation.Ready(
                    if (context.platform == Platform.Mac) Action.PlatformVariant(mac = prepared.action) else Action.PlatformVariant(windows = prepared.action),
                )
                is Preparation.Failed -> prepared
            }
        }

        private suspend fun multi(current: Action.Multi): Preparation {
            val steps = mutableListOf<Action>()
            for (step in current.actions) {
                when (val prepared = prepare(step)) {
                    is Preparation.Ready -> steps += prepared.action
                    is Preparation.Failed -> return prepared
                }
            }
            return Preparation.Ready(current.copy(actions = steps))
        }

        private fun pasteClip(index: Int): Preparation {
            val clipboard = context.clipboard
            if (clipboard == null || !clipboard.enabled) return Preparation.Failed(CLIPBOARD_OFF)
            val text = SnippetExpansion.typableClipboardText(clipboard.item(index))
            if (text.isEmpty()) return Preparation.Failed(clipboardItemMissing(index))
            return Preparation.Ready(Action.Text(text))
        }
    }
}
