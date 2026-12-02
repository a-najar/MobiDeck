package dev.youdroid.mobideck.desktop.server.storage

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** A whole JSON object file in the data folder, read as is (unknown keys included). */
open class FileJsonDocumentStore(private val path: Path) : JsonDocumentStore {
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

/** `<home>/profile.json` (the default deck). */
class FileProfileStore(home: Path) : FileJsonDocumentStore(home.resolve(FILE_NAME)), ProfileStore {
    companion object {
        const val FILE_NAME = "profile.json"
    }
}
