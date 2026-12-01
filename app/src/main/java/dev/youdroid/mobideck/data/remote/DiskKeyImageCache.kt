package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.domain.remote.KeyImageCache
import java.io.File
import java.io.IOException

/**
 * Key pictures in the app's cache directory, one file per hash. Lives under `cacheDir`, so
 * Android may evict it under storage pressure — that only costs a re-download.
 *
 * Callers must use a background dispatcher: this does blocking file I/O.
 */
class DiskKeyImageCache(private val directory: File) : KeyImageCache {

    override fun get(hash: String): ByteArray? {
        if (!SAFE_NAME.matches(hash)) return null
        return try {
            fileFor(hash).takeIf { it.isFile }?.readBytes()
        } catch (_: IOException) {
            null
        }
    }

    override fun put(hash: String, bytes: ByteArray) {
        if (!SAFE_NAME.matches(hash)) return
        try {
            directory.mkdirs()
            // Write-then-rename so a crash mid-write never leaves a truncated picture behind.
            val temp = File.createTempFile(hash, ".tmp", directory)
            temp.writeBytes(bytes)
            if (!temp.renameTo(fileFor(hash))) temp.delete()
        } catch (_: IOException) {
            // A cache miss next time is fine; never fail the UI over a full disk.
        }
    }

    private fun fileFor(hash: String) = File(directory, "$hash.png")

    private companion object {
        /** Hashes become file names: only accept exactly what the protocol allows. */
        val SAFE_NAME = Regex("^[0-9a-f]{64}$")
    }
}
