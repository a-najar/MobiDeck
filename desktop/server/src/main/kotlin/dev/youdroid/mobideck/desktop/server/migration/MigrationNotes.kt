package dev.youdroid.mobideck.desktop.server.migration

import dev.youdroid.mobideck.desktop.server.Clock
import dev.youdroid.mobideck.desktop.server.SystemClock
import dev.youdroid.mobideck.desktop.server.profiles.PROFILES_DIR
import dev.youdroid.mobideck.desktop.server.storage.FileDeviceStore
import dev.youdroid.mobideck.desktop.server.storage.FileProfileStore
import dev.youdroid.mobideck.desktop.server.storage.FileServerIdentityStore
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.FileJsonDocumentStore
import dev.youdroid.mobideck.desktop.server.storage.preservingUnknownKeys
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

// Phase 6 LOGIN-SWITCH: the first-run note. The Compose app and the Electron app share the data
// folder (~/.mobideck): on the Compose app's first run, a folder that already holds the Electron app's
// files means the user's decks and paired phones carry over, and the app says so once.

/** What this app's first run found in the data folder (left there by the Electron app). */
data class MigrationNote(
    /** Phones in devices.json. */
    val pairedPhones: Int,
    /** profile.json plus the decks in `profiles/`. */
    val decks: Int,
    /** The data folder, as shown to the user. */
    val dataFolder: String,
)

/** The note's port: the app window shows [pending] until the user dismisses it. */
interface MigrationNotes {
    /**
     * On this app's first run (no `desktop-app.json` yet), records whether the Electron app's files
     * were in the data folder. Must run before the companion's first start, which creates
     * profile.json and server.json itself. Later runs change nothing.
     */
    suspend fun recordFirstRun()

    /** The note to show; null when there is none or it was dismissed. */
    suspend fun pending(): MigrationNote?

    /** The user read it: never shown again. */
    suspend fun dismiss()
}

/** No note (tests, screens that don't need one). */
object NoMigrationNotes : MigrationNotes {
    override suspend fun recordFirstRun() = Unit

    override suspend fun pending(): MigrationNote? = null

    override suspend fun dismiss() = Unit
}

/**
 * [MigrationNotes] in its own file, `<home>/desktop-app.json` (the Electron app never reads it):
 * `{"version":1,"firstRunAt":"<ISO-8601>","electronNote":"pending"|"seen"|"none","electronPhones":n,"electronDecks":n}`.
 * Rewrites keep keys this build does not know; a file that isn't a JSON object is left alone and
 * shows no note.
 */
class FileMigrationNotes(
    private val home: Path,
    private val clock: Clock = SystemClock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MigrationNotes {
    private val store = FileJsonDocumentStore(home.resolve(FILE_NAME))

    override suspend fun recordFirstRun() = withContext(io) {
        synchronized(store) {
            if (store.read() != JsonDocument.Missing) return@synchronized
            val found = electronFootprint(home)
            val record = buildMap {
                put("version", JsonPrimitive(1))
                put("firstRunAt", JsonPrimitive(Instant.ofEpochMilli(clock.nowMillis()).toString()))
                put(NOTE, JsonPrimitive(if (found == null) NONE else PENDING))
                if (found != null) {
                    put(PHONES, JsonPrimitive(found.pairedPhones))
                    put(DECKS, JsonPrimitive(found.decks))
                }
            }
            write(JsonObject(emptyMap()), JsonObject(record))
        }
    }

    override suspend fun pending(): MigrationNote? = withContext(io) {
        val json = (store.read() as? JsonDocument.Present)?.json ?: return@withContext null
        if ((json[NOTE] as? JsonPrimitive)?.content != PENDING) return@withContext null
        MigrationNote(json.int(PHONES), json.int(DECKS), home.toString())
    }

    override suspend fun dismiss() = withContext(io) {
        synchronized(store) {
            val json = (store.read() as? JsonDocument.Present)?.json ?: return@synchronized
            write(json, JsonObject(json + (NOTE to JsonPrimitive(SEEN))))
        }
    }

    private fun write(original: JsonObject, rewritten: JsonObject) {
        try {
            store.write(preservingUnknownKeys(original, rewritten, KNOWN_KEYS))
        } catch (_: IOException) {
            // Best effort: at worst the note shows again on the next start.
        }
    }

    private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0

    companion object {
        const val FILE_NAME = "desktop-app.json"
        private const val NOTE = "electronNote"
        private const val PHONES = "electronPhones"
        private const val DECKS = "electronDecks"
        const val PENDING = "pending"
        const val SEEN = "seen"
        const val NONE = "none"
        private val KNOWN_KEYS = setOf("version", "firstRunAt", NOTE, PHONES, DECKS)
    }
}

/**
 * Pure over the file system (reads only): the Electron app's files in [home] — server.json,
 * devices.json, settings.json, profile.json or a deck in `profiles/` — as a note; null when none is there.
 */
fun electronFootprint(home: Path): MigrationNote? {
    val markers = listOf(FileServerIdentityStore.FILE_NAME, FileDeviceStore.FILE_NAME, FileSettingsStore.FILE_NAME, FileProfileStore.FILE_NAME)
    val extraDecks = countDecks(home.resolve(PROFILES_DIR))
    if (markers.none { Files.exists(home.resolve(it)) } && extraDecks == 0) return null
    val defaultDeck = if (Files.isRegularFile(home.resolve(FileProfileStore.FILE_NAME))) 1 else 0
    return MigrationNote(pairedPhones = countPhones(home), decks = defaultDeck + extraDecks, dataFolder = home.toString())
}

private fun countPhones(home: Path): Int = runCatching {
    val document = FileJsonDocumentStore(home.resolve(FileDeviceStore.FILE_NAME)).read() as? JsonDocument.Present
    (document?.json?.get("devices") as? JsonArray)?.count { ((it as? JsonObject)?.get("deviceId") as? JsonPrimitive)?.content?.isNotBlank() == true } ?: 0
}.getOrDefault(0)

private fun countDecks(dir: Path): Int = runCatching {
    if (!Files.isDirectory(dir)) return 0
    Files.list(dir).use { files -> files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }.count().toInt() }
}.getOrDefault(0)
