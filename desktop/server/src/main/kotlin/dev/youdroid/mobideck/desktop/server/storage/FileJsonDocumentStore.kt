package dev.youdroid.mobideck.desktop.server.storage

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A whole JSON object file in the data folder, read as is (unknown keys included). */
open class FileJsonDocumentStore(
    /** The file; public so writers of the same file can share its lock (`DeckFileLocks`) and the editor can open it. */
    val path: Path,
) : JsonDocumentStore {
    override fun read(): JsonDocument {
        if (!Files.exists(path)) return JsonDocument.Missing
        return try {
            val element = Json.parseToJsonElement(Files.readString(path))
            (element as? JsonObject)?.let(JsonDocument::Present) ?: JsonDocument.Invalid("$path must contain a JSON object")
        } catch (e: SerializationException) {
            JsonDocument.Invalid("cannot read $path: ${e.message}")
        } catch (e: IOException) {
            JsonDocument.Invalid("cannot read $path: ${e.message}")
        }
    }

    override fun write(json: JsonObject) {
        path.parent?.let(::ensureDataDir)
        writePrivateFile(path, encodeStorageJson(json))
    }
}

/** `<home>/settings.json`. */
class FileSettingsStore(home: Path) : FileJsonDocumentStore(home.resolve(FILE_NAME)), SettingsStore {
    companion object {
        const val FILE_NAME = "settings.json"
    }
}

/**
 * `<home>/profile.json` (the default deck). Like the reference's `writeProfile`
 * (profile-editor.ts), a hand-formatted file is copied to `profile.json.bak` (0600) before the first
 * rewrite, because rewriting loses its layout.
 */
class FileProfileStore(file: Path) : FileJsonDocumentStore(file), ProfileStore {
    override fun write(json: JsonObject) {
        backUpHandFormatted()
        super.write(json)
    }

    private fun backUpHandFormatted() {
        val current = try {
            if (Files.exists(path)) Files.readString(path) else return
        } catch (_: IOException) {
            return
        }
        if (!isCanonicalJson(current)) writePrivateFile(path.resolveSibling("${path.fileName}$BACKUP_SUFFIX"), current)
    }

    companion object {
        const val FILE_NAME = "profile.json"
        const val BACKUP_SUFFIX = ".bak"

        /** The default deck, `<home>/profile.json`. */
        fun inHome(home: Path) = FileProfileStore(home.resolve(FILE_NAME))
    }
}

/** True when [text] is exactly what this build (and the reference) would write for its JSON. */
fun isCanonicalJson(text: String): Boolean = try {
    encodeStorageJson(Json.parseToJsonElement(text)) == text
} catch (_: SerializationException) {
    false
}
