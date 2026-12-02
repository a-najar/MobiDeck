package dev.youdroid.mobideck.desktop.server.actions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// Port of the action cases of desktop-companion/src/config.test.ts and config-v14.test.ts, plus
// the normalisation the reference's validate.ts applies.
class ActionValidatorTest {
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun valid(text: String): Action = assertIs<ActionValidation.Valid>(ActionValidator.validate(json(text)), text).action

    /** Fails unless validation reports an error at [path] or below it (as the reference's expectError). */
    private fun expectError(text: String, path: String = "action") {
        val errors = assertIs<ActionValidation.Invalid>(ActionValidator.validate(json(text)), text).errors
        assertTrue(errors.any { it.path.startsWith(path) }, "expected an error at $path, got $errors")
    }

    @Test
    fun `rejects unknown action types`() {
        expectError("""{"type":"launchMissiles"}""")
        val errors = assertIs<ActionValidation.Invalid>(ActionValidator.validate(json("""{"type":"launchMissiles"}"""))).errors
        assertEquals("unknown action type \"launchMissiles\"", errors.single().message)
    }

    @Test
    fun `validates hotkeys against the whitelist and lower-cases them`() {
        assertEquals(Action.Hotkey(listOf("cmd", "shift", "4")), valid("""{"type":"hotkey","keys":["cmd","shift","4"]}"""))
        assertEquals(Action.Hotkey(listOf("ctrl", "f5")), valid("""{"type":"hotkey","keys":["ctrl","F5"]}"""))
        expectError("""{"type":"hotkey","keys":["cmd","semicolon"]}""")
        expectError("""{"type":"hotkey","keys":["cmd","\"; do shell script \"x"]}""")
        expectError("""{"type":"hotkey","keys":["cmd","shift"]}""")
        expectError("""{"type":"hotkey","keys":["a","b"]}""")
        expectError("""{"type":"hotkey","keys":["cmd","cmd","a"]}""")
        expectError("""{"type":"hotkey","keys":[]}""")
        expectError("""{"type":"hotkey","keys":["cmd",1]}""")
    }

    @Test
    fun `rejects platform-impossible hotkeys only inside that platform variant`() {
        expectError("""{"windows":{"type":"hotkey","keys":["win","d"]}}""", "action.windows")
        expectError("""{"windows":{"type":"hotkey","keys":["ctrl","f20"]}}""", "action.windows")
        expectError("""{"mac":{"type":"hotkey","keys":["f24"]}}""", "action.mac")
        // Shared action: allowed at config time, reported as unavailable at press time.
        valid("""{"type":"hotkey","keys":["cmd","d"]}""")
    }

    @Test
    fun `accepts only http(s) URLs`() {
        expectError("""{"type":"openUrl","url":"file:///etc/passwd"}""")
        expectError("""{"type":"openUrl","url":"javascript:alert(1)"}""")
        expectError("""{"type":"openUrl","url":"not a url"}""")
        expectError("""{"type":"openUrl","url":"https://example.com/\n"}""")
        expectError("""{"type":"openUrl","url":"https://"}""")
        assertEquals(Action.OpenUrl("https://example.com/"), valid("""{"type":"openUrl","url":"https://example.com"}"""))
    }

    @Test
    fun `validates openApp, media, text and shell`() {
        expectError("""{"type":"openApp","app":""}""")
        expectError("""{"type":"openApp","app":"Bad\nApp"}""")
        expectError("""{"type":"media","command":"explode"}""")
        expectError("""{"type":"media","command":"next","app":""}""")
        expectError("""{"type":"text","text":""}""")
        expectError("""{"type":"text","text":"${"x".repeat(2001)}"}""")
        expectError("""{"type":"shell","command":"   "}""")
        assertEquals(Action.Media(MediaCommand.Next, "Spotify"), valid("""{"type":"media","command":"next","app":"Spotify"}"""))
        assertEquals(Action.Shell("echo hi"), valid("""{"type":"shell","command":"echo hi"}"""))
    }

    @Test
    fun `limits multi nesting to depth 3 and defaults the delay`() {
        fun nest(depth: Int): String = if (depth == 0) """{"type":"text","text":"x"}""" else """{"type":"multi","actions":[${nest(depth - 1)}]}"""
        val three = assertIs<Action.Multi>(valid(nest(3)))
        assertEquals(ActionValidator.DEFAULT_MULTI_DELAY_MS, three.delayMs)
        expectError(nest(4))
        expectError("""{"type":"multi","actions":[]}""")
        expectError("""{"type":"multi","actions":[{"type":"text","text":"x"}],"delayMs":-1}""")
        expectError("""{"type":"multi","actions":[{"type":"text","text":"x"}],"delayMs":1.5}""")
        assertEquals(Action.Multi(listOf(Action.Text("x")), 50), valid("""{"type":"multi","actions":[{"type":"text","text":"x"}],"delayMs":50.0}"""))
    }

    @Test
    fun `validates platform variants`() {
        expectError("{}")
        expectError("""{"mac":{"mac":{"type":"text","text":"x"}}}""", "action.mac")
        expectError("""{"mac":{"type":"bogus"}}""", "action.mac")
        assertEquals(Action.PlatformVariant(mac = Action.OpenApp("Safari")), valid("""{"mac":{"type":"openApp","app":"Safari"}}"""))
    }

    @Test
    fun `delay steps live only inside a multi, within the pause budget`() {
        expectError("""{"type":"delay","ms":10}""")
        expectError("""{"type":"multi","actions":[{"type":"delay","ms":10}]}""")
        expectError("""{"type":"multi","actions":[{"type":"text","text":"a"},{"type":"delay","ms":10001}]}""", "action.actions[1]")
        // 20 steps at 10 s between them plus nothing else = 190 s > 60 s.
        val many = (1..20).joinToString(",") { """{"type":"text","text":"x"}""" }
        expectError("""{"type":"multi","delayMs":10000,"actions":[$many]}""")
        assertEquals(
            Action.Multi(listOf(Action.Text("a"), Action.Delay(250), Action.Text("b")), 100),
            valid("""{"type":"multi","actions":[{"type":"text","text":"a"},{"type":"delay","ms":250},{"type":"text","text":"b"}]}"""),
        )
    }

    @Test
    fun `validateAction normalises the v1_4 types`() {
        assertEquals(Action.Meeting(MeetingCommand.ToggleMute), valid("""{"type":"meeting","command":"toggleMute"}"""))
        assertEquals(Action.PasteClip(19), valid("""{"type":"pasteClip","index":19}"""))
        assertEquals(Action.Snippet("sig"), valid("""{"type":"snippet","snippet":"sig"}"""))
        expectError("""{"type":"pasteClip","index":20}""")
        expectError("""{"type":"meeting","command":"toggleMute","app":"skype"}""")
        expectError("""{"type":"snippet","snippet":"bad id"}""")
    }

    @Test
    fun `relay actions take other or a lower-cased computer id, never as a multi step`() {
        val id = "3F2A9C10-77B4-4E8E-9D1A-0123456789AB"
        assertEquals(Action.SendClipboard(id.lowercase(), "Studio"), valid("""{"type":"sendClipboard","to":"$id","toName":"Studio"}"""))
        assertEquals(Action.SendFiles("other"), valid("""{"type":"sendFiles","to":"other"}"""))
        expectError("""{"type":"sendFiles","to":"someone"}""")
        expectError("""{"type":"sendFiles","to":"other","toName":"a\tb"}""")
        expectError("""{"type":"multi","actions":[{"type":"sendFiles","to":"other"}]}""", "action.actions[0]")
    }

    @Test
    fun `every action round-trips through its profile json form`() {
        val actions = listOf(
            """{"type":"hotkey","keys":["cmd","c"]}""",
            """{"type":"openUrl","url":"https://example.com/"}""",
            """{"type":"media","command":"mute"}""",
            """{"type":"multi","actions":[{"type":"text","text":"a"},{"type":"delay","ms":5},{"mac":{"type":"openApp","app":"Safari"}}],"delayMs":0}""",
            """{"type":"meeting","command":"leave","app":"zoom"}""",
            """{"type":"sendClipboard","to":"other","toName":"Office"}""",
            """{"windows":{"type":"shell","command":"Get-Date"}}""",
        )
        for (text in actions) {
            val action = valid(text)
            assertEquals(json(text), action.toJson(), text)
            assertEquals(action, valid(action.toJson().toString()))
        }
    }

    @Test
    fun `normalises URLs like the WHATWG URL parser`() {
        // Expected values are Node's `new URL(input).href` (the reference's normaliser).
        val expected = listOf(
            "https://example.com" to "https://example.com/",
            "HTTPS://Example.COM:443/a b?q=\"x\"&y=it's#frag ment" to "https://example.com/a%20b?q=%22x%22&y=it%27s#frag%20ment",
            "http://example.com:8080" to "http://example.com:8080/",
            "https://example.com/?q=\"; rm -rf ~ #" to "https://example.com/?q=%22;%20rm%20-rf%20~%20#",
            "https://example.com/?q=\$(touch /tmp/pwned)" to "https://example.com/?q=\$(touch%20/tmp/pwned)",
            "https://example.com/?q=`touch /tmp/pwned`" to "https://example.com/?q=`touch%20/tmp/pwned`",
            "https://example.com/?q=it's \"quoted\" \\ end" to "https://example.com/?q=it%27s%20%22quoted%22%20\\%20end",
            "https://example.com/?q=+^%~(){}[]" to "https://example.com/?q=+^%~(){}[]",
            "https://bücher.de/straße?ä=1#ü" to "https://xn--bcher-kva.de/stra%C3%9Fe?%C3%A4=1#%C3%BC",
            "https://example.com/path{x}|y^z" to "https://example.com/path%7Bx%7D|y%5Ez",
            "http:/\\example.com\\a\\b" to "http://example.com/a/b",
            "https://user:p w@Example.com/" to "https://user:p%20w@example.com/",
            "https://www.example.com/a?b" to "https://www.example.com/a?b",
            "https://example.com/👍" to "https://example.com/%F0%9F%91%8D",
        )
        for ((input, href) in expected) assertEquals(href, HttpUrls.normalise(input), input)
        assertNull(HttpUrls.normalise("https://example.com:99999/"))
        assertNull(HttpUrls.normalise("ftp://example.com/"))
    }

    @Test
    fun `normalises IPv6 and percent-encoded hosts like WHATWG URL`() {
        // Expected values are Node's `new URL(input).href`; null where Node throws.
        val expected = listOf(
            "http://[::1]:8080/" to "http://[::1]:8080/",
            "http://[::1]/x" to "http://[::1]/x",
            "https://[2001:DB8:0:0:0:0:0:1]:443/a" to "https://[2001:db8::1]/a",
            "http://[::ffff:192.168.0.1]/" to "http://[::ffff:c0a8:1]/",
            "http://[1:0:0:2:0:0:0:3]/" to "http://[1:0:0:2::3]/",
            "http://[0:0:0:0:0:0:0:0]/" to "http://[::]/",
            "http://ex%61mple.com/" to "http://example.com/",
            "http://%45XAMPLE.com:80/p" to "http://example.com/p",
            "http://b%C3%BCcher.de/" to "http://xn--bcher-kva.de/",
            "http://[::1/" to null,
            "http://[::1]x/" to null,
            "http://[fe80::1%25eth0]/" to null,
            "http://ex%2Fample.com/" to null,
            "http://%zz.com/" to null,
            "http://[::1]:99999/" to null,
            "http://[1:2:3:4:5:6:7:8:9]/" to null,
        )
        for ((input, href) in expected) assertEquals(href, HttpUrls.normalise(input), input)
    }
}
