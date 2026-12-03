package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.fakes.InMemoryJsonDocumentStore
import dev.youdroid.mobideck.desktop.server.fakes.InMemorySettingsStore
import dev.youdroid.mobideck.desktop.server.settings.SettingsResult
import dev.youdroid.mobideck.desktop.server.settings.StoreSettingsApi
import dev.youdroid.mobideck.desktop.server.storage.FileSettingsStore
import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
import dev.youdroid.mobideck.desktop.server.storage.loadSettings
import java.io.IOException
import java.nio.file.Files
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class SettingsActiveDeckTest {
    private val root = Files.createTempDirectory("mobideck-active-deck-")

    @AfterTest
    fun tearDown() {
        root.toFile().deleteRecursively()
    }

    @Test
    fun `review - a switch whose save fails keeps the old active deck in memory`() {
        val store = object : InMemoryJsonDocumentStore(JsonDocument.Present(JsonObject(mapOf("activeProfile" to JsonPrimitive("a"))))), SettingsStore {
            var failWrites = false

            override fun write(json: JsonObject) {
                if (failWrites) throw IOException("disk full")
                super.write(json)
            }
        }
        val active = SettingsActiveDeck(store)
        assertEquals("a", active.get())
        store.failWrites = true

        assertFailsWith<IOException> { active.set("b") }

        assertEquals("a", active.get())
    }

    @Test
    fun `an invalid settings json is never overwritten but the switch lasts for this run`() {
        val store = InMemorySettingsStore(JsonDocument.Invalid("broken"))
        val active = SettingsActiveDeck(store)
        active.set("b")
        assertEquals("b", active.get())
        assertEquals(0, store.writes)
    }

    @Test
    fun `review - deck switches and settings saves on one shared store never lose each other's change`(): Unit = runBlocking {
        val store = FileSettingsStore(root)
        val active = SettingsActiveDeck(store)
        val settings = StoreSettingsApi(store, Platform.Mac, io = Dispatchers.IO)
        repeat(ROUNDS) { round ->
            val id = "deck-$round"
            listOf(
                async(Dispatchers.IO) { active.set(id) },
                async(Dispatchers.IO) { assertEquals(SettingsResult.Saved, settings.setPointerSpeed(1.0 + (round % 5) / 10.0)) },
            ).awaitAll()
            val saved = loadSettings(store)
            assertTrue(saved.errors.isEmpty(), "settings.json stays valid: ${saved.errors}")
            assertEquals(id, saved.settings.activeProfile, "round $round: the switch was not lost")
            assertEquals(1.0 + (round % 5) / 10.0, saved.settings.remoteInput.pointerSpeed, "round $round: the speed was not lost")
        }
        assertEquals(listOf("settings.json"), root.listDirectoryEntries().map { it.fileName.toString() }, "no temp files left behind")
    }

    private companion object {
        const val ROUNDS = 40
    }
}
