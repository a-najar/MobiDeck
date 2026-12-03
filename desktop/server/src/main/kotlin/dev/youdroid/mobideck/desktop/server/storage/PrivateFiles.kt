package dev.youdroid.mobideck.desktop.server.storage

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// Private on-disk state in the data folder. Reference: desktop-companion/src/storage.ts — the folder
// is 0700 and every file 0600 (devices.json holds token hashes, profile.json may hold shell
// commands); writes are atomic (temp file + rename) so a crash never leaves half a JSON file.

private val DIR_PERMISSIONS: Set<PosixFilePermission> = PosixFilePermissions.fromString("rwx------")
private val FILE_PERMISSIONS: Set<PosixFilePermission> = PosixFilePermissions.fromString("rw-------")

/** Creates [dir] (and parents) and forces it to 0700 where the file system has POSIX permissions. */
fun ensureDataDir(dir: Path) {
    Files.createDirectories(dir)
    setPermissions(dir, DIR_PERMISSIONS)
}

/** Atomic private write of [contents] (see [writePrivateBytes]). */
fun writePrivateFile(path: Path, contents: String) = writePrivateBytes(path, contents.toByteArray(Charsets.UTF_8))

/**
 * Atomic private write: a temp file with a unique name next to [path] (0600), renamed over it. The
 * name is unique per write (not per process), so two writers of the same file in this process never
 * truncate or move each other's temp file.
 */
fun writePrivateBytes(path: Path, bytes: ByteArray) {
    val dir = path.toAbsolutePath().parent
    val tmp = Files.createTempFile(dir, "${path.fileName}.", ".tmp")
    try {
        setPermissions(tmp, FILE_PERMISSIONS)
        Files.write(tmp, bytes)
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(tmp)
    }
}

/** Null when [path] does not exist. Throws on unreadable files and on invalid JSON. */
fun readJsonFile(path: Path): JsonElement? {
    if (!Files.exists(path)) return null
    return Json.parseToJsonElement(Files.readString(path))
}

/**
 * JSON as the reference writes it: `JSON.stringify(value, null, 2)` plus a trailing newline, so files
 * written by either build look the same.
 */
val StorageJson: Json = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

fun encodeStorageJson(element: JsonElement): String = StorageJson.encodeToString(JsonElement.serializer(), element) + "\n"

private fun setPermissions(path: Path, permissions: Set<PosixFilePermission>) {
    try {
        Files.setPosixFilePermissions(path, permissions)
    } catch (_: UnsupportedOperationException) {
        // Windows: the folder lives under the user profile, which is private to the user already.
    }
}
