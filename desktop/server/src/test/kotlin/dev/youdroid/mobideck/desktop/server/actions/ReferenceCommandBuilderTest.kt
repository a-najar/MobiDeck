package dev.youdroid.mobideck.desktop.server.actions

import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder.Companion.NOT_AVAILABLE
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder.Companion.UNSUPPORTED_PLATFORM
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder.Companion.escapeSendKeysText
import dev.youdroid.mobideck.desktop.server.windows.PowerShell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

// Port of desktop-companion/src/actions/build-commands.test.ts.
class ReferenceCommandBuilderTest {
    private val builder = ReferenceCommandBuilder()

    private fun commands(result: BuildResult): List<Command> = when (result) {
        is BuildResult.Ok -> result.commands
        is BuildResult.Unavailable -> fail(result.message)
    }

    private fun only(result: BuildResult): Command = commands(result).single()

    private fun build(action: Action, platform: Platform = Platform.Mac) = builder.build(action, platform)

    /** osascript -e lines joined back into the script source. */
    private fun appleScript(command: Command): String {
        assertEquals("/usr/bin/osascript", command.file)
        return command.args.filterIndexed { i, _ -> i % 2 == 1 }.joinToString("\n")
    }

    /**
     * Phase 7: the reference passes `-NoProfile -NonInteractive -Command <script>`; the Kotlin companion
     * passes the same script as `-EncodedCommand` (see windows/PowerShell.kt), so this decodes it and
     * the ported cases compare the script text, as the TS helper does.
     */
    private fun powershellScript(command: Command): String {
        assertEquals("powershell.exe", command.file)
        assertEquals(PowerShell.FLAGS + PowerShell.ENCODED_COMMAND_FLAG, command.args.dropLast(1))
        return PowerShell.scriptOf(command) ?: fail("not a PowerShell command: $command")
    }

    private fun unavailable(result: BuildResult): String = (result as? BuildResult.Unavailable)?.message ?: fail("expected unavailable, got $result")

    // ---- mac ----

    @Test
    fun `mac hotkey with modifiers uses whitelisted keystroke`() {
        val c = only(build(Action.Hotkey(listOf("cmd", "shift", "4"))))
        assertEquals("tell application \"System Events\" to keystroke \"4\" using {command down, shift down}", appleScript(c))
        assertEquals(emptyMap(), c.env)
    }

    @Test
    fun `mac hotkey for named keys uses key code, without using when unmodified`() {
        assertEquals("tell application \"System Events\" to key code 36", appleScript(only(build(Action.Hotkey(listOf("enter"))))))
        assertEquals(
            "tell application \"System Events\" to key code 96 using {control down, option down}",
            appleScript(only(build(Action.Hotkey(listOf("ctrl", "alt", "F5"))))),
        )
    }

    @Test
    fun `mac hotkey with a key macOS lacks is not available`() {
        assertTrue(unavailable(build(Action.Hotkey(listOf("f24")))).startsWith(NOT_AVAILABLE))
    }

    @Test
    fun `the JXA scripts keep their escapes and safety checks`() {
        assertTrue("ch === '\\n'" in HelperScripts.MAC_TYPE_TEXT_JXA, "newline check must be an escape, not a raw line break")
        assertTrue("CGEventKeyboardSetUnicodeString" in HelperScripts.MAC_TYPE_TEXT_JXA)
        assertTrue("rangeOfComposedCharacterSequenceAtIndex" in HelperScripts.MAC_TYPE_TEXT_JXA, "never splits an emoji")
        assertTrue("AXIsProcessTrusted" in HelperScripts.MAC_TYPE_TEXT_JXA)
        assertFalse("keystroke" in HelperScripts.MAC_TYPE_TEXT_JXA)
        assertTrue("AXIsProcessTrusted" in HelperScripts.MAC_MEDIA_KEY_JXA, "fails loudly instead of being dropped without Accessibility")
        assertTrue("MD_MEDIA_KEY" in HelperScripts.MAC_MEDIA_KEY_JXA)
    }

    @Test
    fun `mac text goes through MD_TEXT and is typed as Unicode key events`() {
        val c = only(build(Action.Text("Thanks 🙏")))
        assertEquals(mapOf("MD_TEXT" to "Thanks 🙏"), c.env)
        assertEquals(listOf("-l", "JavaScript", "-e", HelperScripts.MAC_TYPE_TEXT_JXA), c.args)
    }

    @Test
    fun `mac openUrl and openApp pass the value as argv to open`() {
        assertEquals(Command("/usr/bin/open", listOf("https://example.com/")), only(build(Action.OpenUrl("https://example.com/"))))
        assertEquals(Command("/usr/bin/open", listOf("-a", "Spotify")), only(build(Action.OpenApp("Spotify"))))
    }

    @Test
    fun `mac openApp accepts a full app bundle path`() {
        val app = "/Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app"
        assertEquals(Command("/usr/bin/open", listOf("-a", app)), only(build(Action.PlatformVariant(mac = Action.OpenApp(app)))))
    }

    @Test
    fun `mac media - volume constants, media keys without a player, a named player targeted`() {
        for (command in listOf(MediaCommand.VolumeUp, MediaCommand.VolumeDown, MediaCommand.Mute)) {
            val c = only(build(Action.Media(command)))
            assertTrue("volume" in appleScript(c))
            assertEquals(emptyMap(), c.env)
        }
        val codes = mapOf(MediaCommand.PlayPause to "16", MediaCommand.Next to "17", MediaCommand.Previous to "18")
        for ((command, code) in codes) {
            val c = only(build(Action.Media(command)))
            assertEquals(listOf("-l", "JavaScript", "-e", HelperScripts.MAC_MEDIA_KEY_JXA), c.args)
            assertEquals(mapOf("MD_MEDIA_KEY" to code), c.env)
            assertFalse("Music" in c.args.joinToString(" "))
        }
        val next = only(build(Action.Media(MediaCommand.Next, "Spotify")))
        assertEquals(mapOf("MD_APP" to "Spotify"), next.env)
        assertTrue("next track" in appleScript(next))
        assertTrue("tell application mdApp to playpause" in appleScript(only(build(Action.Media(MediaCommand.PlayPause, "Music")))))
    }

    @Test
    fun `mac shell runs bin sh -c with the configured command`() {
        assertEquals(Command("/bin/sh", listOf("-c", "echo hi")), only(build(Action.Shell("echo hi"))))
    }

    // ---- windows ----

    @Test
    fun `windows hotkey builds a SendKeys string from whitelisted tokens in MD_KEYS`() {
        val c = only(build(Action.Hotkey(listOf("ctrl", "shift", "escape")), Platform.Windows))
        assertEquals(mapOf("MD_KEYS" to "^+{ESC}"), c.env)
        assertTrue("SendWait(\$env:MD_KEYS)" in powershellScript(c))
        assertEquals(mapOf("MD_KEYS" to "%{F4}"), only(build(Action.Hotkey(listOf("alt", "f4")), Platform.Windows)).env)
        assertEquals(mapOf("MD_KEYS" to "^%s"), only(build(Action.Hotkey(listOf("ctrl", "alt", "s")), Platform.Windows)).env)
    }

    @Test
    fun `windows hotkey needing cmd, win or F17 and up is not available`() {
        for (keys in listOf(listOf("cmd", "d"), listOf("win", "d"), listOf("f20"))) {
            assertTrue(unavailable(build(Action.Hotkey(keys), Platform.Windows)).startsWith(NOT_AVAILABLE), keys.joinToString("+"))
        }
    }

    @Test
    fun `windows text escapes SendKeys metacharacters and passes them via MD_KEYS`() {
        assertEquals(mapOf("MD_KEYS" to "a{+}b"), only(build(Action.Text("a+b"), Platform.Windows)).env)
    }

    @Test
    fun `windows openUrl uses rundll32 with the url as its own argv entry`() {
        assertEquals(
            Command("rundll32.exe", listOf("url.dll,FileProtocolHandler", "https://example.com/")),
            only(build(Action.OpenUrl("https://example.com/"), Platform.Windows)),
        )
    }

    @Test
    fun `windows openApp uses Start-Process with MD_APP, also for Start Menu lnk paths`() {
        val c = only(build(Action.OpenApp("notepad"), Platform.Windows))
        assertEquals("Start-Process -FilePath \$env:MD_APP", powershellScript(c))
        assertEquals(mapOf("MD_APP" to "notepad"), c.env)
        val app = "C:\\ProgramData\\Microsoft\\Windows\\Start Menu\\Programs\\Spotify & Co\\Spotify.lnk"
        assertEquals(mapOf("MD_APP" to app), only(build(Action.PlatformVariant(windows = Action.OpenApp(app)), Platform.Windows)).env)
    }

    @Test
    fun `windows media sends virtual key codes`() {
        val expected = mapOf(
            MediaCommand.PlayPause to 179, MediaCommand.Next to 176, MediaCommand.Previous to 177,
            MediaCommand.VolumeUp to 175, MediaCommand.VolumeDown to 174, MediaCommand.Mute to 173,
        )
        for ((command, code) in expected) {
            val c = only(build(Action.Media(command, "ignored"), Platform.Windows))
            assertEquals("(New-Object -ComObject WScript.Shell).SendKeys([char]$code)", powershellScript(c))
            assertEquals(emptyMap(), c.env)
        }
    }

    @Test
    fun `windows shell runs through PowerShell`() {
        assertEquals("Get-Date", powershellScript(only(build(Action.Shell("Get-Date"), Platform.Windows))))
    }

    @Test
    fun `windows scripts are the reference constants and the text travels whole, quotes and Unicode included`() {
        assertEquals(
            "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait(\$env:MD_KEYS)",
            powershellScript(only(build(Action.Text("x"), Platform.Windows))),
        )
        val text = "say \"hi\" — 'ok' 👍🏽 é\n"
        val c = only(build(Action.Text(text), Platform.Windows))
        assertEquals(mapOf("MD_KEYS" to "say \"hi\" — 'ok' 👍🏽 é{ENTER}"), c.env)
        assertTrue(c.args.none { '"' in it || ' ' in it }, "no argv entry for Java to re-quote on Windows")
    }

    @Test
    fun `windows multi without delay steps behaves exactly as before (v14-actions)`() {
        val multi = Action.Multi(listOf(Action.Text("a"), Action.Text("b")), delayMs = 100)
        assertEquals(listOf(0L, 100L), commands(build(multi, Platform.Windows)).map { it.delayBeforeMs })
    }

    // ---- variants, multi and platforms ----

    @Test
    fun `picks the platform variant or reports it unavailable`() {
        val variant = Action.PlatformVariant(mac = Action.OpenApp("Safari"))
        assertEquals(listOf("-a", "Safari"), only(build(variant)).args)
        assertEquals(BuildResult.Unavailable(NOT_AVAILABLE), build(variant, Platform.Windows))
    }

    @Test
    fun `returns Unsupported platform elsewhere`() {
        assertEquals(BuildResult.Unavailable(UNSUPPORTED_PLATFORM), build(Action.Text("x"), Platform.Unsupported))
    }

    @Test
    fun `flattens multi with delays between actions`() {
        val multi = Action.Multi(
            delayMs = 250,
            actions = listOf(
                Action.Hotkey(listOf("cmd", "c")),
                Action.Multi(delayMs = 0, actions = listOf(Action.Text("a"), Action.Text("b"))),
            ),
        )
        assertEquals(listOf(0L, 250L, 0L), commands(build(multi)).map { it.delayBeforeMs })
    }

    @Test
    fun `a multi with an unavailable child does not partially run`() {
        val multi = Action.Multi(delayMs = 0, actions = listOf(Action.Text("a"), Action.PlatformVariant(windows = Action.Text("b"))))
        assertEquals(BuildResult.Unavailable(NOT_AVAILABLE), build(multi))
    }

    @Test
    fun `the JSON port validates first and builds the same commands`() {
        val json = Json.parseToJsonElement("""{"type":"hotkey","keys":["CMD","c"]}""").jsonObject
        assertEquals(build(Action.Hotkey(listOf("cmd", "c"))), builder.build(json, Platform.Mac))
        val invalid = Json.parseToJsonElement("""{"type":"hotkey","keys":["cmd"]}""").jsonObject
        assertTrue(unavailable(builder.build(invalid, Platform.Mac)).startsWith("Invalid action: hotkey must contain exactly one non-modifier key"))
    }

    // ---- injection resistance ----

    private val payloads = listOf(
        "\"; rm -rf ~ #",
        "\$(touch /tmp/pwned)",
        "`touch /tmp/pwned`",
        "it's \"quoted\" \\ end",
        "+^%~(){}[]",
        "\" & do shell script \"touch /tmp/pwned\" & \"",
        "\$env:PATH; Remove-Item -Recurse C:\\",
    )

    /** Every place a value may NOT appear: the program and any script source. */
    private fun scriptSources(command: Command): List<String> = when (command.file) {
        "/usr/bin/osascript" -> listOf(command.file, appleScript(command))
        "powershell.exe" -> listOf(command.file, powershellScript(command))
        else -> listOf(command.file)
    }

    @Test
    fun `keeps payloads out of script source`() {
        for (payload in payloads) {
            val cases = listOf(
                Action.Text(payload) to Platform.Mac,
                Action.Text(payload) to Platform.Windows,
                Action.OpenApp(payload) to Platform.Mac,
                Action.OpenApp(payload) to Platform.Windows,
                Action.Media(MediaCommand.PlayPause, payload) to Platform.Mac,
                // As in the reference, URLs are passed as written here (the validator normalises them earlier).
                Action.OpenUrl("https://example.com/?q=$payload") to Platform.Mac,
                Action.OpenUrl("https://example.com/?q=$payload") to Platform.Windows,
            )
            for ((action, platform) in cases) {
                for (command in commands(build(action, platform))) {
                    for (source in scriptSources(command)) {
                        assertFalse(payload in source, "$platform $action: payload leaked into $source")
                    }
                    val carried = command.env.values + command.args
                    assertTrue(carried.any { payload in it || escapeSendKeysText(payload) in it }, "$platform $action: payload should travel in env/argv")
                    if (command.file == "/usr/bin/open" || command.file == "rundll32.exe") {
                        // As argv the value must be a whole, separate entry — never concatenated into another arg.
                        assertTrue(command.args.dropLast(1).none { payload in it })
                    }
                }
            }
        }
    }

    @Test
    fun `escapes every SendKeys metacharacter by bracing it`() {
        assertEquals("{+}{^}{%}{~}{(}{)}{{}{}}{[}{]}", escapeSendKeysText("+^%~(){}[]"))
        assertEquals("a{ENTER}b{TAB}c", escapeSendKeysText("a\r\nb\tc\u0007"))
    }

    @Test
    fun `punctuation keys for common shortcuts`() {
        assertTrue("tell application \"System Events\" to keystroke \"[\" using {command down}" in only(build(Action.Hotkey(listOf("cmd", "[")))).args)
        assertEquals("^/", only(build(Action.Hotkey(listOf("ctrl", "/")), Platform.Windows)).env["MD_KEYS"])
        assertEquals("^{]}", only(build(Action.Hotkey(listOf("ctrl", "]")), Platform.Windows)).env["MD_KEYS"])
    }

    // ---- v1.4 (v14-actions.test.ts) ----

    @Test
    fun `delay steps add to the pause before the next real step and a trailing delay is dropped`() {
        val action = Action.Multi(
            delayMs = 100,
            actions = listOf(
                Action.Delay(50), Action.Text("a"), Action.Delay(300), Action.Delay(200), Action.Text("b"), Action.Text("c"), Action.Delay(999),
            ),
        )
        assertEquals(
            listOf("a" to 50L, "b" to 600L, "c" to 100L),
            commands(build(action)).map { it.env.getValue("MD_TEXT") to it.delayBeforeMs },
        )
    }

    @Test
    fun `multi without delay steps behaves exactly as before`() {
        val built = build(Action.Multi(delayMs = 100, actions = listOf(Action.Text("a"), Action.Text("b"))), Platform.Windows)
        assertEquals(listOf(0L, 100L), commands(built).map { it.delayBeforeMs })
    }

    @Test
    fun `snippet and pasteClip answer not implemented when they reach the builder unprepared`() {
        for (action in listOf(Action.Snippet("s"), Action.PasteClip(0))) {
            assertEquals(BuildResult.Unavailable(ReferenceCommandBuilder.NOT_IMPLEMENTED), build(action))
        }
    }

    @Test
    fun `relay actions never run as a process`() {
        assertEquals(BuildResult.Unavailable(NOT_AVAILABLE), build(Action.SendClipboard("other")))
        assertEquals(BuildResult.Unavailable(NOT_AVAILABLE), build(Action.SendFiles("other"), Platform.Windows))
    }
}
