package dev.youdroid.mobideck.desktop.app

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Phase 7 WIN-PACKAGING: one copy on Windows. macOS keeps an app to one copy through LaunchServices;
// Windows has nothing like it, so a second launch from the Start menu would fail on the busy port.
// Instead it hands over: it asks the running copy (the instance lock's holder) to show its window,
// then exits.

/** How a second launch asks the running copy to show its window. */
interface ShowRequests {
    /** Asks the running copy to show its window; false when the request could not be written. Blocking (a small file write). */
    fun send(): Boolean

    /** Calls [onShow] (in [scope]) for every request sent after this call, until the returned job is cancelled. */
    fun watch(scope: CoroutineScope, onShow: () -> Unit): Job
}

/**
 * [ShowRequests] through a small file next to the instance lock
 * (`%LOCALAPPDATA%\dev.youdroid.mobideck\<bundleId>.show`): [send] writes a fresh token, the running copy polls
 * the file every [pollMs] and shows its window when the token changes. A token already there when
 * [watch] starts (an old request) is ignored. Polling a file twice a second costs nothing measurable,
 * and needs no socket or port.
 */
class FileShowRequests(
    val file: Path,
    private val pollMs: Long = POLL_MS,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val newToken: () -> String = { "${ProcessHandle.current().pid()} ${UUID.randomUUID()}" },
) : ShowRequests {
    override fun send(): Boolean = try {
        file.parent?.let(Files::createDirectories)
        Files.writeString(file, newToken())
        true
    } catch (_: IOException) {
        false
    }

    override fun watch(scope: CoroutineScope, onShow: () -> Unit): Job = scope.launch {
        var last = withContext(io) { read() }
        while (isActive) {
            delay(pollMs)
            val now = withContext(io) { read() } ?: continue
            if (now != last) {
                last = now
                onShow()
            }
        }
    }

    private fun read(): String? = try {
        if (Files.isRegularFile(file)) Files.readString(file) else null
    } catch (_: IOException) {
        null
    }

    companion object {
        const val POLL_MS = 500L

        /** The request file beside [lockFile] (`<bundleId>.lock` → `<bundleId>.show`). */
        fun besideLock(lockFile: Path): FileShowRequests =
            FileShowRequests(lockFile.resolveSibling(lockFile.fileName.toString().removeSuffix(".lock") + ".show"))
    }
}
