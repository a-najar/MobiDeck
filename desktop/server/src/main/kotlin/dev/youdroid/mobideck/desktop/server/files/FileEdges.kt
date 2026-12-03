package dev.youdroid.mobideck.desktop.server.files

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.storage.RelaySettings
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

// Phase 4 seams: the file-system edges of the v1.6 relay and the window. References:
// desktop-companion/app/main.ts (`dialog.showOpenDialog` for "Send files…", `shell.showItemInFolder`
// for "Show in Finder"), src/settings.ts `defaultDownloadDir` / `resolveRelaySettings`,
// src/relay/deps.ts `freeBytes`. Fakes (testFixtures, RelayFakes.kt): `ScriptedFilePicker`,
// `TempDownloadsFolder`, `RecordingReveal`. Tests never open a dialog, Finder or ~/Downloads.

/** What a "Send files…" picker asks for. */
data class PickRequest(
    val title: String = "Send to another computer",
    /** Folders may be chosen too (sent with their relative paths). */
    val directories: Boolean = true,
    val multiple: Boolean = true,
    /** RELAY-ENDPOINT: a folder only (the window's "Send folder…" and "Save files to… Change…"). */
    val foldersOnly: Boolean = false,
)

/**
 * The native file / folder picker (desktop app only: the headless CLI has none and its `sendFiles`
 * answers "needs the MobiDeck app", as the reference CLI does). Implemented in `:desktopApp` with AWT
 * (`FileDialog` / `JFileChooser`) on the UI thread; callers just suspend.
 */
fun interface FilePicker {
    /** Absolute paths, or null when the user cancelled. */
    suspend fun pick(request: PickRequest): List<Path>?
}

/** Where received files land and how much room is there. Blocking: callers run it on IO. */
interface DownloadsFolder {
    /** `relay.downloadDir`, else `<user home>/Downloads/MobiDeck` (settings.ts `resolveRelaySettings`). */
    fun folder(settings: RelaySettings): Path

    /** Bytes available to this user on the volume that holds (or will hold) [path] (statfs). */
    fun freeBytes(path: Path): Long
}

/** settings.ts `defaultDownloadDir`. */
fun defaultDownloadDir(userHome: Path): Path = userHome.resolve("Downloads").resolve("MobiDeck")

/** [DownloadsFolder] over the real file system and the user's home. */
class SystemDownloadsFolder(private val userHome: Path = Paths.get(System.getProperty("user.home"))) : DownloadsFolder {
    override fun folder(settings: RelaySettings): Path = settings.downloadDir?.let { Paths.get(it) } ?: defaultDownloadDir(userHome)

    override fun freeBytes(path: Path): Long {
        // The folder may not exist yet: ask the nearest existing parent's volume.
        var existing: Path? = path.toAbsolutePath()
        while (existing != null && !Files.exists(existing)) existing = existing.parent
        return existing?.let { Files.getFileStore(it).usableSpace } ?: 0L
    }
}

sealed interface RevealResult {
    data object Revealed : RevealResult

    /** User-facing. */
    data class Failed(val message: String) : RevealResult
}

/** "Show in Finder / Explorer" (Electron's `shell.showItemInFolder`). Blocking: callers run it on IO. */
fun interface Reveal {
    fun reveal(path: Path): RevealResult
}

/** The command that selects [path] in the file manager on [platform]; argv only, never a shell. */
fun revealCommand(path: Path, platform: Platform): List<String> = when (platform) {
    Platform.Mac -> listOf("/usr/bin/open", "-R", path.toString())
    Platform.Windows -> listOf("explorer.exe", "/select,$path")
    Platform.Unsupported -> listOf("xdg-open", (path.parent ?: path).toString())
}

/** [Reveal] through the OS file manager ([revealCommand]). */
class SystemReveal(
    private val platform: Platform = Platform.current(),
    private val start: (List<String>) -> Process = { ProcessBuilder(it).redirectErrorStream(true).start() },
) : Reveal {
    override fun reveal(path: Path): RevealResult {
        if (!Files.exists(path)) return RevealResult.Failed("${path.fileName} is no longer there.")
        val process = try {
            start(revealCommand(path, platform))
        } catch (e: IOException) {
            return RevealResult.Failed("Cannot show ${path.fileName}: ${e.message}")
        }
        // explorer.exe answers 1 even when it worked, so only the other commands are checked.
        if (platform == Platform.Windows || !process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) return RevealResult.Revealed
        return if (process.exitValue() == 0) RevealResult.Revealed else RevealResult.Failed("Cannot show ${path.fileName}.")
    }

    private companion object {
        const val WAIT_SECONDS = 5L
    }
}
