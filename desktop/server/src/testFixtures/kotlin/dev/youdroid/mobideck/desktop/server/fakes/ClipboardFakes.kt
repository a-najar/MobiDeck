package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.clipboard.ClipContent
import dev.youdroid.mobideck.desktop.server.clipboard.Clipboard
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryRules
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryState
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardHistoryStore
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardSnapshot
import dev.youdroid.mobideck.desktop.server.clipboard.ClipboardWrite
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// Phase 4 CLIPBOARD owns this file.

/**
 * An in-memory clipboard (desktop-companion/src/testing/clipboard-fakes.ts): [copy] / [copyImage] /
 * [copyFiles] / [copyConcealed] play what the user copied, each bumping the change count (unless
 * [withChangeCount] is false, as on AWT and Windows). Records [polls] (the `since` asked), [reads]
 * and [writes]. [failure] makes every call throw; [writeAnswer] overrides what a write answers.
 */
class FakeClipboard(
    private val withChangeCount: Boolean = true,
    override val pollIntervalMs: Long = Clipboard.DEFAULT_POLL_MS,
) : Clipboard {
    @Volatile var content: ClipContent = ClipContent.Empty
        private set

    @Volatile private var concealed = false

    @Volatile var changeCount: Long = 0
        private set

    val polls: MutableList<Long?> = Collections.synchronizedList(mutableListOf())
    val writes: MutableList<ClipContent> = Collections.synchronizedList(mutableListOf())

    @Volatile var reads: Int = 0
        private set

    @Volatile var failure: Exception? = null

    /** Null: writes succeed and change the content. */
    @Volatile var writeAnswer: ClipboardWrite? = null

    fun copy(text: String) = set(ClipContent.Text(text))

    fun copyImage(png: ByteArray) = set(ClipContent.Image(png))

    fun copyFiles(vararg paths: java.nio.file.Path) = set(ClipContent.Files(paths.toList()))

    /** A password manager's copy: marked concealed, its text never handed over. */
    fun copyConcealed(text: String) {
        set(ClipContent.Text(text))
        concealed = true
    }

    fun clear() = set(ClipContent.Empty)

    private fun set(next: ClipContent) {
        content = next
        concealed = false
        changeCount++
    }

    override suspend fun poll(since: Long?, maxTextChars: Int): ClipboardSnapshot {
        failure?.let { throw it }
        polls += since
        val count = changeCount.takeIf { withChangeCount }
        if (count != null && since == count) return ClipboardSnapshot(changeCount = count)
        reads++
        if (concealed) return ClipboardSnapshot(changeCount = count, concealed = true)
        val text = (content as? ClipContent.Text)?.text ?: return ClipboardSnapshot(changeCount = count)
        return if (text.length > maxTextChars) ClipboardSnapshot(changeCount = count, tooLong = true) else ClipboardSnapshot(changeCount = count, text = text)
    }

    override suspend fun readText(): String? {
        failure?.let { throw it }
        reads++
        return if (concealed) null else (content as? ClipContent.Text)?.text
    }

    override suspend fun read(): ClipContent {
        failure?.let { throw it }
        reads++
        return if (concealed) ClipContent.Unsupported else content
    }

    override suspend fun write(content: ClipContent): ClipboardWrite {
        failure?.let { throw it }
        writes += content
        writeAnswer?.let { return it }
        set(content)
        return ClipboardWrite.Written
    }
}

/**
 * [ClipboardHistoryStore] over memory with the reference's rules ([ClipboardHistoryRules]);
 * [savedSettings] records every save, [saveAnswer] overrides its result (nothing changes then).
 */
class InMemoryClipboardHistoryStore(
    initial: ClipboardHistorySettings = ClipboardHistorySettings(),
) : ClipboardHistoryStore {
    private val mutableState = MutableStateFlow(ClipboardHistoryState(initial))
    override val state: StateFlow<ClipboardHistoryState> = mutableState.asStateFlow()

    val savedSettings: MutableList<ClipboardHistorySettings> = Collections.synchronizedList(mutableListOf())

    @Volatile var saveAnswer: SettingsResult? = null

    /** What [readCurrent] answers (the clipboard's current text for `{clipboard}`). */
    @Volatile var current: String? = null

    @Volatile var loads: Int = 0
        private set

    override suspend fun load() {
        loads++
    }

    override suspend fun saveSettings(settings: ClipboardHistorySettings): SettingsResult {
        savedSettings += settings
        saveAnswer?.let { return it }
        mutableState.update { old ->
            val items = if (settings.enabled && old.settings.enabled) old.items.take(settings.maxItems) else emptyList()
            ClipboardHistoryState(settings, items)
        }
        return SettingsResult.Saved
    }

    override fun record(text: String): Boolean {
        val old = mutableState.value
        if (!old.settings.enabled || !ClipboardHistoryRules.isKeepable(text)) return false
        val next = ClipboardHistoryRules.add(old.items, text, old.settings.maxItems)
        if (next == old.items) return false
        mutableState.value = old.copy(items = next)
        return true
    }

    override fun clear() = mutableState.update { it.copy(items = emptyList()) }

    override suspend fun readCurrent(): String? = current
}
