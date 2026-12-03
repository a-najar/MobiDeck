package dev.youdroid.mobideck.desktop.server.images

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ProcessLauncher
import dev.youdroid.mobideck.desktop.server.actions.ProcessOutcome
import dev.youdroid.mobideck.desktop.server.actions.SystemProcessLauncher
import dev.youdroid.mobideck.desktop.server.windows.PowerShellErrors
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A picture could not be produced; [message] is one short, readable reason. */
class ImageLoadException(message: String) : Exception(message)

/**
 * Turns an [ImageSource] into PNG bytes of at most 256×256 px. Reference: resolver.ts `ImageLoader`.
 * Throws [ImageLoadException] with a short reason.
 */
fun interface ImageLoader {
    suspend fun load(source: ImageSource): ByteArray

    companion object {
        /** No conversions at all (tests, unsupported platforms): every source fails. */
        val NONE = ImageLoader { throw ImageLoadException("images are not supported on this platform") }
    }
}

/**
 * Runs the platform's conversion commands ([imageCommands]: `osascript` + `sips` on macOS,
 * PowerShell on Windows) in a private temp dir (0700) and always cleans up. Reference: resolver.ts
 * `createProcessImageLoader`.
 */
class ProcessImageLoader(
    private val platform: Platform,
    private val launcher: ProcessLauncher = SystemProcessLauncher,
    private val makeWorkDir: () -> Path = ::privateTempDir,
    private val timeoutMs: Long = IMAGE_COMMAND_TIMEOUT_MS,
) : ImageLoader {
    override suspend fun load(source: ImageSource): ByteArray = withContext(Dispatchers.IO) {
        val workDir = makeWorkDir()
        try {
            val plan = imageCommands(source, platform, workDir) ?: throw ImageLoadException("images are not supported on this platform")
            for (command in plan.commands) {
                val outcome = launcher.launch(command, timeoutMs)
                if (outcome != ProcessOutcome.Succeeded) throw ImageLoadException(describeImageFailure(outcome))
            }
            try {
                Files.readAllBytes(plan.output)
            } catch (e: IOException) {
                throw ImageLoadException("conversion failed")
            }
        } finally {
            workDir.toFile().deleteRecursively()
        }
    }

    companion object {
        const val IMAGE_COMMAND_TIMEOUT_MS = 15_000L
    }
}

private val JXA_ERROR = Regex("execution error: (?:Error: )*(.*?)(?: \\(-?\\d+\\))?$")
private const val MAX_FAILURE_LENGTH = 160

/** Tool stderr as one short line, e.g. "Application not found: Foo". resolver.ts `describeImageFailure`. */
fun describeImageFailure(outcome: ProcessOutcome): String {
    val stderr = when (outcome) {
        ProcessOutcome.NotFound -> return "required system tool not found"
        is ProcessOutcome.TimedOut -> return "timed out"
        is ProcessOutcome.Failed -> PowerShellErrors.readable(outcome.stderr) // Windows: CLIXML (phase 7 review)
        ProcessOutcome.Succeeded -> ""
    }
    val line = stderr.split(Regex("\\r?\\n")).map(String::trim).firstOrNull { it.isNotEmpty() } ?: return "conversion failed"
    // osascript: "…: execution error: Error: Error: Application not found: Foo (-2700)"
    val jxa = JXA_ERROR.find(line)?.groupValues?.get(1)
    return (jxa ?: line).take(MAX_FAILURE_LENGTH)
}

private fun privateTempDir(): Path = try {
    Files.createTempDirectory("mobideck-img-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
} catch (_: UnsupportedOperationException) {
    Files.createTempDirectory("mobideck-img-")
}
