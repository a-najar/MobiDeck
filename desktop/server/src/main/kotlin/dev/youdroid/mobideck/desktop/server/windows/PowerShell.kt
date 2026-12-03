package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Command
import java.util.Base64

// Phase 7 FOUNDATION: how the Kotlin companion starts PowerShell on Windows.
//
// The reference passes its constant scripts as `-Command <script>`. Node quotes each argv entry for
// CreateProcess (libuv escapes inner quotes); Java's ProcessBuilder on Windows does not escape inner
// double quotes, so a script with `"` would reach powershell.exe mangled. `-EncodedCommand` (Base64 of
// the UTF-16LE script) has no quotes or spaces: the script arrives byte for byte, whatever it holds.
// The script text itself stays the reference's constant (resources kept byte-identical by
// desktop-companion/src/helper-scripts-sync.test.ts); values still travel in the environment or on
// stdin, never in the script.

/**
 * A constant PowerShell script: a resource under `mobideck/scripts/` (ported byte for byte from a
 * TypeScript constant) or a constant in code. Never assembled from user data — there is deliberately
 * no way to build one from a template.
 */
class PowerShellScript private constructor(
    /** For logs and fakes, e.g. `windows-input-helper.ps1`. */
    val name: String,
    val source: String,
) {
    override fun equals(other: Any?): Boolean = other is PowerShellScript && other.name == name && other.source == source

    override fun hashCode(): Int = 31 * name.hashCode() + source.hashCode()

    override fun toString(): String = "PowerShellScript($name, ${source.length} chars)"

    companion object {
        private const val RESOURCE_DIR = "/mobideck/scripts/"

        /** `mobideck/scripts/<name>` from the classpath (UTF-8); fails fast when it is missing. */
        fun resource(name: String): PowerShellScript {
            require(name.endsWith(".ps1") && '/' !in name && '\\' !in name) { "not a script resource name: $name" }
            val stream = requireNotNull(PowerShellScript::class.java.getResourceAsStream(RESOURCE_DIR + name)) {
                "missing PowerShell script resource $name"
            }
            return PowerShellScript(name, stream.use { it.readBytes().toString(Charsets.UTF_8) })
        }

        /** A script constant in Kotlin code (a port of a TypeScript constant); [source] must be a literal. */
        fun constant(name: String, source: String): PowerShellScript = PowerShellScript(name, source)
    }
}

/**
 * Builds the argv that starts a [PowerShellScript]: Windows PowerShell 5.1 (`powershell.exe`, on every
 * supported Windows; not `pwsh`), no profile, no prompts, execution policy bypassed for this process
 * only, the script as `-EncodedCommand`. PURE: tested on macOS.
 *
 * Java starts Windows children with `CREATE_NO_WINDOW`, so no console window flashes.
 */
object PowerShell {
    const val EXECUTABLE = "powershell.exe"

    /** Before the script; `-STA` (clipboard readers, as the reference) is added after these. */
    val FLAGS: List<String> = listOf("-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass")

    const val STA_FLAG = "-STA"
    const val ENCODED_COMMAND_FLAG = "-EncodedCommand"

    /**
     * Longest script accepted: Base64 of UTF-16LE is 8/3 of its length, and a Windows command line is
     * at most 32,767 chars (10,000 chars → 26,668). The largest reference script (the input helper)
     * is about 4,100.
     */
    const val MAX_SCRIPT_CHARS = 10_000

    /** The [Command] that runs [script] with [env] on top of the inherited environment. */
    fun command(script: PowerShellScript, env: Map<String, String> = emptyMap(), sta: Boolean = false, delayBeforeMs: Long = 0): Command {
        require(script.source.length <= MAX_SCRIPT_CHARS) {
            "${script.name} is ${script.source.length} chars; over $MAX_SCRIPT_CHARS it does not fit a Windows command line"
        }
        val args = FLAGS + listOfNotNull(STA_FLAG.takeIf { sta }) + listOf(ENCODED_COMMAND_FLAG, encode(script.source))
        return Command(file = EXECUTABLE, args = args, env = env, delayBeforeMs = delayBeforeMs)
    }

    /** `-EncodedCommand`'s format: Base64 of the UTF-16LE bytes. */
    fun encode(source: String): String = Base64.getEncoder().encodeToString(source.toByteArray(Charsets.UTF_16LE))

    /** The script text a [command] built by [command] runs; null for any other command. For tests, fakes and logs. */
    fun scriptOf(command: Command): String? {
        if (command.file != EXECUTABLE) return null
        val at = command.args.indexOf(ENCODED_COMMAND_FLAG)
        val encoded = command.args.getOrNull(at + 1)?.takeIf { at >= 0 } ?: return null
        return runCatching { Base64.getDecoder().decode(encoded).toString(Charsets.UTF_16LE) }.getOrNull()
    }

    /** True when [command] starts PowerShell in a single-threaded apartment. */
    fun isSta(command: Command): Boolean = command.file == EXECUTABLE && STA_FLAG in command.args
}
