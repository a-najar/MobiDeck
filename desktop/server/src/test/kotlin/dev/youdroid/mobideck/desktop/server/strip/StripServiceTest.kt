package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.FakeClock
import dev.youdroid.mobideck.desktop.server.fakes.FakeFrontmostApp
import dev.youdroid.mobideck.desktop.server.fakes.RecordingLevelControl
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.protocol.ServerMessage
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The strip service on its own: holders, recomposition, icon cache, slider bindings (strip/service.ts). */
class StripServiceTest {
    private val frontmost = FakeFrontmostApp()
    private val levels = RecordingLevelControl()
    private val iconLoads = mutableListOf<String>()
    private val strips = mutableListOf<ServerMessage.Strip>()
    private val sliderValues = mutableListOf<Pair<String, Double>>()

    private val service = StripService(
        platform = Platform.Mac,
        levels = levels,
        frontmost = frontmost,
        loadAppIcon = { path -> iconLoads += path; if (path.endsWith("NoIcon.app")) null else AppIcon(path.hashCode().toString(16).padStart(64, '0'), path.toByteArray()) },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        clock = FakeClock(),
    ).also {
        it.subscribe(object : StripListener {
            override fun strip(message: ServerMessage.Strip) {
                strips += message
            }

            override fun sliderValue(id: String, value: Double) {
                sliderValues += id to value
            }
        })
    }

    private fun app(name: String) = FrontmostAppInfo(name, path = "/Applications/$name.app")

    @Test
    fun `holders start and stop both watchers, and the preview says whether it follows the app`() {
        assertFalse(service.preview.value.watching)
        service.hold(StripService.HOLD_PHONES, true)
        service.holdPreview(true)
        assertEquals(1, frontmost.starts)
        assertEquals(1, levels.starts)
        assertTrue(service.preview.value.watching)
        service.hold(StripService.HOLD_PHONES, false)
        assertTrue(frontmost.watching, "the window still holds it")
        service.holdPreview(false)
        assertFalse(frontmost.watching)
        assertFalse(levels.watching)
        assertFalse(service.preview.value.watching)
    }

    @Test
    fun `a disabled strip watches nothing, re-enabling resumes, close stops for good`() {
        service.hold(StripService.HOLD_PHONES, true)
        service.setProfile(StripConfig.DEFAULT.copy(enabled = false), emptyMap())
        assertFalse(frontmost.watching)
        assertEquals(RegionSource.Disabled, service.preview.value.source)
        service.setProfile(StripConfig.DEFAULT, emptyMap())
        assertTrue(frontmost.watching)
        service.close()
        assertFalse(frontmost.watching)
        service.hold(StripService.HOLD_WINDOW, true)
        assertFalse(frontmost.watching)
    }

    @Test
    fun `an app switch recomposes once without its icon, then once with it, and the icon is served`() = runBlocking {
        service.hold(StripService.HOLD_PHONES, true)
        frontmost.bringToFront(app("Safari"))
        service.idle()
        assertEquals(2, strips.size)
        assertEquals("Safari", strips[1].appOrNull()?.name)
        val hash = strips[1].appOrNull()?.image!!
        assertContentEquals("/Applications/Safari.app".toByteArray(), service.imageBytes(hash))
        assertEquals(RegionSource.BuiltInApp, service.preview.value.source)
        assertNull(service.imageBytes("f".repeat(64)))
    }

    @Test
    fun `icons are cached by path (a return to an app loads nothing), apps without one get no image`() = runBlocking {
        service.hold(StripService.HOLD_PHONES, true)
        frontmost.bringToFront(app("Safari"))
        frontmost.bringToFront(app("NoIcon"))
        frontmost.bringToFront(app("Safari"))
        service.idle()
        assertEquals(listOf("/Applications/Safari.app", "/Applications/NoIcon.app"), iconLoads)
        assertNull(strips.first { it.appOrNull()?.name == "NoIcon" }.appOrNull()?.image)
        assertTrue(strips.last().appOrNull()?.image != null)
        frontmost.bringToFront(FrontmostAppInfo("NoPath"))
        assertEquals(2, iconLoads.size)
    }

    @Test
    fun `the icon cache keeps the 32 most recently used apps`() = runBlocking {
        service.hold(StripService.HOLD_PHONES, true)
        for (i in 0..StripService.ICON_CACHE_SIZE) frontmost.bringToFront(app("App$i"))
        service.idle()
        val firstHash = "/Applications/App0.app".hashCode().toString(16).padStart(64, '0')
        assertNull(service.imageBytes(firstHash), "the least recently used icon was dropped")
        frontmost.bringToFront(app("App0"))
        service.idle()
        assertEquals(2, iconLoads.count { it == "/Applications/App0.app" })
    }

    @Test
    fun `the same app again, or a slider value change, does not re-send the strip`() = runBlocking {
        service.hold(StripService.HOLD_PHONES, true)
        frontmost.bringToFront(FrontmostAppInfo("Firefox"))
        frontmost.emit(FrontmostAppInfo("Firefox", pid = 9))
        assertEquals(1, strips.size)
        assertTrue(service.slide("strip:volume", 0.8))
        service.idle()
        assertEquals(1, strips.size)
        assertEquals(listOf("strip:volume" to 0.8), sliderValues)
        // ...but `current()` carries the new value for the next phone.
        val volume = service.current().controls.first { it.jsonObject["id"]!!.jsonPrimitive.content == "strip:volume" }
        assertEquals(0.8, volume.jsonObject["value"]!!.jsonPrimitive.content.toDouble())
    }

    @Test
    fun `resolve - actions, sliders and function keys of the current strip only`() {
        assertIs<StripTarget.Action>(service.resolve("strip:esc"))
        assertEquals(StripTarget.Slider(SliderId.Brightness), service.resolve("strip:brightness"))
        val f12 = assertIs<StripTarget.Action>(service.resolve("fn:f12"))
        assertEquals("F12", f12.label)
        assertNull(service.resolve("fn:f13"))
        assertNull(service.resolve("strip:back"))
        assertFalse(service.slide("strip:mute", 0.3))
        service.setProfile(StripConfig.DEFAULT.copy(functionKeys = false, escape = false), emptyMap())
        assertNull(service.resolve("fn:f1"))
        assertNull(service.resolve("strip:esc"))
        assertEquals(JsonNull, strips.last().escape)
    }

    @Test
    fun `a needsReading slider appears with its first reading`() = runBlocking {
        val levels = RecordingLevelControl(listOf(SliderSpec(SliderId.Brightness, 0.01, needsReading = true)))
        val strips = mutableListOf<ServerMessage.Strip>()
        val windows = StripService(Platform.Windows, levels, null, { null }, CoroutineScope(Dispatchers.Unconfined), FakeClock())
        windows.subscribe(object : StripListener {
            override fun strip(message: ServerMessage.Strip) {
                strips += message
            }

            override fun sliderValue(id: String, value: Double) = Unit
        })
        assertNull(windows.resolve("strip:brightness"))
        windows.hold(StripService.HOLD_PHONES, true)
        levels.emit(mapOf(SliderId.Brightness to 0.4))
        assertEquals(StripTarget.Slider(SliderId.Brightness), windows.resolve("strip:brightness"))
        assertEquals(1, strips.size)
        assertEquals(RegionSource.Fallback, windows.preview.value.source, "no frontmost source: the fallback region")
    }

    @Test
    fun `structure key ignores slider values only`() {
        val a = service.current()
        service.slide("strip:volume", 0.9)
        assertEquals(StripService.structureKey(a), StripService.structureKey(service.current()))
        assertTrue(StripService.structureKey(a) != StripService.structureKey(a.copy(functionKeys = false)))
    }
}
