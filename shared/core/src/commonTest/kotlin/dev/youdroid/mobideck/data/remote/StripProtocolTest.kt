package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.protocol.ClientMessage
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.RemoteProtocol
import dev.youdroid.mobideck.domain.remote.StripItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StripProtocolTest {

    private fun decodeStrip(json: String) = (RemoteProtocol.decode(json) as ServerMessage.Strip).toDomain()

    @Test
    fun `decodes every item kind with the v1_3 icon`() {
        val hash = "c".repeat(64)
        val strip = decodeStrip(
            """{"type":"strip","app":{"name":"Safari","image":"$hash"},
               "escape":{"kind":"button","id":"strip:esc","label":"esc","icon":"escape"},
               "items":[{"kind":"button","id":"strip:back","label":"Back","icon":"back"},
                        {"kind":"scrubber","id":"strip:emoji","icon":"emoji","items":[{"id":"strip:emoji/1","glyph":"😀"}]}],
               "controls":[{"kind":"slider","id":"strip:volume","label":"Volume","icon":"volume","value":0.5,"step":0.0625}],
               "functionKeys":true}""",
        )
        assertEquals("Safari", strip.app?.name)
        assertEquals(hash, strip.app?.imageHash)
        assertEquals("escape", strip.escape?.iconName)
        assertEquals(listOf("strip:back", "strip:emoji"), strip.items.map { it.id })
        val scrubber = strip.items[1] as StripItem.Scrubber
        assertEquals("😀", scrubber.entries.single().glyph)
        val volume = strip.controls.single() as StripItem.Slider
        assertEquals(0.5f, volume.value)
        assertEquals(0.0625f, volume.step)
        assertTrue(strip.functionKeys)
        assertEquals(setOf(hash), strip.imageHashes)
    }

    @Test
    fun `unknown kinds - foreign ids and bad values are dropped or clamped - never fatal`() {
        val strip = decodeStrip(
            """{"type":"strip","items":[
                 {"kind":"hologram","id":"strip:x"},
                 {"kind":"button","id":"mute","label":"key id outside the strip namespace"},
                 {"kind":"slider","id":"strip:b","value":7,"step":-1},
                 {"kind":"button","id":"strip:ok","label":"${"L".repeat(40)}","icon":"NOT VALID"}
               ]}""",
        )
        assertEquals(listOf("strip:b", "strip:ok"), strip.items.map { it.id })
        val slider = strip.items[0] as StripItem.Slider
        assertEquals(1f, slider.value)
        assertEquals(1f / 16, slider.step)
        val button = strip.items[1] as StripItem.Button
        assertEquals(24, button.label.length)
        assertNull(button.iconName)
        assertNull(strip.escape)
    }

    @Test
    fun `slide encodes per the spec`() {
        assertEquals("""{"type":"slide","id":"strip:volume","value":0.25}""", RemoteProtocol.encode(ClientMessage.Slide("strip:volume", 0.25f)))
    }

    @Test
    fun `slider values from the server are clamped`() {
        assertEquals(0f, ServerMessage.SliderValue("strip:v", -3f).clampedValue())
    }
}
