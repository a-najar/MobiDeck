package dev.youdroid.mobideck.desktop.app.strip

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.editor.ProfileEdit
import dev.youdroid.mobideck.desktop.server.fakes.FakeDeckEditorApi
import dev.youdroid.mobideck.desktop.server.fakes.FakeStripApi
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.desktop.server.strip.ComposeInput
import dev.youdroid.mobideck.desktop.server.strip.ControlId
import dev.youdroid.mobideck.desktop.server.strip.RegionSource
import dev.youdroid.mobideck.desktop.server.strip.SliderId
import dev.youdroid.mobideck.desktop.server.strip.SliderState
import dev.youdroid.mobideck.desktop.server.strip.StripConfig
import dev.youdroid.mobideck.desktop.server.strip.StripPreview
import dev.youdroid.mobideck.desktop.server.strip.composeStrip
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@OptIn(ExperimentalCoroutinesApi::class)
class StripViewModelTest {
    private fun preview(app: FrontmostAppInfo? = FrontmostAppInfo("Safari"), config: StripConfig = StripConfig.DEFAULT, watching: Boolean = true): StripPreview {
        val composed = composeStrip(ComposeInput(config, Platform.Mac, app, sliders = mapOf(SliderId.Volume to SliderState(0.4, 0.01))))
        return StripPreview(composed.message, composed.source, watching)
    }

    private fun TestScope.setup(editor: FakeDeckEditorApi = FakeDeckEditorApi()): Triple<StripViewModel, FakeStripApi, FakeDeckEditorApi> {
        val strip = FakeStripApi(preview())
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val vm = StripViewModel(strip, editor, CoroutineScope(backgroundScope.coroutineContext + dispatcher), io = dispatcher)
        return Triple(vm, strip, editor)
    }

    @Test
    fun `shows the live preview - app, where its buttons come from, chips and whether it follows`() = runTest {
        val (vm, strip) = setup()
        val state = vm.state.value
        assertEquals("Safari — built-in buttons for this app", state.appText)
        assertTrue(state.statusText.startsWith("Follows the app in front on this computer"))
        val bar = state.bar
        assertEquals("esc", bar.escape?.label)
        assertTrue(bar.functionKeys)
        assertEquals("back", bar.items.first().icon)
        assertEquals(listOf(StripChip.Kind.Slider, StripChip.Kind.Button, StripChip.Kind.Button), bar.controls.map { it.kind })
        assertEquals(0.4, bar.controls.first().value)

        strip.preview.value = preview(app = null, watching = false)
        assertEquals("No app detected yet — media buttons (no special buttons for this app)", vm.state.value.appText)
        assertTrue(vm.state.value.statusText.startsWith("Follows the app in front while a phone is connected"))
        strip.preview.value = preview(config = StripConfig.DEFAULT.copy(enabled = false))
        assertTrue(vm.state.value.disabled)
        assertTrue(vm.state.value.appText.endsWith("the strip is off"))
    }

    @Test
    fun `scrubbers show their first glyphs, buttons their colour`() {
        val message = composeStrip(ComposeInput(StripConfig.DEFAULT, Platform.Mac, FrontmostAppInfo("Messages", "com.apple.MobileSMS"))).message
        val scrubber = stripBar(message).items.first()
        assertEquals(StripChip.Kind.Scrubber, scrubber.kind)
        assertEquals(5, scrubber.glyphs!!.codePointCount(0, scrubber.glyphs!!.length))
        val colored = stripBar(message.copy(items = listOf(Json.parseToJsonElement("""{"kind":"button","id":"strip:x","label":"X","background":"#112233"}""")))).items.single()
        assertEquals("#112233", colored.background)
        assertNull(stripBar(message.copy(items = listOf(Json.parseToJsonElement("""{"kind":"weird"}""")))).items.firstOrNull())
    }

    @Test
    fun `settings come from the deck - shown controls in order, then the others`() = runTest {
        val (vm) = setup()
        val state = vm.state.value
        assertEquals(StripSettings(enabled = true, escape = true, functionKeys = true, controls = StripConfig.DEFAULT.controls), state.settings)
        assertEquals(
            listOf(
                ControlId.Brightness to true, ControlId.Volume to true, ControlId.Mute to true, ControlId.PlayPause to true,
                ControlId.Previous to false, ControlId.Next to false,
            ),
            state.controlRows.map { it.id to it.shown },
        )
        val first = state.controlRows.first()
        assertFalse(first.canMoveLeft)
        assertTrue(first.canMoveRight)
        assertFalse(state.controlRows[3].canMoveRight, "the last shown control")
        assertFalse(state.controlRows[4].canMoveLeft || state.controlRows[4].canMoveRight, "a hidden control doesn't move")
    }

    @Test
    fun `switches, ticks and arrows save SetStrip edits through the deck editor`() = runTest {
        val (vm, _, editor) = setup()
        vm.setFunctionKeys(false)
        vm.toggleControl(ControlId.Next)
        vm.toggleControl(ControlId.Mute)
        vm.moveControl(ControlId.Next, -1)
        vm.moveControl(ControlId.Brightness, -1) // already first: nothing
        vm.setEscape(false)
        vm.setEnabled(false)
        assertEquals(
            listOf<ProfileEdit>(
                ProfileEdit.SetStrip(functionKeys = false),
                ProfileEdit.SetStrip(controls = listOf("brightness", "volume", "mute", "playPause", "next")),
                ProfileEdit.SetStrip(controls = listOf("brightness", "volume", "playPause", "next")),
                ProfileEdit.SetStrip(controls = listOf("brightness", "volume", "next", "playPause")),
                ProfileEdit.SetStrip(escape = false),
                ProfileEdit.SetStrip(enabled = false),
            ),
            editor.edits,
        )
        val settings = vm.state.value.settings!!
        assertFalse(settings.enabled)
        assertEquals(listOf(ControlId.Brightness, ControlId.Volume, ControlId.Next, ControlId.PlayPause), settings.controls)
        assertTrue(vm.state.value.controlRows.none { it.canMoveLeft || it.canMoveRight }, "arrows are off while the strip is off")
    }

    @Test
    fun `a refused or conflicting save is shown and can be dismissed`() = runTest {
        val (vm, _, editor) = setup()
        editor.conflictNext = true
        vm.setEscape(false)
        assertTrue(vm.state.value.error!!.contains("changed on disk"))
        vm.dismissError()
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `an unavailable deck hides the settings and says why`() = runTest {
        val (vm) = setup(FakeDeckEditorApi(profile = null))
        assertNull(vm.state.value.settings)
        assertEquals("profile.json does not exist yet.", vm.state.value.unavailable)
        vm.setEscape(false) // nothing to edit
        assertTrue(vm.state.value.controlRows.isEmpty())
    }

    @Test
    fun `the preview is held while the screen is visible, in order`() = runTest {
        val (vm, strip) = setup()
        assertEquals(emptyList(), strip.holds, "nothing held before the screen shows")
        vm.setVisible(true)
        vm.setVisible(false)
        vm.setVisible(true)
        assertEquals(listOf(true, false, true), strip.holds)
    }

    @Test
    fun `the deck's existing strip block is read, unknown keys stay`() = runTest {
        val profile = Json.parseToJsonElement(FakeDeckEditorApi.SAMPLE_PROFILE) as JsonObject
        val withStrip = JsonObject(profile + ("touchStrip" to Json.parseToJsonElement("""{"controls":["next"],"x":1}""")))
        val (vm, _, editor) = setup(FakeDeckEditorApi(withStrip))
        assertEquals(listOf(ControlId.Next), vm.state.value.settings!!.controls)
        vm.toggleControl(ControlId.Volume)
        val saved = (editor.deck.value as dev.youdroid.mobideck.desktop.server.editor.DeckDocument.Ready).profile["touchStrip"]
        assertEquals(Json.parseToJsonElement("""{"controls":["next","volume"],"x":1}"""), saved)
        assertEquals(RegionSource.BuiltInApp, vm.state.value.preview.source)
    }
}
