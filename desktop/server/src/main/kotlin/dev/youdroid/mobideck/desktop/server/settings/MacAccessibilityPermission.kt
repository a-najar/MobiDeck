package dev.youdroid.mobideck.desktop.server.settings

import java.io.IOException
import java.util.concurrent.TimeUnit

/** OS edge: runs one short command (argv, no shell) and returns its stdout, or null when it failed. */
fun interface ShortCommand {
    fun run(argv: List<String>): String?
}

/** [ProcessBuilder]: stdout as text when the command exits 0 within [timeoutMs], else null (blocking). */
class SystemShortCommand(private val timeoutMs: Long = DEFAULT_TIMEOUT_MS) : ShortCommand {
    override fun run(argv: List<String>): String? = try {
        val process = ProcessBuilder(argv).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        // The answers are a few bytes (never fill the pipe), so waiting before reading cannot block.
        when {
            !process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) -> null.also { process.destroyForcibly() }
            process.exitValue() != 0 -> null
            else -> process.inputStream.bufferedReader().use { it.readText() }
        }
    } catch (_: IOException) {
        null
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 10_000L
    }
}

/**
 * macOS Accessibility through `AXIsProcessTrusted`, asked by a JXA one-liner (`osascript`) instead of
 * a native binding: macOS attributes the child to the same responsible app as this JVM (Terminal or
 * the IDE in development, "MobiDeck Beta" when installed), which is exactly the app whose grant the
 * input helper and the hotkey scripts (also `osascript` children) need. Reference: main.ts
 * `systemPreferences.isTrustedAccessibilityClient` and the `mobideck:grant-accessibility` handler.
 *
 * Both calls block (one short process each): callers run them on the IO dispatcher.
 */
class MacAccessibilityPermission(private val commands: ShortCommand = SystemShortCommand()) : AccessibilityPermission {
    override fun isTrusted(): Boolean? = when (commands.run(jxa(CHECK_SCRIPT))?.trim()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    /**
     * Like the reference: asks with the prompt option first (adds the app to the Accessibility list and
     * shows the system alert once), then opens the pane.
     */
    override fun openSettings() {
        commands.run(jxa(PROMPT_SCRIPT))
        commands.run(listOf(OPEN, ACCESSIBILITY_SETTINGS_URL))
    }

    companion object {
        /** main.ts `ACCESSIBILITY_SETTINGS_URL`. */
        const val ACCESSIBILITY_SETTINGS_URL = "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"
        private const val OSASCRIPT = "/usr/bin/osascript"
        private const val OPEN = "/usr/bin/open"
        internal const val CHECK_SCRIPT = "ObjC.import('ApplicationServices'); $.AXIsProcessTrusted()"
        internal const val PROMPT_SCRIPT =
            "ObjC.import('ApplicationServices'); $.AXIsProcessTrustedWithOptions($({AXTrustedCheckOptionPrompt: true}))"

        internal fun jxa(script: String) = listOf(OSASCRIPT, "-l", "JavaScript", "-e", script)
    }
}
