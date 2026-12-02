package dev.youdroid.mobideck.desktop.server.actions

import kotlinx.serialization.json.JsonObject

/**
 * Turns an action into the exact processes to start. PURE: nothing is executed here.
 * Reference: desktop-companion/src/actions/build-commands.ts.
 *
 * Security invariant: every script string is a constant ([HelperScripts], the constants below) or
 * is assembled only from whitelisted tokens ([HotkeyKeys]). User-supplied values (text, app names,
 * URLs) travel as environment variables or as separate argv entries, never spliced into script
 * source.
 */
class ReferenceCommandBuilder : CommandBuilder {
    /** Validates [action] (profile.json form) and builds it; an invalid action is "not available". */
    override fun build(action: JsonObject, platform: Platform): BuildResult =
        when (val validation = ActionValidator.validate(action)) {
            is ActionValidation.Valid -> build(validation.action, platform)
            is ActionValidation.Invalid -> BuildResult.Unavailable(
                "Invalid action: ${validation.errors.joinToString("; ") { it.message }}",
            )
        }

    fun build(action: Action, platform: Platform): BuildResult =
        if (platform == Platform.Unsupported) BuildResult.Unavailable(UNSUPPORTED_PLATFORM) else buildFor(action, platform)

    private fun buildFor(action: Action, platform: Platform): BuildResult = when (action) {
        is Action.PlatformVariant -> action.side(platform)?.let { buildFor(it, platform) } ?: BuildResult.Unavailable(NOT_AVAILABLE)
        is Action.Multi -> buildMulti(action, platform)
        is Action.Delay -> BuildResult.Unavailable("A delay is only valid inside a multi action")
        is Action.Meeting -> MeetingCommands.build(action, platform)
        // `snippet` / `pasteClip` are turned into plain actions by ActionPreparer before this.
        is Action.Snippet, is Action.PasteClip -> BuildResult.Unavailable(NOT_IMPLEMENTED)
        // v1.6: run by the relay service, never as a process.
        is Action.SendClipboard, is Action.SendFiles -> BuildResult.Unavailable(NOT_AVAILABLE)
        else -> {
            val single = if (platform == Platform.Mac) MacCommands.build(action) else WindowsCommands.build(action)
            when (single) {
                is Leaf.Built -> BuildResult.Ok(listOf(single.command))
                is Leaf.Refused -> BuildResult.Unavailable(single.message)
            }
        }
    }

    // v1.4: `delay` steps add to the pause before the next real step (a trailing one is dropped).
    // Everything is resolved up front: a multi that can't fully run shouldn't half-run.
    private fun buildMulti(multi: Action.Multi, platform: Platform): BuildResult {
        val commands = mutableListOf<Command>()
        var pendingDelayMs = 0L
        var stepIndex = 0
        for (child in multi.actions) {
            if (child is Action.Delay) {
                pendingDelayMs += child.ms
                continue
            }
            val built = buildFor(child, platform)
            if (built !is BuildResult.Ok) return built
            val pauseMs = if (stepIndex > 0) multi.delayMs + pendingDelayMs else pendingDelayMs
            built.commands.forEachIndexed { i, command ->
                commands += if (i == 0 && pauseMs > 0) command.copy(delayBeforeMs = command.delayBeforeMs + pauseMs) else command
            }
            pendingDelayMs = 0
            stepIndex++
        }
        return BuildResult.Ok(commands)
    }

    companion object {
        const val NOT_AVAILABLE = "Not available on this computer"
        const val UNSUPPORTED_PLATFORM = "Unsupported platform"

        /** Reply for v1.4 actions whose behaviour hasn't landed yet. */
        const val NOT_IMPLEMENTED = "Not implemented yet in this version of MobiDeck"
        const val DEFAULT_MAC_MEDIA_APP = "Music"

        /** Makes literal text safe for SendKeys, where + ^ % ~ ( ) { } [ ] are control syntax. */
        fun escapeSendKeysText(text: String): String = buildString {
            for (ch in text.replace(Regex("\r\n?"), "\n")) {
                when {
                    ch in "+^%~(){}[]" -> append('{').append(ch).append('}')
                    ch == '\n' -> append("{ENTER}")
                    ch == '\t' -> append("{TAB}")
                    // Other control chars have no sensible keystroke.
                    ch < ' ' || ch == '\u007f' -> Unit
                    else -> append(ch)
                }
            }
        }
    }
}

/** One leaf action's command, or why it can't run here. */
internal sealed interface Leaf {
    data class Built(val command: Command) : Leaf

    data class Refused(val message: String) : Leaf
}

internal const val OSASCRIPT = "/usr/bin/osascript"
internal const val POWERSHELL = "powershell.exe"
internal val POWERSHELL_FLAGS = listOf("-NoProfile", "-NonInteractive", "-Command")

internal fun osascript(lines: List<String>, env: Map<String, String> = emptyMap()): Command =
    Command(OSASCRIPT, lines.flatMap { listOf("-e", it) }, env)

internal fun jxa(script: String, env: Map<String, String> = emptyMap()): Command =
    Command(OSASCRIPT, listOf("-l", "JavaScript", "-e", script), env)

internal fun powershell(script: String, env: Map<String, String> = emptyMap()): Command =
    Command(POWERSHELL, POWERSHELL_FLAGS + script, env)

internal object MacCommands {
    private const val OPEN = "/usr/bin/open"
    private const val POSIX_SHELL = "/bin/sh"

    // `system attribute` decodes the environment as MacRoman and mangles non-ASCII text, so read
    // variables through Foundation instead, which decodes UTF-8 correctly.
    val ENV_PRELUDE = listOf(
        "use framework \"Foundation\"",
        "use scripting additions",
        "on mdEnv(varName)",
        "return (current application's NSProcessInfo's processInfo()'s environment()'s objectForKey:varName) as text",
        "end mdEnv",
    )

    private val VOLUME_SCRIPTS = mapOf(
        MediaCommand.VolumeUp to "set volume output volume ((output volume of (get volume settings)) + 6)",
        MediaCommand.VolumeDown to "set volume output volume ((output volume of (get volume settings)) - 6)",
        MediaCommand.Mute to "set volume output muted (not (output muted of (get volume settings)))",
    )

    // Borrow Music's dictionary so the verbs compile against a target chosen at run time.
    private val PLAYER_VERBS = mapOf(
        MediaCommand.PlayPause to "playpause",
        MediaCommand.Next to "next track",
        MediaCommand.Previous to "previous track",
    )

    // NX_KEYTYPE_*: the same events as the media keys on a Mac keyboard (they control whatever
    // is playing and never launch an app).
    private val MEDIA_KEY_CODES = mapOf(MediaCommand.PlayPause to 16, MediaCommand.Next to 17, MediaCommand.Previous to 18)

    fun build(action: Action): Leaf = when (action) {
        is Action.Hotkey -> keystrokeLine(action.keys)
        is Action.Text -> Leaf.Built(jxa(HelperScripts.MAC_TYPE_TEXT_JXA, mapOf("MD_TEXT" to action.text)))
        is Action.OpenUrl -> Leaf.Built(Command(OPEN, listOf(action.url)))
        is Action.OpenApp -> Leaf.Built(Command(OPEN, listOf("-a", action.app)))
        is Action.Media -> Leaf.Built(media(action))
        // The one deliberate shell: the command is the user's own config, not phone input.
        is Action.Shell -> Leaf.Built(Command(POSIX_SHELL, listOf("-c", action.command)))
        else -> Leaf.Refused(ReferenceCommandBuilder.NOT_AVAILABLE)
    }

    /** The `tell application "System Events" to …` line for [keys], or why it can't be sent. */
    fun keystrokeLine(keys: List<String>): Leaf {
        val split = when (val result = HotkeyKeys.split(keys)) {
            is HotkeySplit.Invalid -> return Leaf.Refused("Invalid hotkey: ${result.reason}")
            is HotkeySplit.Ok -> result.hotkey
        }
        val key = HotkeyKeys.macKey(split.key)
        val reason = HotkeyKeys.unavailableReason(split, Platform.Mac)
        if (reason != null || key == null) return Leaf.Refused("${ReferenceCommandBuilder.NOT_AVAILABLE}: ${reason ?: split.key}")
        val verb = when (key) {
            is MacKey.Keystroke -> "keystroke \"${key.character}\""
            is MacKey.KeyCode -> "key code ${key.code}"
        }
        val modifiers = split.modifiers.mapNotNull(HotkeyKeys.MAC_MODIFIERS::get).distinct()
        val using = if (modifiers.isEmpty()) "" else " using {${modifiers.joinToString(", ")}}"
        return Leaf.Built(osascript(listOf("tell application \"System Events\" to $verb$using")))
    }

    private fun media(action: Action.Media): Command {
        VOLUME_SCRIPTS[action.command]?.let { return osascript(listOf(it)) }
        val app = action.app
            // No player named: behave like the keyboard's media keys (controls what's playing).
            ?: return jxa(HelperScripts.MAC_MEDIA_KEY_JXA, mapOf("MD_MEDIA_KEY" to MEDIA_KEY_CODES.getValue(action.command).toString()))
        return osascript(
            ENV_PRELUDE + listOf(
                "set mdApp to mdEnv(\"MD_APP\")",
                "using terms from application \"Music\"",
                "tell application mdApp to ${PLAYER_VERBS.getValue(action.command)}",
                "end using terms from",
            ),
            mapOf("MD_APP" to app),
        )
    }
}

internal object WindowsCommands {
    private const val RUNDLL32 = "rundll32.exe"
    private const val SENDKEYS_SCRIPT = "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait(\$env:MD_KEYS)"
    private const val START_APP_SCRIPT = "Start-Process -FilePath \$env:MD_APP"

    // Virtual-key codes for media keys, sent through WScript.Shell.
    private val MEDIA_CHARS = mapOf(
        MediaCommand.PlayPause to 179,
        MediaCommand.Next to 176,
        MediaCommand.Previous to 177,
        MediaCommand.VolumeUp to 175,
        MediaCommand.VolumeDown to 174,
        MediaCommand.Mute to 173,
    )

    fun build(action: Action): Leaf = when (action) {
        is Action.Hotkey -> sendKeys(action.keys)?.let { Leaf.Built(powershell(SENDKEYS_SCRIPT, mapOf("MD_KEYS" to it))) }
            ?: hotkeyRefusal(action.keys)
        is Action.Text -> Leaf.Built(powershell(SENDKEYS_SCRIPT, mapOf("MD_KEYS" to ReferenceCommandBuilder.escapeSendKeysText(action.text))))
        is Action.OpenUrl -> Leaf.Built(Command(RUNDLL32, listOf("url.dll,FileProtocolHandler", action.url)))
        is Action.OpenApp -> Leaf.Built(powershell(START_APP_SCRIPT, mapOf("MD_APP" to action.app)))
        // The `app` field is ignored on Windows: media keys go to whichever player has the session.
        is Action.Media -> Leaf.Built(powershell("(New-Object -ComObject WScript.Shell).SendKeys([char]${MEDIA_CHARS.getValue(action.command)})"))
        is Action.Shell -> Leaf.Built(powershell(action.command))
        else -> Leaf.Refused(ReferenceCommandBuilder.NOT_AVAILABLE)
    }

    /** The SendKeys string for [keys] (whitelisted tokens only), or null when it can't be sent. */
    fun sendKeys(keys: List<String>): String? {
        val split = (HotkeyKeys.split(keys) as? HotkeySplit.Ok)?.hotkey ?: return null
        if (HotkeyKeys.unavailableReason(split, Platform.Windows) != null) return null
        val key = HotkeyKeys.windowsKey(split.key) ?: return null
        val prefix = split.modifiers.map { HotkeyKeys.WINDOWS_MODIFIERS[it] ?: "" }.distinct().joinToString("")
        return prefix + key
    }

    private fun hotkeyRefusal(keys: List<String>): Leaf.Refused {
        val split = when (val result = HotkeyKeys.split(keys)) {
            is HotkeySplit.Invalid -> return Leaf.Refused("Invalid hotkey: ${result.reason}")
            is HotkeySplit.Ok -> result.hotkey
        }
        val reason = HotkeyKeys.unavailableReason(split, Platform.Windows) ?: split.key
        return Leaf.Refused("${ReferenceCommandBuilder.NOT_AVAILABLE}: $reason")
    }
}
