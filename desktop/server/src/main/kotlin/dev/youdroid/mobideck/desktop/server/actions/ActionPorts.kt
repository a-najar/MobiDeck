package dev.youdroid.mobideck.desktop.server.actions

import kotlinx.serialization.json.JsonObject

// Key actions: profile.json action (JSON) -> validated -> argv commands -> executed.
// Reference: desktop-companion/src/actions (validate.ts, build-commands.ts, executor.ts).
// Trust rule: the phone only says "key X pressed"; actions are read from THIS computer's profile.

/** Desktop OS as far as actions are concerned. Linux is unsupported (as in the reference). */
enum class Platform {
    Mac,
    Windows,
    Unsupported,
    ;

    companion object {
        fun current(osName: String = System.getProperty("os.name").orEmpty()): Platform = when {
            osName.startsWith("Mac", ignoreCase = true) -> Mac
            osName.startsWith("Windows", ignoreCase = true) -> Windows
            else -> Unsupported
        }
    }
}

/**
 * One process to start: argv only, never through a shell (the only shell ever spawned is the one
 * an explicit `shell` action names in its argv). Values reach scripts through [env], never by
 * string interpolation into a script.
 */
data class Command(
    val file: String,
    val args: List<String>,
    val env: Map<String, String> = emptyMap(),
    /** Pause before starting this command (`multi` delays). */
    val delayBeforeMs: Long = 0,
)

sealed interface BuildResult {
    data class Ok(val commands: List<Command>) : BuildResult

    /** Shown to the user as the press result, e.g. "Not available on this computer", "Unsupported platform". */
    data class Unavailable(val message: String) : BuildResult
}

/**
 * Validated action → commands. Pure (no I/O): reference `buildCommands(action, platform)`.
 * [action] is one `action` object of profile.json, already validated by the profile loader.
 */
fun interface CommandBuilder {
    fun build(action: JsonObject, platform: Platform): BuildResult
}

/** Outcome of running commands; becomes `pressResult`. */
data class ExecutionResult(
    val ok: Boolean,
    /** Failure text for the phone (the server clamps it to 200 chars). */
    val message: String? = null,
    /** macOS refused synthetic input because Accessibility isn't granted; the UI shows how to fix it. */
    val accessibilityBlocked: Boolean = false,
)

/**
 * Runs commands in order, stopping at the first failure. Reference: `createProcessExecutor` in
 * actions/executor.ts — `ProcessBuilder` with argv, a 15 s timeout per command, stderr mapped to a
 * short message, Accessibility errors detected. A dry-run implementation records instead of running.
 */
interface ActionRunner {
    suspend fun run(commands: List<Command>): ExecutionResult
}
