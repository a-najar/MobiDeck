package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.deck.StructuralActionValidator
import dev.youdroid.mobideck.desktop.server.deck.parseConfigText
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.storage.FileJsonDocumentStore
import dev.youdroid.mobideck.desktop.server.storage.FileProfileStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocumentStore
import dev.youdroid.mobideck.desktop.server.storage.ProfileStore
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.desktop.server.storage.encodeStorageJson
import dev.youdroid.mobideck.desktop.server.storage.ensureDataDir
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.desktop.server.storage.stringValue
import dev.youdroid.mobideck.desktop.server.storage.writePrivateFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// v1.4 decks on disk. Reference: desktop-companion/src/profiles/store.ts (same files, same rules):
// - <home>/profile.json is the deck with id "default". It never moves, so upgrading needs no migration.
// - Every further deck is <home>/profiles/<id>.json, same schema as profile.json.
// - A deck's display name is the `name` inside its file (so hand edits rename it too).
// - Ids are [A-Za-z0-9_-]{1,64}; new ids are slugs of the name, unique, never "default". Ids are
//   checked before any path is built from them, so an id can never escape the profiles folder.
// Every write is atomic and private (0700 folder, 0600 files).

const val PROFILE_FILE = "profile.json"
const val PROFILES_DIR = "profiles"

private val PROFILE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")
private val COMBINING_MARKS = Regex("[\\u0300-\\u036f]")
private const val SLUG_MAX = 40
private const val JSON_SUFFIX = ".json"

fun isProfileId(id: String): Boolean = PROFILE_ID.matches(id)

/** store.ts `checkProfileName`: the trimmed name, or why it can't be one. */
fun checkProfileName(name: String): StoreResult<String> {
    val trimmed = name.trim()
    return when {
        trimmed.isEmpty() -> StoreResult.Failed("The name must not be empty.")
        trimmed.length > ProfileLimits.MAX_PROFILE_NAME -> StoreResult.Failed("The name is longer than ${ProfileLimits.MAX_PROFILE_NAME} characters.")
        CONTROL_CHARS.containsMatchIn(trimmed) -> StoreResult.Failed("The name must not contain control characters.")
        else -> StoreResult.Ok(trimmed)
    }
}

/** "My Stream Deck!" → "my-stream-deck"; never empty, never "default" (store.ts `slugify`). */
fun profileSlug(name: String): String {
    val slug = Normalizer.normalize(name, Normalizer.Form.NFKD)
        .replace(COMBINING_MARKS, "")
        .lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .take(SLUG_MAX)
        .trimEnd('-')
    return if (slug.isEmpty() || slug == DEFAULT_PROFILE_ID) "deck" else slug
}

sealed interface StoreResult<out T> {
    data class Ok<T>(val value: T) : StoreResult<T>

    data class Failed(val message: String) : StoreResult<Nothing>
}

/**
 * D12: one lock per deck file, shared by every writer of it in this process (the deck editor's
 * read-check-write in `ProfileEditorService`, and [DeckLibrary.rename] / [DeckLibrary.remove]). Keyed
 * by the absolute path, so two store instances of one file share it; a store without a file (tests)
 * locks on itself. Writers hold it for a whole read-modify-write, so a rename can no longer land
 * between the editor's read and its write and be lost.
 */
object DeckFileLocks {
    private val locks = ConcurrentHashMap<Path, Any>()

    fun forPath(path: Path): Any = locks.computeIfAbsent(path.toAbsolutePath().normalize()) { Any() }

    fun forStore(store: JsonDocumentStore): Any = (store as? FileJsonDocumentStore)?.path?.let(::forPath) ?: store
}

/** One deck file. [name] is the `name` inside it, or the id when the file can't be read. */
data class DeckEntry(val id: String, val name: String, val path: Path, val valid: Boolean, val error: String? = null)

/**
 * The decks in the data folder [home] (store.ts `ProfileStore`). Blocking file I/O: callers run it on
 * the IO dispatcher.
 */
class DeckLibrary(val home: Path, private val validator: ActionValidator = StructuralActionValidator) {
    private val dir: Path = home.resolve(PROFILES_DIR)
    private val defaultPath: Path = home.resolve(PROFILE_FILE)

    /** Path of an existing deck, or null (also for ids that aren't well formed). */
    fun pathFor(id: String): Path? {
        if (!isProfileId(id)) return null
        val path = if (id == DEFAULT_PROFILE_ID) defaultPath else dir.resolve("$id$JSON_SUFFIX")
        return path.takeIf { Files.exists(it) }
    }

    fun has(id: String): Boolean = pathFor(id) != null

    /** The deck's file as a [ProfileStore] (hand-formatted files get a `.bak` before a rewrite). */
    fun storeFor(id: String): ProfileStore? = pathFor(id)?.let(::FileProfileStore)

    /** Default first, then the others by name. */
    fun list(): List<DeckEntry> {
        val collator = Collator.getInstance(Locale.ROOT)
        val others = otherIds().map { entry(it, dir.resolve("$it$JSON_SUFFIX")) }
            .sortedWith { a, b -> collator.compare(a.name, b.name).takeIf { it != 0 } ?: collator.compare(a.id, b.id) }
        val all = if (Files.exists(defaultPath)) listOf(entry(DEFAULT_PROFILE_ID, defaultPath)) + others else others
        return all.take(MAX_PROFILES)
    }

    fun load(id: String): ConfigResult? {
        val path = pathFor(id) ?: return null
        return try {
            parseConfigText(Files.readString(path), validator)
        } catch (e: IOException) {
            ConfigResult.Invalid(listOf(ValidationError("$", e.message ?: "cannot read the file")))
        }
    }

    /** Raw JSON of a deck (export, duplicate), or null. */
    fun readJson(id: String): JsonObject? {
        val path = pathFor(id) ?: return null
        return try {
            Json.parseToJsonElement(Files.readString(path)) as? JsonObject
        } catch (_: SerializationException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    /** Writes a new deck from [profile] (its `name` is replaced by [name]); returns the new id. */
    fun add(name: String, profile: JsonObject): StoreResult<String> {
        val checked = checkProfileName(name)
        if (checked !is StoreResult.Ok) return checked as StoreResult.Failed
        if (otherIds().size + 1 >= MAX_PROFILES) return StoreResult.Failed("You can have at most $MAX_PROFILES decks.")
        ensureDataDir(dir)
        val id = uniqueId(checked.value)
        return when (val written = writeValidated(dir.resolve("$id$JSON_SUFFIX"), JsonObject(profile + ("name" to JsonPrimitive(checked.value))))) {
            is StoreResult.Ok -> StoreResult.Ok(id)
            is StoreResult.Failed -> written
        }
    }

    /** A new deck with one empty page and the given grid. */
    fun create(name: String, columns: Int = DEFAULT_COLUMNS, rows: Int = DEFAULT_ROWS): StoreResult<String> = add(
        name,
        buildJsonObject {
            put("name", name)
            put("columns", columns)
            put("rows", rows)
            put("pages", JsonArray(listOf(buildJsonObject { put("id", "main"); put("name", "Main"); put("keys", JsonArray(emptyList())) })))
        },
    )

    fun duplicate(id: String, name: String): StoreResult<String> {
        val source = readJson(id) ?: return StoreResult.Failed(NO_SUCH_DECK)
        return add(name, source)
    }

    fun rename(id: String, name: String): StoreResult<Unit> {
        val checked = checkProfileName(name)
        if (checked !is StoreResult.Ok) return checked as StoreResult.Failed
        val path = pathFor(id) ?: return StoreResult.Failed(RENAME_FAILED)
        return synchronized(DeckFileLocks.forPath(path)) {
            val json = readJson(id) ?: return StoreResult.Failed(RENAME_FAILED)
            writeValidated(path, JsonObject(json + ("name" to JsonPrimitive(checked.value))))
        }
    }

    /** Deletes a deck file. The default deck can't be deleted. */
    fun remove(id: String): StoreResult<Unit> {
        if (id == DEFAULT_PROFILE_ID) return StoreResult.Failed(DEFAULT_UNDELETABLE)
        val path = pathFor(id) ?: return StoreResult.Failed(NO_SUCH_DECK)
        synchronized(DeckFileLocks.forPath(path)) { Files.deleteIfExists(path) }
        return StoreResult.Ok(Unit)
    }

    private fun otherIds(): List<String> {
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.list(dir).use { stream ->
            stream.filter { it.isRegularFile() && it.name.endsWith(JSON_SUFFIX) }
                .map { it.name.removeSuffix(JSON_SUFFIX) }
                .toList()
        }.filter { isProfileId(it) && it != DEFAULT_PROFILE_ID }.sorted()
    }

    private fun entry(id: String, path: Path): DeckEntry {
        val text = try {
            Files.readString(path)
        } catch (e: IOException) {
            return DeckEntry(id, id, path, valid = false, error = e.message)
        }
        return when (val result = parseConfigText(text, validator)) {
            is ConfigResult.Ok -> DeckEntry(id, result.config.name, path, valid = true)
            is ConfigResult.Invalid -> DeckEntry(id, nameIn(text) ?: id, path, valid = false, error = formatErrors(result.errors))
        }
    }

    private fun nameIn(text: String): String? = try {
        ((Json.parseToJsonElement(text) as? JsonObject)?.get("name")?.stringValue())
            ?.takeIf { it.isNotBlank() }
            ?.take(ProfileLimits.MAX_PROFILE_NAME)
    } catch (_: SerializationException) {
        null
    }

    private fun uniqueId(name: String): String {
        val base = profileSlug(name)
        val taken = (otherIds() + DEFAULT_PROFILE_ID).toSet()
        if (base !in taken) return base
        return generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in taken }
    }

    private fun writeValidated(path: Path, profile: JsonObject): StoreResult<Unit> {
        val validated = validateProfileConfig(profile, validator)
        if (validated is ConfigResult.Invalid) return StoreResult.Failed("Not a valid deck:\n${formatErrors(validated.errors)}")
        writePrivateFile(path, encodeStorageJson(profile))
        return StoreResult.Ok(Unit)
    }

    companion object {
        const val DEFAULT_COLUMNS = 5
        const val DEFAULT_ROWS = 3
        const val NO_SUCH_DECK = "That deck no longer exists."
        const val RENAME_FAILED = "That deck no longer exists or is not valid JSON."
        const val DEFAULT_UNDELETABLE = "The default deck (profile.json) can’t be deleted."
    }
}
