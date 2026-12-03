package dev.youdroid.mobideck.desktop.server.settings

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

/**
 * One running copy of the app (phase 6 LOGIN-SWITCH). `SMAppService.agent` loads its job at once
 * when it is registered, and launchd starts the bundle's executable directly (not through
 * LaunchServices), so a login launch can meet a copy that is already running: it then exits quietly.
 */
interface InstanceLock {
    /** True when this process now holds the lock (held until [release] or exit); false when another copy holds it. */
    fun tryAcquire(): Boolean

    fun release()
}

/**
 * An OS file lock on [file] (`FileChannel.tryLock`): released by the OS when the process dies, so a
 * crash never leaves a stale lock behind. An unusable lock file counts as acquired (never blocks a start).
 */
class FileInstanceLock(private val file: Path) : InstanceLock {
    private var channel: FileChannel? = null
    private var lock: FileLock? = null

    @Synchronized
    override fun tryAcquire(): Boolean {
        if (lock != null) return true
        val opened = try {
            FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        } catch (_: IOException) {
            return true
        }
        val acquired = try {
            opened.tryLock()
        } catch (_: OverlappingFileLockException) {
            null // held by this JVM already (another instance object)
        } catch (_: IOException) {
            opened.close()
            return true
        }
        if (acquired == null) {
            opened.close()
            return false
        }
        channel = opened
        lock = acquired
        return true
    }

    @Synchronized
    override fun release() {
        runCatching { lock?.release() }
        runCatching { channel?.close() }
        lock = null
        channel = null
    }

    companion object {
        /** `$TMPDIR/<bundleId>.lock` (macOS: the per-user temp folder): one lock per app, beta and stable apart. */
        fun forApp(bundleId: String, tempDir: String = System.getProperty("java.io.tmpdir")): FileInstanceLock =
            FileInstanceLock(Paths.get(tempDir, "$bundleId.lock"))
    }
}
