package dev.youdroid.mobideck.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V14DomainTest {

    @Test
    fun `key state overrides replace per key, id-only clears, replace drops the rest`() {
        val start = emptyMap<String, KeyStateOverride>()
            .applying(KeyStateUpdate(false, listOf(KeyStateOverride("a", label = "A", on = true), KeyStateOverride("b", value = 0.5f))))
        val partial = start.applying(KeyStateUpdate(false, listOf(KeyStateOverride("a", caption = "x"))))
        assertEquals(KeyStateOverride("a", caption = "x"), partial["a"])
        assertEquals(KeyStateOverride("b", value = 0.5f), partial["b"])
        assertFalse("a" in partial.applying(KeyStateUpdate(false, listOf(KeyStateOverride("a")))))
        assertEquals(setOf("c"), partial.applying(KeyStateUpdate(true, listOf(KeyStateOverride("c", badge = 2)))).keys)
    }

    @Test
    fun `gestures map from their wire names`() {
        assertEquals(KeyGesture.Hold, KeyGesture.fromWire("hold"))
        assertEquals(KeyGesture.Double, KeyGesture.fromWire("double"))
        assertNull(KeyGesture.fromWire("swipe"))
    }

    @Test
    fun `typeable text and key names follow the desktop rules`() {
        assertTrue(RemoteInputRules.isTypeable("hello\tworld\n"))
        assertFalse(RemoteInputRules.isTypeable(""))
        assertFalse(RemoteInputRules.isTypeable("x".repeat(257)))
        assertFalse(RemoteInputRules.isTypeable("bell\u0007"))
        assertFalse(RemoteInputRules.isTypeable("\u007f"))
        assertTrue("enter" in RemoteInputRules.TYPE_KEY_NAMES && "f24" in RemoteInputRules.TYPE_KEY_NAMES)
        assertFalse("cmd" in RemoteInputRules.TYPE_KEY_NAMES)
    }
}
