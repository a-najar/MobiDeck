package dev.youdroid.mobideck.desktop.server.input

import dev.youdroid.mobideck.desktop.server.actions.HotkeyKeys
import dev.youdroid.mobideck.desktop.server.actions.MacKey
import dev.youdroid.mobideck.desktop.server.actions.Platform
import java.util.Base64
import kotlin.math.floor

/** One command for the input helper process. Reference: desktop-companion/src/remote-input/commands.ts. */
sealed interface InputCommand {
    data object Ping : InputCommand

    data class Move(val dx: Double, val dy: Double) : InputCommand

    data class Scroll(val dx: Double, val dy: Double) : InputCommand

    data class Button(val button: PointerButton, val down: Boolean) : InputCommand

    data class Key(val key: String, val modifiers: List<Modifier>) : InputCommand

    data class Text(val text: String) : InputCommand
}

/** The helper's one-line answer to one command. */
sealed interface HelperReply {
    data class Ok(val detail: String) : HelperReply

    /** macOS Accessibility is not granted. */
    data object AccessibilityBlocked : HelperReply

    data class Error(val message: String) : HelperReply

    /** Not sent: the [SendGate] said no (remote input was switched off as the command went out). */
    data object Refused : HelperReply
}

/**
 * Whether a command may still go out, decided under the helper's lock right before its line is
 * written, so it cannot interleave with switching remote input off and closing the helper.
 */
enum class SendGate {
    Send,

    /** Only to a helper that is already running; never starts one (letting go after switching off). */
    OnlyToRunningHelper,

    Refuse,
}

sealed interface EncodedCommand {
    data class Line(val line: String) : EncodedCommand

    data class Refused(val message: String) : EncodedCommand
}

/**
 * The helper's line protocol. PURE: nothing is executed here.
 *
 * Security invariant (as for key actions): nothing from the phone is ever spliced into script
 * source. The helper script is a constant; it reads one command per line from stdin, and every
 * token in a line is a number we formatted, a whitelisted single letter, or base64.
 *
 * ```
 * p                    ping (the helper answers, nothing is posted)
 * m <dx> <dy>          relative pointer move, integer logical px (drags while a button is down)
 * s <dx> <dy>          scroll, integer px; dy > 0 scrolls towards the end of the document
 * b <l|r|m> <d|u>      mouse button down / up
 * k <code> <flags>     one key press (down + up) with modifiers; code/flags are per platform
 * t <base64 utf-8>     type this text (\n → Return, \t → Tab)
 * ```
 * Replies, one per line in order: "ok …", "ax" (Accessibility not granted), "err <message>".
 */
object InputCommands {
    private val BUTTON_LETTER = mapOf(PointerButton.Left to "l", PointerButton.Right to "r", PointerButton.Middle to "m")
    private const val MAX_ERROR_LENGTH = 200
    private const val KEY_ECHO = 24

    /** Encodes [command] for the helper of [platform] (Mac or Windows). */
    fun encode(command: InputCommand, platform: Platform): EncodedCommand = when (command) {
        InputCommand.Ping -> EncodedCommand.Line("p")
        is InputCommand.Move -> EncodedCommand.Line("m ${int(command.dx)} ${int(command.dy)}")
        is InputCommand.Scroll -> EncodedCommand.Line("s ${int(command.dx)} ${int(command.dy)}")
        is InputCommand.Button -> EncodedCommand.Line("b ${BUTTON_LETTER.getValue(command.button)} ${if (command.down) "d" else "u"}")
        is InputCommand.Text -> EncodedCommand.Line("t ${Base64.getEncoder().encodeToString(command.text.toByteArray(Charsets.UTF_8))}")
        is InputCommand.Key -> encodeKey(command, platform)
    }

    private fun encodeKey(command: InputCommand.Key, platform: Platform): EncodedCommand {
        val isMac = platform == Platform.Mac
        val code = (if (isMac) macKeyCode(command.key) else windowsVirtualKey(command.key))
            ?: return EncodedCommand.Refused(
                "Not available on this computer: \"${command.key.take(KEY_ECHO)}\" does not exist on ${if (isMac) "macOS" else "Windows"}",
            )
        val flags = if (isMac) macModifierFlags(command.modifiers).toString() else windowsModifierKeys(command.modifiers).joinToString(",").ifEmpty { "-" }
        return EncodedCommand.Line("k $code $flags")
    }

    /** JS `Math.round` (halves towards +∞), non-finite → 0, never "-0". */
    private fun int(value: Double): String {
        if (!value.isFinite()) return "0"
        val rounded = floor(value + 0.5)
        return if (rounded == 0.0) "0" else rounded.toLong().toString()
    }

    // ---- macOS ----

    // kVK_ANSI_* virtual key codes (HIToolbox Events.h). These name a *physical* key position, which
    // is what a remote keyboard shortcut means (cmd-c is the key labelled C on a US keyboard).
    private val MAC_ANSI_CODES = mapOf(
        "a" to 0, "s" to 1, "d" to 2, "f" to 3, "h" to 4, "g" to 5, "z" to 6, "x" to 7, "c" to 8, "v" to 9, "b" to 11,
        "q" to 12, "w" to 13, "e" to 14, "r" to 15, "y" to 16, "t" to 17, "1" to 18, "2" to 19, "3" to 20, "4" to 21,
        "6" to 22, "5" to 23, "9" to 25, "7" to 26, "8" to 28, "0" to 29, "]" to 30, "o" to 31, "u" to 32, "[" to 33,
        "i" to 34, "p" to 35, "l" to 37, "j" to 38, "k" to 40, "/" to 44, "n" to 45, "m" to 46,
    )

    fun macKeyCode(name: String): Int? = MAC_ANSI_CODES[name] ?: (HotkeyKeys.macKey(name) as? MacKey.KeyCode)?.code

    // CGEventFlags masks. `win` is ⌘ on a Mac, as for hotkey actions.
    private val MAC_FLAG = mapOf(
        Modifier.Shift to 0x20000,
        Modifier.Ctrl to 0x40000,
        Modifier.Alt to 0x80000,
        Modifier.Cmd to 0x100000,
        Modifier.Win to 0x100000,
    )

    fun macModifierFlags(modifiers: List<Modifier>): Int = modifiers.fold(0) { flags, modifier -> flags or MAC_FLAG.getValue(modifier) }

    // ---- Windows ----

    // Virtual-key codes (WinUser.h). SendInput, unlike SendKeys, can press the Windows key, so cmd
    // and win both map to it.
    private val WINDOWS_NAMED_VK = mapOf(
        "enter" to 0x0d, "tab" to 0x09, "space" to 0x20, "escape" to 0x1b, "backspace" to 0x08, "delete" to 0x2e,
        "up" to 0x26, "down" to 0x28, "left" to 0x25, "right" to 0x27, "home" to 0x24, "end" to 0x23,
        "pageup" to 0x21, "pagedown" to 0x22,
        "[" to 0xdb, // VK_OEM_4
        "]" to 0xdd, // VK_OEM_6
        "/" to 0xbf, // VK_OEM_2
    )
    private val LETTER = Regex("^[a-z]$")
    private val DIGIT = Regex("^[0-9]$")
    private val FKEY = Regex("^f(\\d{1,2})$")
    private const val VK_F1_MINUS_ONE = 0x6f

    fun windowsVirtualKey(name: String): Int? {
        if (LETTER.matches(name)) return name.uppercase()[0].code
        if (DIGIT.matches(name)) return name[0].code
        FKEY.matchEntire(name)?.let { match ->
            val n = match.groupValues[1].toInt()
            return if (n in 1..24) VK_F1_MINUS_ONE + n else null // VK_F1 = 0x70 … VK_F24 = 0x87
        }
        return WINDOWS_NAMED_VK[name]
    }

    private val WINDOWS_MODIFIER_VK = mapOf(
        Modifier.Shift to 0x10,
        Modifier.Ctrl to 0x11,
        Modifier.Alt to 0x12,
        Modifier.Cmd to 0x5b, // VK_LWIN
        Modifier.Win to 0x5b,
    )

    /** Modifier virtual keys to hold around the key, de-duplicated (cmd and win are the same key). */
    fun windowsModifierKeys(modifiers: List<Modifier>): List<Int> = modifiers.map(WINDOWS_MODIFIER_VK::getValue).distinct()

    // ---- replies ----

    fun parseReply(line: String): HelperReply {
        val trimmed = line.trim()
        return when {
            trimmed == "ok" || trimmed.startsWith("ok ") -> HelperReply.Ok(trimmed.drop(3))
            trimmed == "ax" -> HelperReply.AccessibilityBlocked
            trimmed.startsWith("err") -> HelperReply.Error(trimmed.drop(4).take(MAX_ERROR_LENGTH).ifEmpty { "Input failed" })
            else -> HelperReply.Error("Unexpected reply from the input helper")
        }
    }
}
