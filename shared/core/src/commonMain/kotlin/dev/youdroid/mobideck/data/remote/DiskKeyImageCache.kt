package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.KeyImageCache
import kotlin.uuid.Uuid
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * Key pictures in the app's cache directory, one file per hash. The platform passes a directory
 * the OS may evict under storage pressure (Android `cacheDir`, iOS `NSCachesDirectory`) — that
 * only costs a re-download.
 *
 * Callers must use a background dispatcher: this does blocking file I/O.
 */
class DiskKeyImageCache(
    private val directory: Path,
    private val fileSystem: FileSystem,
) : KeyImageCache {

    override fun get(hash: String): ByteArray? {
        if (!SAFE_NAME.matches(hash)) return null
        return try {
            val file = fileFor(hash)
            if (fileSystem.metadataOrNull(file)?.isRegularFile != true) return null
            fileSystem.read(file) { readByteArray() }
        } catch (_: IOException) {
            null
        }
    }

    override fun put(hash: String, bytes: ByteArray) {
        if (!SAFE_NAME.matches(hash)) return
        // Write-then-rename so a crash mid-write never leaves a truncated picture behind.
        val temp = directory / "$hash.${Uuid.random().toHexString()}.tmp"
        try {
            fileSystem.createDirectories(directory)
            fileSystem.write(temp) { write(bytes) }
            fileSystem.atomicMove(temp, fileFor(hash))
        } catch (_: IOException) {
            // A cache miss next time is fine; never fail the UI over a full disk.
            try {
                fileSystem.delete(temp, mustExist = false)
            } catch (_: IOException) {
                // Nothing more to do.
            }
        }
    }

    private fun fileFor(hash: String) = directory / "$hash.png"

    private companion object {
        /** Hashes become file names: only accept exactly what the protocol allows. */
        val SAFE_NAME = Regex("^[0-9a-f]{64}$")
    }
}
