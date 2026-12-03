package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.BuildResult
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.actions.ReferenceCommandBuilder
import dev.youdroid.mobideck.desktop.server.apps.InstalledApp
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.gestureBlocker
import dev.youdroid.mobideck.desktop.server.editor.mergeForPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Port of desktop-companion/src/multi-step.test.ts. */
class MultiStepsTest {
    private val catalog = ReferenceActionCatalog()
    private val calc = InstalledApp("Calculator", "/System/Applications/Calculator.app")

    private inner class Context(override val platform: Platform = Platform.Mac) : CatalogContext {
        override fun findApp(path: String): InstalledApp? = calc.takeIf { it.path == path }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private val copy = json("""{"type":"hotkey","keys":["cmd","c"]}""")
    private val paste = json("""{"type":"hotkey","keys":["cmd","v"]}""")

    private fun assemble(requests: List<StepRequest>, delayMs: Int = 100, current: List<JsonObject> = emptyList()): StepsBuild =
        MultiSteps.assembleSteps(requests, delayMs, current, { id, params -> catalog.build(id, params, Context()) }, Context())

    private fun built(requests: List<StepRequest>, delayMs: Int = 100, current: List<JsonObject> = emptyList()): JsonObject =
        when (val result = assemble(requests, delayMs, current)) {
            is StepsBuild.Built -> result.action
            is StepsBuild.Refused -> fail(result.message)
        }

    private fun refused(requests: List<StepRequest>, pattern: String, delayMs: Int = 100, current: List<JsonObject> = emptyList()) {
        val message = assertIs<StepsBuild.Refused>(assemble(requests, delayMs, current)).message
        assertTrue(Regex(pattern).containsMatchIn(message), "\"$message\" !~ /$pattern/")
    }

    private fun entry(id: String, params: ActionParams = ActionParams()) = StepRequest.Entry(id, params)

    // ---- assembling steps ----

    @Test
    fun `builds a multi from catalogue entries, kept steps, apps and pauses, in the given order`() {
        val action = built(
            listOf(StepRequest.Keep(1), StepRequest.Delay(250), entry("open-website", ActionParams(url = "example.com")), StepRequest.App(calc.path), StepRequest.Keep(0)),
            delayMs = 50,
            current = listOf(copy, paste),
        )
        assertEquals(
            json(
                """{"type":"multi","delayMs":50,"actions":[
                    {"type":"hotkey","keys":["cmd","v"]},{"type":"delay","ms":250},{"type":"openUrl","url":"https://example.com/"},
                    {"mac":{"type":"openApp","app":"${calc.path}"}},{"type":"hotkey","keys":["cmd","c"]}]}""",
            ),
            action,
        )
    }

    @Test
    fun `the built multi runs like a hand-written one - pauses add to the step delay`() {
        val action = built(listOf(entry("play-pause"), StepRequest.Delay(300), entry("next-track")), 100)
        val commands = assertIs<BuildResult.Ok>(ReferenceCommandBuilder().build(action, Platform.Mac)).commands
        assertEquals(listOf(0L, 400L), commands.map { it.delayBeforeMs })
    }

    @Test
    fun `one step without pauses stays a plain action (no multi wrapper)`() {
        assertEquals(json("""{"type":"text","text":"hi"}"""), built(listOf(entry("type-text", ActionParams(text = "hi")))))
        assertEquals(copy, built(listOf(StepRequest.Keep(0)), current = listOf(copy)))
    }

    @Test
    fun `refuses empty lists, pause-only lists, too many steps and out-of-range pauses`() {
        refused(emptyList(), "at least one step")
        refused(listOf(StepRequest.Delay(100)), "not only pauses")
        refused(List(21) { entry("mute") }, "at most 20 steps")
        refused(listOf(entry("mute"), StepRequest.Delay(10_001)), "Step 2: a pause must be 0–10000 ms")
        refused(listOf(entry("mute")), "pause between steps", delayMs = -1)
        refused(listOf(entry("mute")), "pause between steps", delayMs = 10_001)
        // 7 pauses of 10 s: over the 60 s total.
        refused(listOf(entry("mute")) + List(7) { StepRequest.Delay(10_000) }, "at most 60 s", delayMs = 0)
    }

    @Test
    fun `names the failing step, and never builds what the catalogue refuses`() {
        refused(listOf(entry("mute"), entry("type-text")), "^Step 2: Enter the text")
        refused(listOf(entry("nope")), "^Step 1: That action is not in the list")
        refused(listOf(StepRequest.App("/Applications/Evil.app")), "not in the list of installed apps")
        refused(listOf(StepRequest.Keep(3)), "Step 1 no longer exists", current = listOf(copy))
        refused(listOf(entry("live-cpu")), "can’t be a step")
        refused(listOf(entry("send-files"), entry("mute")), "can't be a step of a multi")
    }

    @Test
    fun `a kept multi may be nested, but not deeper than the validator allows`() {
        val inner = json("""{"type":"multi","delayMs":0,"actions":[{"type":"hotkey","keys":["cmd","c"]}]}""")
        val twoDeep = JsonObject(mapOf("type" to Json.parseToJsonElement("\"multi\""), "delayMs" to Json.parseToJsonElement("0"), "actions" to kotlinx.serialization.json.JsonArray(listOf(inner))))
        val threeDeep = JsonObject(twoDeep + ("actions" to kotlinx.serialization.json.JsonArray(listOf(twoDeep))))
        assertEquals("multi", (built(listOf(StepRequest.Keep(0), StepRequest.Keep(1)), 0, listOf(inner, paste))["type"] as kotlinx.serialization.json.JsonPrimitive).content)
        refused(listOf(StepRequest.Keep(0), StepRequest.Keep(1)), "nested at most 3 deep", 0, listOf(threeDeep, paste))
    }

    @Test
    fun `apps are refused on unsupported platforms`() {
        val unsupported = object : CatalogContext {
            override val platform = Platform.Unsupported

            override fun findApp(path: String) = calc
        }
        val message = assertIs<StepDescription.Refused>(MultiSteps.describeStep(StepRequest.App(calc.path), { _, _ -> fail() }, unsupported)).message
        assertTrue(message.contains("macOS and Windows"))
    }

    // ---- reading a key ----

    @Test
    fun `a multi lists its steps, a plain action is one step, nothing is no steps`() {
        val pause = json("""{"type":"delay","ms":5}""")
        val multi = json("""{"type":"multi","delayMs":40,"actions":[$copy,$pause,$paste]}""")
        assertEquals(MultiSteps.KeySteps(listOf(copy, pause, paste), 40), MultiSteps.stepsOf(multi, Platform.Mac))
        assertEquals(MultiSteps.KeySteps(listOf(copy), 100), MultiSteps.stepsOf(copy, Platform.Mac))
        assertEquals(MultiSteps.KeySteps(emptyList(), 100), MultiSteps.stepsOf(null, Platform.Mac))
    }

    @Test
    fun `a platform variant shows this computer's side only`() {
        val variant = json("""{"mac":{"type":"multi","delayMs":0,"actions":[$copy,$paste]},"windows":{"type":"text","text":"x"}}""")
        assertEquals(2, MultiSteps.stepsOf(variant, Platform.Mac).steps.size)
        assertEquals(listOf(json("""{"type":"text","text":"x"}""")), MultiSteps.stepsOf(variant, Platform.Windows).steps)
        assertEquals(emptyList(), MultiSteps.stepsOf(json("""{"windows":$copy}"""), Platform.Mac).steps)
    }

    @Test
    fun `mergeForPlatform keeps the other platform's side`() {
        val text = json("""{"type":"text","text":"x"}""")
        val variant = json("""{"mac":$copy,"windows":$text}""")
        assertEquals(json("""{"mac":$paste,"windows":$text}"""), mergeForPlatform(variant, paste, Platform.Mac))
        assertEquals(json("""{"mac":$paste}"""), mergeForPlatform(variant, json("""{"mac":$paste}"""), Platform.Mac), "a new variant replaces the old one")
        assertEquals(paste, mergeForPlatform(copy, paste, Platform.Mac))
        assertEquals(paste, mergeForPlatform(null, paste, Platform.Windows))
    }

    private fun sampleConfig(): ProfileConfig {
        val result = validateProfileConfig(
            json(
                """{"name":"D","columns":2,"rows":1,"pages":[
                  {"id":"main","name":"Main","keys":[
                    {"id":"k","slot":0,"label":"K","action":{"type":"multi","delayMs":20,"actions":[$copy,{"type":"delay","ms":300},$paste]},"holdAction":{"type":"openUrl","url":"https://example.com"}},
                    {"id":"f","slot":1,"label":"F","folder":"more"}]},
                  {"id":"more","name":"More","hidden":true,"keys":[{"id":"b","slot":0,"label":"Back","back":true}]}]}""",
            ),
            ReferenceActionValidator,
        )
        return assertIs<ConfigResult.Ok>(result, result.toString()).config
    }

    @Test
    fun `loadKeySteps describes the steps of tap, hold and double-tap, and refuses navigation keys`() {
        val config = sampleConfig()
        val tap = assertIs<KeyStepsResult.Loaded>(catalog.keySteps(config, "k", KeyGesture.Tap, Platform.Mac)).view
        assertEquals(20, tap.delayMs)
        assertEquals(
            listOf(
                StepView.Action(ActionSummary("Shortcut", "⌘C", "copy")),
                StepView.Delay(300),
                StepView.Action(ActionSummary("Shortcut", "⌘V", "paste")),
            ),
            tap.steps,
        )
        assertEquals(1, assertIs<KeyStepsResult.Loaded>(catalog.keySteps(config, "k", KeyGesture.Hold, Platform.Mac)).view.steps.size)
        assertEquals(0, assertIs<KeyStepsResult.Loaded>(catalog.keySteps(config, "k", KeyGesture.Double, Platform.Mac)).view.steps.size)
        assertIs<KeyStepsResult.Refused>(catalog.keySteps(config, "f", KeyGesture.Hold, Platform.Mac))
        assertIs<KeyStepsResult.Refused>(catalog.keySteps(config, "missing", KeyGesture.Tap, Platform.Mac))
    }

    @Test
    fun `assembleSteps through the catalogue keeps the key's current steps`() {
        val config = sampleConfig()
        val built = assertIs<StepsBuild.Built>(
            catalog.assembleSteps(config, "k", KeyGesture.Tap, listOf(StepRequest.Keep(2), StepRequest.Keep(0)), 10, Context()),
        ).action
        assertEquals(json("""{"type":"multi","delayMs":10,"actions":[$paste,$copy]}"""), built)
        assertIs<StepsBuild.Refused>(catalog.assembleSteps(config, "gone", KeyGesture.Tap, listOf(StepRequest.Keep(0)), 10, Context()))
        val fresh = catalog.assembleSteps(config, null, KeyGesture.Tap, listOf(entry("mute")), 10, Context())
        assertEquals(json("""{"type":"media","command":"mute"}"""), assertIs<StepsBuild.Built>(fresh).action)
    }

    @Test
    fun `a toggle key's tap is locked, its gestures are not`() {
        val key = ConfigKey("t", 0, "T", toggle = json("""{"builtin":"mute"}"""))
        assertTrue(gestureBlocker(key, KeyGesture.Tap)!!.contains("switches it on and off"))
        assertNull(gestureBlocker(key, KeyGesture.Hold))
    }

    // ---- describing actions ----

    @Test
    fun `gives a short title, detail and icon, never the raw action`() {
        fun describe(text: String, platform: Platform = Platform.Mac) = catalog.describe(json(text), platform)
        assertEquals(ActionSummary("Shortcut", "⌘C", "copy"), catalog.describe(copy, Platform.Mac))
        assertEquals(ActionSummary("Shortcut", "Ctrl+C", "copy"), describe("""{"type":"hotkey","keys":["ctrl","c"]}""", Platform.Windows))
        assertEquals(ActionSummary("Open website", "example.com", "globe"), describe("""{"type":"openUrl","url":"https://www.example.com/a?b"}"""))
        assertEquals(ActionSummary("Open", "Safari", "window"), describe("""{"type":"openApp","app":"/Applications/Safari.app"}"""))
        assertEquals(ActionSummary("Play/Pause", null, "play-pause"), describe("""{"type":"media","command":"playPause"}"""))
        assertEquals("line one", describe("""{"type":"text","text":"line one\nline two"}""").detail)
        assertEquals(48, describe("""{"type":"shell","command":"${"x".repeat(100)}"}""").detail?.length)
        assertEquals("2 steps", describe("""{"type":"multi","delayMs":0,"actions":[$copy,{"type":"delay","ms":1},$paste]}""").detail)
        assertEquals(ActionSummary("Not available on this computer", "Windows only"), describe("""{"windows":$copy}"""))
        assertEquals("#1", describe("""{"type":"pasteClip","index":0}""").detail)
        assertEquals(ActionSummary("Send clipboard", "Other computer", "clipboard"), describe("""{"type":"sendClipboard","to":"other"}"""))
        assertEquals(ActionSummary("Meeting: mute", "zoom", "mic-off"), describe("""{"type":"meeting","command":"toggleMute","app":"zoom"}"""))
    }

    @Test
    fun `describeStep builds and describes a new step, with the catalogue's error otherwise`() {
        assertEquals(StepDescription.Described(StepView.Action(ActionSummary("Mute", null, "mute"))), catalog.describeStep(entry("mute"), Context()))
        assertEquals(StepDescription.Described(StepView.Delay(200)), catalog.describeStep(StepRequest.Delay(200), Context()))
        assertIs<StepDescription.Described>(catalog.describeStep(StepRequest.App(calc.path), Context(Platform.Windows)))
        assertIs<StepDescription.Refused>(catalog.describeStep(entry("open-website"), Context()))
        assertIs<StepDescription.Refused>(catalog.describeStep(StepRequest.Keep(0), Context()))
    }
}
