package dev.youdroid.mobideck.desktop.server.clipboard

import dev.youdroid.mobideck.desktop.server.fakes.FakeClipboard
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.storage.ClipboardHistorySettings
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The history's switch in settings.json (TS schema, unknown keys kept, never over a broken file) and
 * its items in memory (history.ts `setSettings` rules). Never the real ~/.mobideck.
 */
class SettingsClipboardHistoryStoreTest {
    private val clip = FakeClipboard()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun storeOver(settings: InMemorySettingsStore) = SettingsClipboardHistoryStore(settings, clip, Dispatchers.Unconfined)

    @Test
    fun `a missing settings json means off with 8 items and no problem`() = runTest {
        val store = storeOver(InMemorySettingsStore())
        store.load()
        assertEquals(ClipboardHistoryState(ClipboardHistorySettings(enabled = false, maxItems = 8)), store.state.value)
        assertFalse(store.enabled)
    }

    @Test
    fun `load reads clipboardHistory and an invalid file keeps it off with a problem`() = runTest {
        val good = storeOver(InMemorySettingsStore(JsonDocument.Present(json("""{"clipboardHistory":{"enabled":true,"maxItems":5}}"""))))
        good.load()
        assertEquals(ClipboardHistorySettings(enabled = true, maxItems = 5), good.state.value.settings)
        assertNull(good.state.value.problem)

        val broken = storeOver(InMemorySettingsStore(JsonDocument.Present(json("""{"clipboardHistory":{"enabled":"yes"}}"""))))
        broken.load()
        assertFalse(broken.state.value.settings.enabled)
        assertTrue(assertNotNull(broken.state.value.problem).contains("clipboardHistory.enabled"))
    }

    @Test
    fun `saving writes the TS schema and keeps every unknown key, top level and nested`() = runTest {
        val settings = InMemorySettingsStore(
            JsonDocument.Present(
                json("""{"clipboardHistory":{"enabled":false,"maxItems":8,"future":1},"remoteInput":{"enabled":true,"pointerSpeed":2},"relay":{"receiveFiles":false,"receiveClipboard":true},"activeProfile":"code","newer":{"x":[1]}}"""),
            ),
        )
        val store = storeOver(settings)
        store.load()
        assertEquals(SettingsResult.Saved, store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 3)))
        val written = (settings.read() as JsonDocument.Present).json
        assertEquals(
            json("""{"clipboardHistory":{"enabled":true,"maxItems":3,"future":1},"remoteInput":{"enabled":true,"pointerSpeed":2},"relay":{"receiveFiles":false,"receiveClipboard":true},"activeProfile":"code","newer":{"x":[1]}}"""),
            written,
        )
        assertEquals(ClipboardHistorySettings(enabled = true, maxItems = 3), store.state.value.settings)
    }

    @Test
    fun `a settings json broken by hand is never overwritten`() = runTest {
        val original = json("""{"clipboardHistory":{"maxItems":99},"mine":true}""")
        val settings = InMemorySettingsStore(JsonDocument.Present(original))
        val store = storeOver(settings)
        val result = assertIs<SettingsResult.Failed>(store.saveSettings(ClipboardHistorySettings(enabled = true)))
        assertTrue(result.message.contains("clipboardHistory.maxItems"))
        assertEquals(original, (settings.read() as JsonDocument.Present).json)
        assertFalse(store.state.value.settings.enabled)
    }

    @Test
    fun `maxItems outside 1 to 20 is refused and a write failure is reported`() = runTest {
        val settings = InMemorySettingsStore()
        val store = storeOver(settings)
        assertIs<SettingsResult.Failed>(store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 0)))
        assertIs<SettingsResult.Failed>(store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 21)))
        assertEquals(JsonDocument.Missing, settings.read())

        val failing = object : dev.youdroid.mobideck.desktop.server.storage.SettingsStore {
            override fun read(): JsonDocument = JsonDocument.Missing

            override fun write(json: JsonObject) = throw IOException("disk full")
        }
        val result = assertIs<SettingsResult.Failed>(SettingsClipboardHistoryStore(failing, clip, Dispatchers.Unconfined).saveSettings(ClipboardHistorySettings(enabled = true)))
        assertTrue(result.message.contains("disk full"))
    }

    @Test
    fun `items follow the history rules and live in memory only`() = runTest {
        val settings = InMemorySettingsStore()
        val store = storeOver(settings)
        assertFalse(store.record("ignored while off"))
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 2))
        assertTrue(store.record("a"))
        assertTrue(store.record("b"))
        assertFalse(store.record("b"), "the same text again changes nothing")
        assertTrue(store.record("a"), "a re-copied item moves to the front")
        assertFalse(store.record("   "))
        assertFalse(store.record("x".repeat(2001)))
        assertTrue(store.record("c"))
        assertEquals(listOf("c", "a"), store.state.value.items)
        assertEquals("c", store.item(0))
        assertNull(store.item(2))
        assertNull(store.item(-1))
        val written = (settings.read() as JsonDocument.Present).json.toString()
        assertFalse(written.contains("\"c\"") || written.contains("\"a\""), "items never reach settings.json: $written")
    }

    @Test
    fun `turning it off or on forgets every item and lowering maxItems trims`() = runTest {
        val store = storeOver(InMemorySettingsStore())
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 8))
        listOf("a", "b", "c").forEach(store::record)
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 1))
        assertEquals(listOf("c"), store.state.value.items)
        store.saveSettings(ClipboardHistorySettings(enabled = false, maxItems = 1))
        assertEquals(emptyList(), store.state.value.items)
        assertNull(store.item(0))
        store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 1))
        assertEquals(emptyList(), store.state.value.items)
        store.record("d")
        store.clear()
        assertEquals(emptyList(), store.state.value.items)
        assertTrue(store.enabled)
    }

    @Test
    fun `readCurrent reads the clipboard for the placeholder even with history off`() = runTest {
        val store = storeOver(InMemorySettingsStore())
        clip.copy("now")
        assertEquals("now", store.readCurrent())
        clip.copy("x".repeat(2001))
        assertNull(store.readCurrent(), "longer than 2000 chars is refused")
        clip.copyConcealed("hunter2")
        assertNull(store.readCurrent())
        clip.failure = IllegalStateException("busy")
        assertNull(store.readCurrent())
    }

    @Test
    fun `round trip through the real settings file in a temp home`() = runTest {
        val home = Files.createTempDirectory("mobideck-clip-settings")
        try {
            val file = FileSettingsStore(home)
            Files.writeString(home.resolve("settings.json"), """{"remoteInput":{"enabled":false,"pointerSpeed":1},"electronOnly":"keep"}""")
            val store = SettingsClipboardHistoryStore(file, clip, Dispatchers.Unconfined)
            assertEquals(SettingsResult.Saved, store.saveSettings(ClipboardHistorySettings(enabled = true, maxItems = 12)))
            val reread = SettingsClipboardHistoryStore(FileSettingsStore(home), clip, Dispatchers.Unconfined)
            reread.load()
            assertEquals(ClipboardHistorySettings(enabled = true, maxItems = 12), reread.state.value.settings)
            val text = Files.readString(home.resolve("settings.json"))
            assertTrue(text.contains("\"electronOnly\"") && Regex("\"maxItems\":\\s*12").containsMatchIn(text), text)
        } finally {
            home.toFile().deleteRecursively()
        }
    }
}
