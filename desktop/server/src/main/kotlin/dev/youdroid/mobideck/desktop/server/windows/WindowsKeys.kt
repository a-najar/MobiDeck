package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.actions.Action
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.HotkeyKeys
import dev.youdroid.mobideck.desktop.server.actions.HotkeySplit
import dev.youdroid.mobideck.desktop.server.actions.Leaf
import dev.youdroid.mobideck.desktop.server.actions.MediaCommand
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder

/**
 * Windows leaf actions → processes (build-commands.ts `buildWindows`). PURE. Hotkeys and typed text
 * go through SendKeys ([WindowsScripts.SEND_KEYS], the keys in `MD_KEYS`), `openApp` through
 * Start-Process (`MD_APP`), URLs through `rundll32 url.dll,FileProtocolHandler` (the URL its own argv
 * entry), media keys through WScript.Shell. Every PowerShell script starts as `-EncodedCommand`.
 */
internal object WindowsCommands {
    private const val RUNDLL32 = "rundll32.exe"

    /** Virtual-key codes of the media keys, sent through WScript.Shell. */
    val MEDIA_VIRTUAL_KEYS: Map<MediaCommand, Int> = mapOf(
        MediaCommand.PlayPause to 179,
        MediaCommand.Next to 176,
        MediaCommand.Previous to 177,
        MediaCommand.VolumeUp to 175,
        MediaCommand.VolumeDown to 174,
        MediaCommand.Mute to 173,
    )

    fun build(action: Action): Leaf = when (action) {
        is Action.Hotkey -> sendKeys(action.keys)?.let { Leaf.Built(sendKeysCommand(it)) } ?: hotkeyRefusal(action.keys)
        is Action.Text -> Leaf.Built(sendKeysCommand(ReferenceCommandBuilder.escapeSendKeysText(action.text)))
        is Action.OpenUrl -> Leaf.Built(Command(RUNDLL32, listOf("url.dll,FileProtocolHandler", action.url)))
        is Action.OpenApp -> Leaf.Built(PowerShell.command(WindowsScripts.START_APP, mapOf("MD_APP" to action.app)))
        // The `app` field is ignored on Windows: media keys go to whichever player has the session.
        is Action.Media -> Leaf.Built(PowerShell.command(WindowsScripts.mediaKey(MEDIA_VIRTUAL_KEYS.getValue(action.command))))
        is Action.Shell -> Leaf.Built(PowerShell.command(WindowsScripts.shellAction(action.command)))
        else -> Leaf.Refused(ReferenceCommandBuilder.NOT_AVAILABLE)
    }

    /** SendKeys of [keys] (already a SendKeys string: whitelisted tokens or escaped text). */
    fun sendKeysCommand(keys: String): Command = PowerShell.command(WindowsScripts.SEND_KEYS, mapOf("MD_KEYS" to keys))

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
