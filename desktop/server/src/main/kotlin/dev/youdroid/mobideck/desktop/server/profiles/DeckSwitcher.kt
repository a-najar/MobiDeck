package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.protocol.WireProfileSummary
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Result of [DeckSwitcher.select]; [Code] maps to the protocol error a phone gets. */
sealed interface SelectOutcome {
    data object Ok : SelectOutcome

    data class Failed(val code: Code, val message: String) : SelectOutcome

    enum class Code { UnknownProfile, Failed }
}

/** Where the active deck id is kept (settings.json `activeProfile`; null = the default profile.json). */
interface ActiveDeckSetting {
    fun get(): String?

    fun set(id: String?)
}

/**
 * The active deck for the whole computer (switched from a phone or the window). Reference:
 * desktop-companion/src/profiles/switcher.ts.
 *
 * - `select(id)` persists the id ([setting]), then [activate] publishes the deck to phones and moves
 *   the file watch, then listeners hear about it (the server broadcasts a `profiles` message).
 * - The active deck is GLOBAL to the desktop, not per phone (PROTOCOL.md §Profiles): keys run on this
 *   one computer, so two phones showing two decks would make a key's meaning depend on the phone.
 * - Only valid decks are offered to phones; a missing active deck falls back to the default.
 *
 * Blocking file reads: call from the IO dispatcher.
 */
class DeckSwitcher(
    private val library: DeckLibrary,
    private val setting: ActiveDeckSetting,
    /** Publishes [ProfileConfig] to phones and watches deck [String]'s file from now on. Called after the id is saved. */
    private val activate: suspend (String, ProfileConfig) -> Unit,
) {
    private val queue = Mutex()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var lastSent: Pair<String, List<WireProfileSummary>>? = null

    fun activeId(): String {
        val persisted = setting.get()
        return if (persisted != null && persisted != DEFAULT_PROFILE_ID && library.has(persisted)) persisted else DEFAULT_PROFILE_ID
    }

    fun list(): List<WireProfileSummary> =
        library.list().filter { it.valid }.take(MAX_PROFILES).map { WireProfileSummary(it.id, it.name) }

    /** Path of the active deck's file. */
    fun activePath(): Path? = library.pathFor(activeId()) ?: library.pathFor(DEFAULT_PROFILE_ID)

    /** One switch at a time, so two quick taps can't interleave publishes. */
    suspend fun select(id: String): SelectOutcome = queue.withLock {
        try {
            doSelect(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SelectOutcome.Failed(SelectOutcome.Code.Failed, e.message ?: e.toString())
        }
    }

    /** Called with no arguments whenever the active deck or the list may have changed. */
    fun subscribe(listener: () -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    /**
     * Remembers what phones have now, so the next [changed] notifies only on a real change. Reads the
     * deck files (not done at construction, which may happen on the UI thread): call it on IO before
     * the first change.
     */
    fun prime() {
        if (lastSent == null) lastSent = activeId() to list()
    }

    /** Re-reads the list (after create / rename / delete / a hand edit) and notifies if it changed. */
    fun changed() {
        val now = activeId() to list()
        if (now == lastSent) return
        lastSent = now
        listeners.forEach { it() }
    }

    private suspend fun doSelect(id: String): SelectOutcome {
        if (!isProfileId(id) || !library.has(id)) return SelectOutcome.Failed(SelectOutcome.Code.UnknownProfile, "There is no deck \"${id.take(64)}\" on this computer.")
        val config = when (val loaded = library.load(id)) {
            null -> return SelectOutcome.Failed(SelectOutcome.Code.UnknownProfile, "There is no deck \"$id\" on this computer.")
            is ConfigResult.Invalid -> return SelectOutcome.Failed(SelectOutcome.Code.Failed, "The deck \"$id\" has errors and can't be shown:\n${formatErrors(loaded.errors)}")
            is ConfigResult.Ok -> loaded.config
        }
        prime()
        if (id == activeId()) return SelectOutcome.Ok
        setting.set(id.takeIf { it != DEFAULT_PROFILE_ID })
        try {
            activate(id, config)
        } finally {
            changed()
        }
        return SelectOutcome.Ok
    }
}
