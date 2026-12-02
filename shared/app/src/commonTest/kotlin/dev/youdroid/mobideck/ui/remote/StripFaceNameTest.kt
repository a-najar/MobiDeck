package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.domain.remote.StripItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** F22 follow-up: an icon-only strip key is named by its label, then its icon, then a generic name — never its wire id. */
class StripFaceNameTest {

    @Test
    fun `the label names an icon face`() {
        assertEquals("Play", button(label = "Play").iconFaceName(emptyMap(), UNNAMED))
    }

    @Test
    fun `a blank label falls back to the icon name and not the id`() {
        assertEquals("Play pause", button(label = "").iconFaceName(emptyMap(), UNNAMED))
    }

    @Test
    fun `an image face with no label and no icon gets the generic name`() {
        val item = StripItem.Button("k_3f9a", "", null, "hash", null, null)
        assertEquals(UNNAMED, item.iconFaceName(mapOf("hash" to byteArrayOf(1)), UNNAMED))
    }

    @Test
    fun `a text face names itself`() {
        assertNull(StripItem.Button("k_3f9a", "Mute", null, null, null, null).iconFaceName(emptyMap(), UNNAMED))
    }

    @Test
    fun `icon names read as words`() {
        assertEquals("Play pause", readableIconName("play-pause"))
        assertEquals("Speaker wave 2", readableIconName("speaker.wave.2"))
        assertNull(readableIconName(null))
        assertNull(readableIconName("--"))
    }

    private fun button(label: String) = StripItem.Button("k_3f9a", label, null, null, "play-pause", null)

    private companion object {
        const val UNNAMED = "Touch Bar key"
    }
}
