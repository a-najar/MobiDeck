package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyFaceTest {

    private val key = RemoteKey(
        id = "k",
        slot = 0,
        label = "CPU",
        glyph = "C",
        backgroundRgb = null,
        foregroundRgb = null,
        imageHash = "a".repeat(64),
        iconName = "cpu",
    )

    @Test
    fun `no override shows the layout`() {
        val face = key.face(null)
        assertEquals(KeyFace("CPU", null, "cpu", "a".repeat(64), "C", null, null, false), face)
    }

    @Test
    fun `override image wins over everything, then override icon, then the layout`() {
        val image = "b".repeat(64)
        val withImage = key.face(KeyStateOverride(id = "k", imageHash = image, iconName = "music"))
        assertEquals(image, withImage.imageHash)
        assertNull(withImage.iconName)

        val withIcon = key.face(KeyStateOverride(id = "k", iconName = "battery-charging"))
        assertNull("an override icon replaces the layout picture", withIcon.imageHash)
        assertEquals("battery-charging", withIcon.iconName)

        val captionOnly = key.face(KeyStateOverride(id = "k", caption = "37%"))
        assertEquals("a".repeat(64), captionOnly.imageHash)
        assertEquals("cpu", captionOnly.iconName)
    }

    @Test
    fun `label, caption, gauge and badge come from the override`() {
        val face = key.face(KeyStateOverride(id = "k", label = "14:05", caption = "Tue 1 Dec", value = 0.42f, badge = 7))
        assertEquals("14:05", face.label)
        assertEquals("Tue 1 Dec", face.caption)
        assertEquals(0.42f, face.gauge!!, 0f)
        assertEquals("7", face.badge)
        assertNull("blank captions are dropped", key.face(KeyStateOverride(id = "k", caption = " ")).caption)
    }

    @Test
    fun `gauge is clamped and NaN is ignored`() {
        assertEquals(1f, key.face(KeyStateOverride(id = "k", value = 3f)).gauge!!, 0f)
        assertEquals(0f, key.face(KeyStateOverride(id = "k", value = -1f)).gauge!!, 0f)
        assertNull(key.face(KeyStateOverride(id = "k", value = Float.NaN)).gauge)
    }

    @Test
    fun `badge text caps at 99+ and hides zero`() {
        assertNull(badgeText(null))
        assertNull(badgeText(0))
        assertNull(badgeText(-3))
        assertEquals("1", badgeText(1))
        assertEquals("99", badgeText(99))
        assertEquals("99+", badgeText(100))
        assertEquals("99+", badgeText(99_999))
    }

    @Test
    fun `only toggle keys light up, and only when the desktop says on`() {
        val toggle = key.copy(isToggle = true)
        assertFalse("off until told otherwise", toggle.face(null).lit)
        assertFalse(toggle.face(KeyStateOverride(id = "k", on = false)).lit)
        assertTrue(toggle.face(KeyStateOverride(id = "k", on = true)).lit)
        assertFalse("a non-toggle key is never lit", key.face(KeyStateOverride(id = "k", on = true)).lit)
    }

    @Test
    fun `applying updates then resolving the face follows the replacement rule`() {
        val toggle = key.copy(isToggle = true)
        var states = emptyMap<String, KeyStateOverride>()
        states = states.applying(KeyStateUpdate(replace = false, overrides = listOf(KeyStateOverride(id = "k", on = true, label = "Muted"))))
        assertTrue(toggle.face(states["k"]).lit)
        assertEquals("Muted", toggle.face(states["k"]).label)
        states = states.applying(KeyStateUpdate(replace = false, overrides = listOf(KeyStateOverride(id = "k"))))
        assertEquals("an id-only entry clears the override", toggle.face(null), toggle.face(states["k"]))
    }
}
