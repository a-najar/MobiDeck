package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import dev.youdroid.mobideck.desktop.server.storage.SettingsLimits
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
import dev.youdroid.mobideck.desktop.server.storage.exclusively
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.desktop.server.storage.loadSettings
import dev.youdroid.mobideck.desktop.server.storage.saveSettings
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [ClipboardHistoryStore] over settings.json: the switch (`clipboardHistory.{enabled, maxItems}`, the
 * TS schema; every other key of the file is kept, `saveSettings`) is read and written under
 * [exclusively] on the companion's own [SettingsStore] instance, so it never races the Settings
 * screen's or the deck switcher's writes. The ITEMS live in [state] only (history.ts): never written
 * anywhere.
 *
 * [readCurrent] (the `{clipboard}` placeholder) reads [clipboard] whether the history is on or not,
 * as the reference's `readCurrent` does, and refuses text longer than [ClipboardHistoryRules.MAX_CLIP_TEXT].
 */
class SettingsClipboardHistoryStore(
    private val store: SettingsStore,
    private val clipboard: Clipboard,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ClipboardHistoryStore {
    private val lock = Mutex()
    private val mutableState = MutableStateFlow(ClipboardHistoryState())
    override val state: StateFlow<ClipboardHistoryState> = mutableState.asStateFlow()

    override suspend fun load() = withContext(io) {
        lock.withLock {
            val loaded = store.exclusively { loadSettings(store) }
            val problem = loaded.errors.takeIf { it.isNotEmpty() }?.let { "settings.json is invalid; clipboard history stays off:\n${formatErrors(it)}" }
            apply(loaded.settings.clipboardHistory, problem)
        }
    }

    override suspend fun saveSettings(settings: ClipboardHistorySettings): SettingsResult {
        if (settings.maxItems !in SettingsLimits.MIN_CLIPBOARD_ITEMS..SettingsLimits.MAX_CLIPBOARD_ITEMS) {
            return SettingsResult.Failed("Keep between ${SettingsLimits.MIN_CLIPBOARD_ITEMS} and ${SettingsLimits.MAX_CLIPBOARD_ITEMS} copies.")
        }
        return withContext(io) { lock.withLock { store.exclusively { saveLocked(settings) } } }
    }

    private fun saveLocked(settings: ClipboardHistorySettings): SettingsResult {
        val loaded = loadSettings(store)
        // Never overwrite a file the user broke by hand: that would silently drop their edit.
        if (loaded.errors.isNotEmpty()) return SettingsResult.Failed("settings.json has errors; fix it first:\n${formatErrors(loaded.errors)}")
        try {
            saveSettings(store, loaded.settings.copy(clipboardHistory = settings))
        } catch (e: IOException) {
            return SettingsResult.Failed("Cannot save settings.json: ${e.message}")
        }
        apply(settings, problem = null)
        return SettingsResult.Saved
    }

    /** history.ts `setSettings`: switching off — or on — forgets every item; a smaller maxItems trims. */
    private fun apply(settings: ClipboardHistorySettings, problem: String?) = mutableState.update { old ->
        val items = if (settings.enabled && old.settings.enabled) old.items.take(settings.maxItems) else emptyList()
        ClipboardHistoryState(settings, items, problem)
    }

    override fun record(text: String): Boolean {
        while (true) {
            val old = mutableState.value
            if (!old.settings.enabled || !ClipboardHistoryRules.isKeepable(text)) return false
            val next = ClipboardHistoryRules.add(old.items, text, old.settings.maxItems)
            if (next == old.items) return false
            if (mutableState.compareAndSet(old, old.copy(items = next))) return true
        }
    }

    override fun clear() = mutableState.update { it.copy(items = emptyList()) }

    override suspend fun readCurrent(): String? {
        val text = try {
            clipboard.readText()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A busy pasteboard or a killed helper: the placeholder expands to nothing, as a missing text.
            null
        }
        return text?.takeIf { it.length <= ClipboardHistoryRules.MAX_CLIP_TEXT }
    }
}
