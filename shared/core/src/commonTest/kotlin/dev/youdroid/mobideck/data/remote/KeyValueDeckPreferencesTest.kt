package dev.youdroid.mobideck.data.remote

import dev.youdroid.mobideck.data.storage.InMemoryKeyValueStore
import dev.youdroid.mobideck.domain.remote.HapticStrength
import dev.youdroid.mobideck.domain.remote.StripPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyValueDeckPreferencesTest {

    private val store = InMemoryKeyValueStore()

    @Test
    fun `a fresh install gets the defaults`() {
        val prefs = KeyValueDeckPreferences(store)
        assertEquals(StripPosition.Bottom, prefs.stripPosition.value)
        assertEquals(HapticStrength.Medium, prefs.hapticStrength.value)
        assertTrue(prefs.releaseClick.value)
        assertTrue(prefs.followFrontmostApp.value)
    }

    @Test
    fun `changes are published at once and survive a restart under the existing keys`() {
        val prefs = KeyValueDeckPreferences(store)
        val position = StripPosition.entries.last { it != StripPosition.Bottom }
        val strength = HapticStrength.entries.last { it != HapticStrength.Medium }
        prefs.setStripPosition(position)
        prefs.setHapticStrength(strength)
        prefs.setReleaseClick(false)
        prefs.setFollowFrontmostApp(false)

        assertEquals(position, prefs.stripPosition.value)
        assertEquals(
            mapOf<String, Any>(
                "strip_position" to position.name,
                "haptic_strength" to strength.name,
                "haptic_release_click" to false,
                "follow_frontmost_app" to false,
            ),
            store.values.toMap(),
        )

        val restarted = KeyValueDeckPreferences(store)
        assertEquals(position, restarted.stripPosition.value)
        assertEquals(strength, restarted.hapticStrength.value)
        assertFalse(restarted.releaseClick.value)
        assertFalse(restarted.followFrontmostApp.value)
    }

    @Test
    fun `unknown stored values fall back to the defaults`() {
        store.values += mapOf("strip_position" to "Diagonal", "haptic_strength" to "Ludicrous", "haptic_release_click" to "yes")
        val prefs = KeyValueDeckPreferences(store)
        assertEquals(StripPosition.Bottom, prefs.stripPosition.value)
        assertEquals(HapticStrength.Medium, prefs.hapticStrength.value)
        assertTrue(prefs.releaseClick.value)
    }
}
