package dev.youdroid.mobideck.desktop.server.settings

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.io.IOException
import java.nio.file.Files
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
class FileInstanceLock(
    private val file: Path,
    /** Phase 7: create the lock file's folder first (Windows: `%LOCALAPPDATA%\dev.youdroid.mobideck` may not exist yet). */
    private val createParent: Boolean = false,
) : InstanceLock {
    private var channel: FileChannel? = null
    private var lock: FileLock? = null

    @Synchronized
    override fun tryAcquire(): Boolean {
        if (lock != null) return true
        if (createParent) runCatching { file.parent?.let(Files::createDirectories) }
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

        /**
         * Phase 7: the lock per OS. Windows: `%LOCALAPPDATA%\dev.youdroid.mobideck\<bundleId>.lock` (per
         * user; out of %TEMP%, which cleanup tools sweep), else [forApp]. On Windows
         * `FileChannel.tryLock` is `LockFileEx`: released when the process dies, like on macOS. Pure
         * path choice; nothing is created until [tryAcquire].
         */
        fun forPlatform(
            bundleId: String,
            platform: Platform,
            env: (String) -> String? = System::getenv,
            tempDir: String = System.getProperty("java.io.tmpdir"),
        ): FileInstanceLock {
            val localAppData = env("LOCALAPPDATA")?.trim()?.takeIf { it.isNotEmpty() }
            if (platform != Platform.Windows || localAppData == null) return forApp(bundleId, tempDir)
            return FileInstanceLock(Paths.get(localAppData, WINDOWS_FOLDER, "$bundleId.lock"), createParent = true)
        }

        /**
         * The per-user folder under `%LOCALAPPDATA%` (shared by both channels; the file name differs).
         * Never an app name: the per-user MSI installs into `%LOCALAPPDATA%\<appName>`, and stable's
         * appName is "MobiDeck" — runtime files there would outlive an uninstall (phase 7 review).
         */
        const val WINDOWS_FOLDER = "dev.youdroid.mobideck"
    }

    /** For tests and logs. */
    val path: Path get() = file
}
