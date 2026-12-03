package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
import dev.youdroid.mobideck.desktop.server.storage.exclusively
import dev.youdroid.mobideck.desktop.server.storage.loadSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * settings.json `activeProfile`, read once (like the reference, which keeps it in memory after start)
 * and written back by changing only that key: every other key — including ones the window's
 * settings save or a newer Electron build wrote — is kept as is. A broken settings.json is never
 * overwritten; the switch then lasts until the app quits.
 */
class SettingsActiveDeck(private val store: SettingsStore) : ActiveDeckSetting {
    private var loaded = false
    private var active: String? = null

    override fun get(): String? = store.exclusively {
        if (!loaded) {
            active = loadSettings(store).settings.activeProfile
            loaded = true
        }
        active
    }

    /**
     * Saves first and only then switches in memory: a write that throws (disk full, permissions)
     * leaves the active deck as it was, so the watcher, the editor and the phones keep agreeing.
     */
    override fun set(id: String?): Unit = store.exclusively {
        val original = when (val document = store.read()) {
            JsonDocument.Missing -> JsonObject(emptyMap())
            is JsonDocument.Present -> document.json
            is JsonDocument.Invalid -> null
        }
        original?.let { store.write(JsonObject(if (id == null) it - KEY else it + (KEY to JsonPrimitive(id)))) }
        loaded = true
        active = id
    }

    /** The persisted deck can't be shown: use the default until the user picks one (not saved, as in the reference). */
    fun forgetForThisRun(): Unit = store.exclusively {
        loaded = true
        active = null
    }

    private companion object {
        const val KEY = "activeProfile"
    }
}
