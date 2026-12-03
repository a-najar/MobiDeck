package dev.youdroid.mobideck.desktop.server.profiles

import dev.youdroid.mobideck.desktop.server.storage.JsonDocument
import dev.youdroid.mobideck.desktop.server.storage.SettingsStore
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
    private val lock = Any()
    private var loaded = false
    private var active: String? = null

    override fun get(): String? = synchronized(lock) {
        if (!loaded) {
            active = loadSettings(store).settings.activeProfile
            loaded = true
        }
        active
    }

    override fun set(id: String?): Unit = synchronized(lock) {
        loaded = true
        active = id
        val original = when (val document = store.read()) {
            JsonDocument.Missing -> JsonObject(emptyMap())
            is JsonDocument.Present -> document.json
            is JsonDocument.Invalid -> return
        }
        store.write(JsonObject(if (id == null) original - KEY else original + (KEY to JsonPrimitive(id))))
    }

    /** The persisted deck can't be shown: use the default until the user picks one (not saved, as in the reference). */
    fun forgetForThisRun(): Unit = synchronized(lock) {
        loaded = true
        active = null
    }

    private companion object {
        const val KEY = "activeProfile"
    }
}
