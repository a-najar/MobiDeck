package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.StructuralActionValidator
import java.io.IOException
import java.security.SecureRandom
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [ProfilesApi] over the deck files (the window's Decks section). Reference:
 * desktop-companion/src/profiles/manager.ts. Ids and names are re-checked here; an import can only be
 * committed with a token from a preview this instance made (single use, 10 minutes). Every command
 * runs its file work on [io] and then refreshes [profiles].
 */
class DeckManager(
    private val library: DeckLibrary,
    private val switcher: DeckSwitcher,
    private val loadImage: DeckImageLoader,
    private val validator: ActionValidator = StructuralActionValidator,
    private val clock: Clock = SystemClock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val newToken: () -> String = ::randomToken,
) : ProfilesApi {
    private val mutableProfiles = MutableStateFlow(ProfilesState())
    override val profiles: StateFlow<ProfilesState> = mutableProfiles.asStateFlow()

    private val lock = Mutex()
    private var pending: Pending? = null

    private class Pending(val token: String, val bundle: DeckBundle, val expiresAt: Long)

    init {
        // A phone's switch or a hand edit also changes what the window shows.
        switcher.subscribe { mutableProfiles.value = view() }
    }

    override suspend fun refresh() = withContext(io) {
        switcher.prime()
        mutableProfiles.value = view()
    }

    override suspend fun select(id: String): ProfileOutcome = command {
        if (!isProfileId(id)) return@command NO_SUCH_DECK
        when (val outcome = switcher.select(id)) {
            SelectOutcome.Ok -> ProfileOutcome.Done(id)
            is SelectOutcome.Failed -> ProfileOutcome.Failed(outcome.message)
        }
    }

    override suspend fun create(name: String): ProfileOutcome = command {
        val grid = (library.load(switcher.activeId()) as? ConfigResult.Ok)?.config
        after(if (grid != null) library.create(name, grid.columns, grid.rows) else library.create(name))
    }

    override suspend fun duplicate(id: String, name: String): ProfileOutcome = command {
        if (!isProfileId(id)) NO_SUCH_DECK else after(library.duplicate(id, name))
    }

    override suspend fun rename(id: String, name: String): ProfileOutcome = command {
        if (!isProfileId(id)) return@command NO_SUCH_DECK
        when (val result = library.rename(id, name)) {
            is StoreResult.Failed -> ProfileOutcome.Failed(result.message)
            is StoreResult.Ok -> ProfileOutcome.Done(id).also { switcher.changed() }
        }
    }

    override suspend fun remove(id: String): ProfileOutcome = command {
        if (!isProfileId(id)) return@command NO_SUCH_DECK
        if (id == DEFAULT_PROFILE_ID) return@command ProfileOutcome.Failed(DeckLibrary.DEFAULT_UNDELETABLE)
        if (!library.has(id)) return@command NO_SUCH_DECK
        // Deleting the deck phones are showing: switch them to the default deck first.
        if (switcher.activeId() == id) {
            val switched = switcher.select(DEFAULT_PROFILE_ID)
            if (switched is SelectOutcome.Failed) return@command ProfileOutcome.Failed(switched.message)
        }
        when (val removed = library.remove(id)) {
            is StoreResult.Failed -> ProfileOutcome.Failed(removed.message)
            is StoreResult.Ok -> ProfileOutcome.Done(DEFAULT_PROFILE_ID).also { switcher.changed() }
        }
    }

    override suspend fun exportDeck(id: String): ExportOutcome = withContext(io) {
        if (!isProfileId(id)) return@withContext ExportOutcome.Failed(NO_SUCH_DECK.message)
        val json = library.readJson(id)
        val entry = library.list().firstOrNull { it.id == id }
        if (json == null || entry == null) return@withContext ExportOutcome.Failed(NO_SUCH_DECK.message)
        if (!entry.valid) return@withContext ExportOutcome.Failed("This deck has errors; fix them before exporting it.")
        when (val result = exportDeck(json, loadImage, Instant.ofEpochMilli(clock.nowMillis()))) {
            is DeckExportResult.Failed -> ExportOutcome.Failed(result.message)
            is DeckExportResult.Ok -> ExportOutcome.Exported(DeckExport(result.text, deckFileName(entry.name), result.images, result.warnings))
        }
    }

    override suspend fun previewImport(text: String): ImportPreviewOutcome = withContext(io) {
        when (val result = previewImport(text, validator)) {
            is PreviewResult.Failed -> ImportPreviewOutcome.Failed(result.message)
            is PreviewResult.Ok -> lock.withLock {
                val token = newToken()
                pending = Pending(token, result.bundle, clock.nowMillis() + IMPORT_TOKEN_TTL_MS)
                val s = result.summary
                ImportPreviewOutcome.Ready(ImportPreview(token, s.name, s.pages, s.keys, s.images, s.risky))
            }
        }
    }

    override suspend fun commitImport(token: String, acceptRisky: Boolean): ProfileOutcome = command {
        val current = lock.withLock {
            val match = pending?.takeIf { it.token == token && clock.nowMillis() <= it.expiresAt }
            if (match == null) pending = null
            match
        } ?: return@command ProfileOutcome.Failed(IMPORT_EXPIRED)
        val result = commitImport(current.bundle, library, acceptRisky)
        // Single use, except when the user still has to confirm (they may tick the box and retry).
        if (result is StoreResult.Ok) lock.withLock { if (pending === current) pending = null }
        after(result)
    }

    private fun view(): ProfilesState {
        val active = switcher.activeId()
        return ProfilesState(
            active = active,
            profiles = library.list().map { ProfileSummary(it.id, it.name, it.id == active, it.id == DEFAULT_PROFILE_ID, it.valid, it.error) },
            max = MAX_PROFILES,
        )
    }

    private fun after(result: StoreResult<String>): ProfileOutcome = when (result) {
        is StoreResult.Failed -> ProfileOutcome.Failed(result.message)
        is StoreResult.Ok -> ProfileOutcome.Done(result.value).also { switcher.changed() }
    }

    /** File work on [io], failures as messages, then a fresh [profiles]. */
    private suspend fun command(block: suspend () -> ProfileOutcome): ProfileOutcome = withContext(io) {
        switcher.prime()
        val outcome = try {
            block()
        } catch (e: IOException) {
            ProfileOutcome.Failed("Cannot change the deck files: ${e.message}")
        }
        mutableProfiles.value = view()
        outcome
    }

    companion object {
        /** A pending import is forgotten after this long (the user must preview it again). */
        const val IMPORT_TOKEN_TTL_MS = 10 * 60_000L
        const val IMPORT_EXPIRED = "This import expired. Choose the file again."
        private val NO_SUCH_DECK = ProfileOutcome.Failed(DeckLibrary.NO_SUCH_DECK)
        private const val TOKEN_BYTES = 16
        private val random = SecureRandom()

        private fun randomToken(): String = ByteArray(TOKEN_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
