package dev.youdroid.mobideck.desktop.server.relay

import dev.youdroid.mobideck.protocol.relay.RelayWire
import java.nio.file.AccessDeniedException
import java.nio.file.Path

// v1.6: turns what the user picked or dropped (files and folders) into the list of files to send.
// A folder becomes many files with relative paths ("Photos/2024/a.jpg"). Symlinks are skipped (never
// followed), so a folder can't pull in files from elsewhere; unreadable entries are skipped with a
// warning; OS litter (.DS_Store, Thumbs.db, desktop.ini) is left out. Port of
// desktop-companion/src/relay/collect.ts. Blocking: the endpoint runs it on IO.

data class CollectedFile(
    val localPath: Path,
    /** Wire path, `/`-separated, already checked with the path rules. */
    val path: String,
    val size: Long,
)

sealed interface CollectResult {
    val warnings: List<String>

    data class Ok(val files: List<CollectedFile>, val total: Long, override val warnings: List<String>) : CollectResult

    data class Failed(val message: String, override val warnings: List<String>) : CollectResult
}

private val LITTER = setOf(".ds_store", "thumbs.db", "desktop.ini")
private const val MAX_DEPTH = 32
private const val SHOWN_PATH = 80

fun collectFiles(fs: RelayFs, picked: List<Path>): CollectResult {
    val files = mutableListOf<CollectedFile>()
    val warnings = mutableListOf<String>()
    val seen = HashSet<String>()
    var total = 0L
    var tooMany = false

    fun add(localPath: Path, wirePath: String, size: Long) {
        pathProblem(wirePath)?.let {
            warnings += "Skipped \"${wirePath.take(SHOWN_PATH)}\": $it."
            return
        }
        val key = collisionKey(wirePath)
        if (key in seen) {
            warnings += "Skipped a second \"${wirePath.take(SHOWN_PATH)}\"."
            return
        }
        if (files.size >= RelayWire.MAX_TRANSFER_FILES) {
            tooMany = true
            return
        }
        seen += key
        files += CollectedFile(localPath, wirePath, size)
        total += size
    }

    fun codeOf(e: Exception): String = when (e) {
        is AccessDeniedException -> "EACCES"
        else -> e.message ?: e.toString()
    }

    fun walk(localPath: Path, wirePath: String, depth: Int) {
        if (tooMany) return
        val shown = wirePath.take(SHOWN_PATH)
        val info = try {
            fs.stat(localPath)
        } catch (e: Exception) {
            warnings += "Skipped \"$shown\": ${e.message}."
            return
        }
        if (info == null) {
            warnings += "Skipped \"$shown\": it no longer exists."
            return
        }
        if (info.isSymbolicLink) {
            warnings += "Skipped the link \"$shown\"."
            return
        }
        if (info.isFile) {
            if (localPath.fileName.toString().lowercase() in LITTER) return
            // Readable? Open and close it now, so the transfer doesn't fail half-way.
            try {
                fs.openRead(localPath).close()
            } catch (e: Exception) {
                warnings += "Skipped \"$shown\": cannot read it (${codeOf(e)})."
                return
            }
            add(localPath, wirePath, info.size)
            return
        }
        if (!info.isDirectory) {
            warnings += "Skipped \"$shown\": not a regular file."
            return
        }
        if (depth >= MAX_DEPTH) {
            warnings += "Skipped \"$shown\": folders nested too deep."
            return
        }
        val names = try {
            fs.list(localPath)
        } catch (e: Exception) {
            warnings += "Skipped the folder \"$shown\": cannot read it (${codeOf(e)})."
            return
        }
        // JavaScript's default sort: by UTF-16 code units.
        for (name in names.sorted()) walk(localPath.resolve(name), "$wirePath/$name", depth + 1)
    }

    for (path in picked) walk(path, path.fileName?.toString() ?: path.toString(), 0)

    if (tooMany) return CollectResult.Failed("That is more than ${RelayWire.MAX_TRANSFER_FILES} files. Send fewer at a time.", warnings)
    if (total > RelayWire.MAX_TRANSFER_BYTES) return CollectResult.Failed("That is more than 2 GB. Send less at a time.", warnings)
    if (files.isEmpty()) return CollectResult.Failed(if (warnings.isNotEmpty()) "None of those files can be sent." else "Nothing to send.", warnings)
    return CollectResult.Ok(files, total, warnings)
}
