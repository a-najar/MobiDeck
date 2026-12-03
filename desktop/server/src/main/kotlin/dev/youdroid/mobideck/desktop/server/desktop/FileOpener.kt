package dev.youdroid.mobideck.desktop.server.desktop

import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.TimeUnit

sealed interface OpenFileResult {
    data object Opened : OpenFileResult

    /** [message] is user-facing. */
    data class Failed(val message: String) : OpenFileResult
}

/**
 * Opens a file in the user's default app for it (Electron's `shell.openPath`). Blocking: callers run
 * it on the IO dispatcher. Fake: `RecordingFileOpener` (testFixtures), which never launches anything.
 */
fun interface FileOpener {
    fun open(path: Path): OpenFileResult
}

/** The command that opens [path] with its default app on [platform]; argv only, never a shell. */
fun openFileCommand(path: Path, platform: Platform): List<String> = when (platform) {
    Platform.Mac -> listOf("/usr/bin/open", path.toString())
    Platform.Windows -> listOf("explorer.exe", path.toString())
    Platform.Unsupported -> listOf("xdg-open", path.toString())
}

/** [FileOpener] through the OS's own "open" command ([openFileCommand]). */
class SystemFileOpener(
    private val platform: Platform = Platform.current(),
    private val start: (List<String>) -> Process = { ProcessBuilder(it).redirectErrorStream(true).start() },
) : FileOpener {
    override fun open(path: Path): OpenFileResult {
        val process = try {
            start(openFileCommand(path, platform))
        } catch (e: IOException) {
            return OpenFileResult.Failed("Cannot open ${path.fileName}: ${e.message}")
        }
        // explorer.exe answers 1 even when it opened the file, so only the other commands are checked.
        if (platform == Platform.Windows) return OpenFileResult.Opened
        if (!process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) return OpenFileResult.Opened
        return if (process.exitValue() == 0) OpenFileResult.Opened else OpenFileResult.Failed("Cannot open ${path.fileName} (no app opens .json files?).")
    }

    private companion object {
        const val WAIT_SECONDS = 5L
    }
}
